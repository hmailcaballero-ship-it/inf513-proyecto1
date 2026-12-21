package bo.uagrm.helpdesk;

import bo.uagrm.helpdesk.comando.Contexto;
import bo.uagrm.helpdesk.comando.ErrorNegocio;
import bo.uagrm.helpdesk.comando.Params;
import bo.uagrm.helpdesk.comando.ParserComandos;
import bo.uagrm.helpdesk.comando.Resultado;
import bo.uagrm.helpdesk.config.Config;
import bo.uagrm.helpdesk.db.Db;
import bo.uagrm.helpdesk.db.Sql;
import bo.uagrm.helpdesk.mail.Correos;
import bo.uagrm.helpdesk.servicio.CmdAtencion;
import bo.uagrm.helpdesk.servicio.CmdAyuda;
import bo.uagrm.helpdesk.servicio.CmdConocimiento;
import bo.uagrm.helpdesk.servicio.CmdGestion;
import bo.uagrm.helpdesk.servicio.CmdPanel;
import bo.uagrm.helpdesk.servicio.CmdReportes;
import bo.uagrm.helpdesk.servicio.CmdTickets;
import bo.uagrm.helpdesk.servicio.CmdUsuarios;
import bo.uagrm.helpdesk.util.Html;
import bo.uagrm.helpdesk.util.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Procesa un correo recibido: identifica al remitente, valida la sintaxis del
 * asunto, comprueba que el comando exista, que su rol lo permita y la cantidad
 * de parámetros; ejecuta cada comando en su propia transacción y responde al
 * remitente con "Éxito" o "Error: detalle".
 */
public final class Procesador {

    private static final Pattern CODIGO_TICKET = Pattern.compile("DEDTE-\\d{6,}", Pattern.CASE_INSENSITIVE);

    private record Meta(String codigo, int min, int max, String sintaxis, Set<String> roles) {
    }

    private final Db db;
    private final Config cfg;
    private final Correos.Enviador enviador;
    private final Map<String, Resultado.Accion> acciones = new HashMap<>();

    public Procesador(Db db, Config cfg, Correos.Enviador enviador) {
        this.db = db;
        this.cfg = cfg;
        this.enviador = enviador;
        CmdAyuda.registrar(acciones);
        CmdUsuarios.registrar(acciones);
        CmdPanel.registrar(acciones);
        CmdTickets.registrar(acciones);
        CmdGestion.registrar(acciones);
        CmdAtencion.registrar(acciones);
        CmdConocimiento.registrar(acciones);
        CmdReportes.registrar(acciones);
    }

    /**
     * Procesa un correo y devuelve la respuesta enviada (null si se ignoró).
     * Lanza SQLException solo si la base de datos no está disponible: en ese
     * caso el correo NO se borra del buzón y se reintenta en el siguiente ciclo.
     */
    public Correos.Saliente procesar(Correos.Entrante c) throws SQLException {
        if (c.remitente == null || !c.remitente.matches(Params.PATRON_CORREO)) {
            Log.acceso(String.valueOf(c.remitente), "-", "-", "ignorado", 0, "remitente inválido");
            return null;
        }
        if (c.remitente.equals(cfg.correoSistema()) || c.automatico || c.remitente.startsWith("mailer-daemon@")
                || c.remitente.startsWith("postmaster@") || c.remitente.contains("noreply")
                || c.remitente.contains("no-reply")) {
            Log.acceso(c.remitente, "-", "-", "ignorado", 0, "correo automático o del propio sistema (evita bucles)");
            return null;
        }
        String clave = c.messageId != null && c.messageId.length() <= 500 ? c.messageId
                : "sin-id:" + sha256(c.remitente + "\n" + c.asunto + "\n" + c.cuerpo);

        try (Connection cn = db.abrir()) {
            if (Sql.valor(cn, "SELECT 1 FROM correos_procesados WHERE message_id = ?", clave) != null) {
                Log.acceso(c.remitente, "-", "-", "ignorado", 0, "correo ya procesado " + clave);
                return null;
            }

            // El comando va en el asunto; si el asunto está vacío se toma la primera línea del cuerpo.
            String asunto = ParserComandos.normalizar(c.asunto);
            String cuerpo = c.cuerpo == null ? "" : c.cuerpo;
            String textoComando = asunto;
            if (asunto.isEmpty() && !cuerpo.isBlank()) {
                String[] lineas = cuerpo.strip().split("\n", 2);
                textoComando = lineas[0].strip();
                cuerpo = lineas.length > 1 ? lineas[1] : "";
            }

            // ¿Respuesta de un docente consultado con DERIVDOC?
            if (!ParserComandos.pareceComando(textoComando)) {
                Matcher m = CODIGO_TICKET.matcher(c.asunto);
                if (m.find()) {
                    Correos.Saliente r = respuestaDocente(cn, c, clave, m.group().toUpperCase());
                    if (r != null) {
                        return r;
                    }
                }
            }

            List<ParserComandos.Invocacion> invocaciones;
            try {
                invocaciones = ParserComandos.analizar(textoComando);
            } catch (ParserComandos.ErrorSintaxis e) {
                Contexto.Usuario yo = usuario(cn, c.remitente);
                bitacora(cn, yo, c.remitente, "SINTAXIS", textoComando, "fallo", e.getMessage());
                Log.acceso(c.remitente, rol(yo, c), "SINTAXIS", "fallo", 0, e.getMessage());
                String html = Html.bloque(false, "Sintaxis", e.getMessage(),
                        Html.p("Asunto recibido: " + (c.asunto.isBlank() ? "(vacío)" : c.asunto))
                                + Html.pHtml("Formato correcto: " + Html.codigo("COMANDO[\"parámetro1\",\"parámetro2\"]")
                                + ". Envíe " + Html.codigo("HELP") + " para ver los comandos disponibles."));
                return responder(cn, c, clave, "HelpDesk DEDTE - Error: sintaxis del comando", html, List.of(), 0, "error",
                        e.getMessage());
            }

            // Límite de comandos por minuto y por remitente.
            int limite = cfg.entero("LIMITE_COMANDOS_MINUTO", 20);
            long recientes = Sql.numero(cn, "SELECT count(*) FROM bitacora WHERE correo = ? AND created_at > now() - interval '1 minute'",
                    c.remitente);
            if (recientes + invocaciones.size() > limite) {
                Contexto.Usuario yo = usuario(cn, c.remitente);
                bitacora(cn, yo, c.remitente, "LIMITE", textoComando, "denegado", "más de " + limite + " comandos por minuto");
                Log.acceso(c.remitente, rol(yo, c), "LIMITE", "denegado", 0, "límite por minuto");
                return responder(cn, c, clave, "HelpDesk DEDTE - Error: demasiados comandos",
                        Html.bloque(false, "Límite", "Superó el límite de " + limite + " comandos por minuto.",
                                Html.p("Espere un minuto y vuelva a enviar su correo.")), List.of(), invocaciones.size(),
                        "error", "límite por minuto");
            }

            Map<String, Meta> metas = metas(cn);
            AtomicBoolean adjuntosUsados = new AtomicBoolean(false);
            StringBuilder html = new StringBuilder();
            List<Correos.Adjunto> adjuntos = new ArrayList<>();
            List<String> nombres = new ArrayList<>();
            int exitos = 0;
            String detalle = "";
            for (ParserComandos.Invocacion inv : invocaciones) {
                long t0 = System.currentTimeMillis();
                Contexto.Usuario yo = usuario(cn, c.remitente);   // se relee: un comando anterior pudo verificar la cuenta
                String rol = rol(yo, c);
                Resultado r;
                String resBitacora;
                Meta meta = metas.get(inv.nombre());
                Resultado.Accion accion = acciones.get(inv.nombre());
                if (meta == null || accion == null) {
                    String sug = sugerencia(inv.nombre(), metas.keySet());
                    r = Resultado.error("El comando " + inv.nombre() + " no existe." + (sug == null ? ""
                            : " ¿Quiso decir " + sug + "?") + " Envíe HELP para ver los comandos.");
                    resBitacora = "fallo";
                } else if (!meta.roles().contains(rol)) {
                    r = Resultado.error(denegado(yo, rol, meta, cn));
                    resBitacora = "denegado";
                } else if (inv.parametros().size() < meta.min() || inv.parametros().size() > meta.max()) {
                    r = Resultado.error(inv.nombre() + " recibe " + (meta.min() == meta.max() ? String.valueOf(meta.min())
                            : "de " + meta.min() + " a " + meta.max()) + " parámetro(s) y se enviaron "
                            + inv.parametros().size() + ". Sintaxis: " + meta.sintaxis());
                    resBitacora = "fallo";
                } else {
                    r = ejecutar(cn, c, yo, rol, cuerpo, adjuntosUsados, inv, accion);
                    resBitacora = r.exito ? "exito" : "fallo";
                }
                long ms = System.currentTimeMillis() - t0;
                bitacora(cn, yo, c.remitente, inv.nombre(), parametros(inv), resBitacora, r.titulo);
                Log.acceso(c.remitente, rol, inv.nombre(), resBitacora, ms, r.exito ? r.titulo : r.titulo);
                html.append(Html.bloque(r.exito, inv.nombre(), r.titulo, r.html));
                adjuntos.addAll(r.adjuntos);
                nombres.add(inv.nombre());
                if (r.exito) {
                    exitos++;
                } else {
                    detalle = r.titulo;
                }
            }
            String estado = exitos == invocaciones.size() ? "Éxito" : exitos == 0 ? "Error" : "Resultado";
            String asuntoResp = "HelpDesk DEDTE - " + estado + ": " + String.join(", ", nombres);
            return responder(cn, c, clave, asuntoResp, html.toString(), adjuntos, invocaciones.size(),
                    exitos == invocaciones.size() ? "exito" : "error", detalle);
        }
    }

    /** Ejecuta un comando dentro de una transacción: COMMIT si termina bien, ROLLBACK ante cualquier error. */
    private Resultado ejecutar(Connection cn, Correos.Entrante c, Contexto.Usuario yo, String rol, String cuerpo,
                               AtomicBoolean adjuntosUsados, ParserComandos.Invocacion inv, Resultado.Accion accion)
            throws SQLException {
        cn.setAutoCommit(false);
        Contexto ctx = new Contexto(cn, cfg, c, yo, rol, cuerpo, adjuntosUsados);
        try {
            Resultado r = accion.ejecutar(ctx, new Params(inv.nombre(), inv.parametros()));
            cn.commit();
            enviarTodos(ctx.pendientes);
            return r;
        } catch (ErrorNegocio e) {
            deshacer(cn, ctx, adjuntosUsados);
            return Resultado.error(e.getMessage());
        } catch (SQLException e) {
            deshacer(cn, ctx, adjuntosUsados);
            String estado = e.getSQLState() == null ? "" : e.getSQLState();
            if (estado.startsWith("08")) {
                throw e; // conexión perdida: se reintenta el correo completo
            }
            Log.error("SQL en " + inv.nombre() + " de " + c.remitente + " [" + estado + "]", e);
            return Resultado.error(mensajeSql(estado, inv.nombre()));
        } catch (Exception e) {
            deshacer(cn, ctx, adjuntosUsados);
            Log.error("Error interno en " + inv.nombre() + " de " + c.remitente, e);
            return Resultado.error("Ocurrió un error interno al ejecutar " + inv.nombre()
                    + ". No se guardó ningún cambio. El detalle quedó en error.log.");
        } finally {
            cn.setAutoCommit(true);
        }
    }

    private void deshacer(Connection cn, Contexto ctx, AtomicBoolean adjuntosUsados) {
        try {
            cn.rollback();
        } catch (SQLException e) {
            Log.error("No se pudo hacer ROLLBACK", e);
        }
        for (Path p : ctx.archivosCreados) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException e) {
                Log.error("No se pudo borrar el adjunto " + p, e);
            }
        }
        adjuntosUsados.set(false);
    }

    private static String mensajeSql(String estado, String comando) {
        return switch (estado) {
            case "23505" -> "Ya existe un registro con esos datos (valor duplicado). No se guardó ningún cambio.";
            case "23514", "22001", "22P02", "22003" -> "Un dato no cumple las reglas de validación. No se guardó ningún cambio.";
            case "23503" -> "Un dato hace referencia a un registro que no existe. No se guardó ningún cambio.";
            case "40001", "40P01", "55P03" -> "El registro está siendo modificado por otra persona; vuelva a enviar el comando.";
            default -> "Error de base de datos al ejecutar " + comando + ". No se guardó ningún cambio; el detalle quedó en error.log.";
        };
    }

    // ------------------------------------------------------- respuesta del docente

    private Correos.Saliente respuestaDocente(Connection cn, Correos.Entrante c, String clave, String codigo)
            throws SQLException {
        String texto = limpiarCita(c.cuerpo);
        Contexto.Usuario yo = usuario(cn, c.remitente);
        cn.setAutoCommit(false);
        Contexto ctx = new Contexto(cn, cfg, c, yo, rol(yo, c), texto, new AtomicBoolean(false));
        try {
            if (texto.length() < 2) {
                cn.rollback();
                return null;
            }
            String registrado = CmdAtencion.recibirRespuestaDocente(ctx, codigo,
                    texto.length() > 5000 ? texto.substring(0, 5000) : texto);
            if (registrado == null) {
                cn.rollback();
                return null;
            }
            cn.commit();
            enviarTodos(ctx.pendientes);
        } catch (SQLException e) {
            cn.rollback();
            throw e;
        } finally {
            cn.setAutoCommit(true);
        }
        bitacora(cn, yo, c.remitente, "RESPUESTA_DOCENTE", codigo, "exito", "Respuesta del docente registrada");
        Log.acceso(c.remitente, "docente", "RESPUESTA_DOCENTE", "exito", 0, codigo);
        String html = Html.bloque(true, codigo, "Respuesta registrada", Html.p("Gracias. Su respuesta quedó registrada"
                + " en la solicitud " + codigo + " y el encargado del DEDTE continuará con la atención."));
        return responder(cn, c, clave, "Re: [" + codigo + "] Respuesta registrada", html, List.of(), 0,
                "respuesta_docente", codigo);
    }

    /** Quita el texto citado del correo original ("> ..." o "El ... escribió:"). */
    static String limpiarCita(String cuerpo) {
        StringBuilder sb = new StringBuilder();
        for (String l : (cuerpo == null ? "" : cuerpo).split("\n")) {
            String t = l.strip();
            if (t.startsWith(">") || t.matches("(?i)^-{2,}\\s*(original message|mensaje original).*")
                    || t.matches("(?i)^(el|on)\\s.+(escribió|wrote):?$") || t.matches("(?i)^(de|from):\\s.+@.+")) {
                break;
            }
            sb.append(l).append('\n');
        }
        return sb.toString().strip();
    }

    // ------------------------------------------------------------------ respuesta

    private Correos.Saliente responder(Connection cn, Correos.Entrante c, String clave, String asunto, String contenido,
                                       List<Correos.Adjunto> adjuntos, int comandos, String resultado, String detalle)
            throws SQLException {
        Correos.Saliente s = new Correos.Saliente(c.remitente, asunto, Html.documento(asunto,
                Html.p("Asunto recibido: " + (c.asunto.isBlank() ? "(vacío)" : c.asunto)) + contenido));
        s.enRespuestaA = c.messageId;
        s.adjuntos.addAll(adjuntos);
        try {
            enviador.enviar(s);
            Log.envio("respuesta", c.remitente, null);
        } catch (IOException e) {
            Log.errorArchivo("No se pudo enviar la respuesta a " + c.remitente, e);
            Log.envio("respuesta", c.remitente, e);
        }
        Sql.ejecutar(cn, """
                INSERT INTO correos_procesados (message_id, remitente, asunto, comandos, resultado, detalle)
                VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (message_id) DO NOTHING""",
                clave, c.remitente, recortar(c.asunto, 500), (short) comandos, resultado, recortar(detalle, 1000));
        return s;
    }

    private void enviarTodos(List<Correos.Saliente> lista) {
        for (Correos.Saliente s : lista) {
            try {
                enviador.enviar(s);
                Log.envio("notificacion", s.para, null);
            } catch (IOException e) {
                Log.errorArchivo("No se pudo enviar la notificación a " + s.para, e);
                Log.envio("notificacion", s.para, e);
            }
        }
    }

    // ------------------------------------------------------------------ apoyo

    private static Contexto.Usuario usuario(Connection cn, String correo) throws SQLException {
        Map<String, Object> u = Sql.fila(cn, """
                SELECT u.id, u.nombre, u.correo, u.rol, u.perfil_id, pf.codigo AS perfil, pf.nombre AS perfil_nombre,
                       u.identificador, u.activo, u.verificado_en IS NOT NULL AS verificado
                  FROM usuarios u LEFT JOIN perfiles pf ON pf.id = u.perfil_id WHERE u.correo = ?""", correo);
        if (u == null) {
            return null;
        }
        return new Contexto.Usuario(Sql.largo(u, "id"), (String) u.get("nombre"), (String) u.get("correo"),
                (String) u.get("rol"), u.get("perfil_id") == null ? null : ((Number) u.get("perfil_id")).intValue(),
                (String) u.get("perfil"), (String) u.get("perfil_nombre"), (String) u.get("identificador"),
                Sql.bool(u, "activo"), Sql.bool(u, "verificado"));
    }

    /**
     * Rol efectivo: el de la cuenta si está activa y verificada; si no, "publico".
     * Si el servidor marcó el correo como suplantado (DMARC/SPF fail), también "publico".
     */
    private String rol(Contexto.Usuario yo, Correos.Entrante c) {
        if (yo == null || !yo.activo() || !yo.verificado()) {
            return "publico";
        }
        if (cfg.bool("VERIFICAR_DMARC", true) && c.autenticacion != null
                && c.autenticacion.toLowerCase().matches("(?s).*\\b(dmarc|spf)=(fail|softfail)\\b.*")) {
            Log.error("Correo de " + c.remitente + " con autenticación fallida (" + c.autenticacion + "); se trata como público");
            return "publico";
        }
        return yo.rol();
    }

    private static String denegado(Contexto.Usuario yo, String rol, Meta meta, Connection cn) throws SQLException {
        if (rol.equals("publico")) {
            if (yo != null && !yo.activo()) {
                return "Su cuenta está desactivada. Comuníquese con el Director del DEDTE.";
            }
            if (yo != null && !yo.verificado()) {
                return "Para usar " + meta.codigo() + " primero verifique su cuenta con VERIFICAR[\"codigo\"] (o pida otro con REENVIAR).";
            }
            if (yo != null) {
                return "No se pudo verificar que el correo provenga realmente de " + yo.correo()
                        + " (falló la autenticación SPF/DMARC). Envíelo desde su cuenta de correo original.";
            }
            if (meta.roles().contains("usuario")) {
                return "Para usar " + meta.codigo() + " necesita una cuenta. Regístrese con REGISTRAR[\"nombre\",\"perfil\",\"identificador\"].";
            }
            return "El comando " + meta.codigo() + " es exclusivo del personal del DEDTE.";
        }
        String rolNombre = (String) Sql.valor(cn, "SELECT nombre FROM roles WHERE codigo = ?", rol);
        return "Acceso denegado: su rol (" + rolNombre + ") no tiene permiso para usar " + meta.codigo()
                + ". Envíe HELP para ver sus comandos.";
    }

    private static Map<String, Meta> metas(Connection cn) throws SQLException {
        Map<String, Meta> m = new HashMap<>();
        for (Map<String, Object> f : Sql.lista(cn, """
                SELECT c.codigo, c.min_params, c.max_params, c.sintaxis, coalesce(string_agg(rc.rol, ','), '') AS roles
                  FROM comandos c LEFT JOIN rol_comando rc ON rc.comando = c.codigo GROUP BY c.codigo""")) {
            Set<String> roles = new HashSet<>(List.of(((String) f.get("roles")).split(",")));
            m.put((String) f.get("codigo"), new Meta((String) f.get("codigo"), ((Number) f.get("min_params")).intValue(),
                    ((Number) f.get("max_params")).intValue(), (String) f.get("sintaxis"), roles));
        }
        return m;
    }

    private static void bitacora(Connection cn, Contexto.Usuario yo, String correo, String comando, String params,
                                 String resultado, String detalle) throws SQLException {
        Sql.ejecutar(cn, """
                INSERT INTO bitacora (usuario_id, correo, comando, parametros, resultado, detalle) VALUES (?, ?, ?, ?, ?, ?)""",
                yo == null ? null : yo.id(), correo, recortar(comando, 30), recortar(params, 1000), resultado,
                recortar(detalle, 1000));
    }

    /** Parámetros para la bitácora (el código de verificación no se guarda). */
    private static String parametros(ParserComandos.Invocacion inv) {
        if (inv.nombre().equals("VERIFICAR")) {
            return "[\"******\"]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (String p : inv.parametros()) {
            sb.append(sb.length() == 1 ? "" : ",").append('"').append(recortar(p, 120)).append('"');
        }
        return sb.append(']').toString();
    }

    /** Comando más parecido (distancia de Levenshtein ≤ 2). */
    static String sugerencia(String nombre, Set<String> comandos) {
        String mejor = null;
        int min = 3;
        for (String c : comandos) {
            int d = levenshtein(nombre, c);
            if (d < min) {
                min = d;
                mejor = c;
            }
        }
        return mejor;
    }

    private static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            int[] cur = new int[b.length() + 1];
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            }
            prev = cur;
        }
        return prev[b.length()];
    }

    private static String recortar(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
