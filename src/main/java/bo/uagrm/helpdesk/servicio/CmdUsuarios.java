package bo.uagrm.helpdesk.servicio;

import bo.uagrm.helpdesk.comando.Contexto;
import bo.uagrm.helpdesk.comando.ErrorNegocio;
import bo.uagrm.helpdesk.comando.Params;
import bo.uagrm.helpdesk.comando.Resultado;
import bo.uagrm.helpdesk.db.Sql;
import bo.uagrm.helpdesk.util.Html;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** CU1 - Gestión de Usuarios: registro con código de verificación, perfil y administración de cuentas. */
public final class CmdUsuarios {

    private static final SecureRandom AZAR = new SecureRandom();
    private static final String PATRON_NOMBRE = "^[\\p{L}][\\p{L} .'-]{2,149}$";
    private static final String PATRON_IDENTIFICADOR = "^[A-Za-z0-9-]{3,20}$";
    private static final String[] ROLES = {"usuario", "soporte_n1", "soporte_n2", "director"};

    private CmdUsuarios() {
    }

    public static void registrar(Map<String, Resultado.Accion> m) {
        m.put("REGISTRAR", CmdUsuarios::registrarCuenta);
        m.put("VERIFICAR", CmdUsuarios::verificar);
        m.put("REENVIAR", CmdUsuarios::reenviar);
        m.put("MIPERFIL", CmdUsuarios::miPerfil);
        m.put("MODPERFIL", CmdUsuarios::modPerfil);
        m.put("LISUSU", CmdUsuarios::listar);
        m.put("VERUSU", CmdUsuarios::ver);
        m.put("INSUSU", CmdUsuarios::insertar);
        m.put("MODUSU", CmdUsuarios::modificar);
        m.put("ESTUSU", CmdUsuarios::cambiarEstado);
    }

    // ------------------------------------------------------------ autoregistro

    private static Resultado registrarCuenta(Contexto ctx, Params p) throws Exception {
        if (ctx.yo != null) {
            if (!ctx.yo.activo()) {
                throw new ErrorNegocio("Su cuenta está desactivada. Comuníquese con el Director del DEDTE.");
            }
            if (ctx.yo.verificado()) {
                throw new ErrorNegocio("Este correo ya tiene una cuenta verificada. Envíe HELP para ver sus comandos.");
            }
            throw new ErrorNegocio("Ya inició su registro. Envíe VERIFICAR[\"codigo\"] con el código recibido o REENVIAR"
                    + " para recibir uno nuevo.");
        }
        String nombre = nombre(p, 0);
        Map<String, Object> perfil = perfil(ctx, p.texto(1, "perfil", 3, 20));
        String identificador = identificador(ctx, p, 2, perfil, null);

        long id = Sql.insertar(ctx.cn, """
                INSERT INTO usuarios (nombre, correo, rol, perfil_id, identificador)
                VALUES (?, ?, 'usuario', ?, ?) RETURNING id""",
                nombre, ctx.correo.remitente, ((Number) perfil.get("id")).shortValue(), identificador);
        String codigo = nuevoCodigo(ctx, id);
        return Resultado.exito("Registro iniciado", Html.p("Hola " + nombre + ", recibimos su registro como "
                + perfil.get("nombre") + ".")
                + Html.pHtml("Su código de verificación es: <b style=\"font-size:20px;letter-spacing:3px\">"
                + codigo + "</b>")
                + Html.pHtml("Para activar su cuenta envíe un correo con el asunto "
                + Html.codigo("VERIFICAR[\"" + codigo + "\"]") + ". El código vence en 10 minutos y admite 5 intentos.")
                + Html.nota("Si usted no solicitó este registro, ignore este correo."));
    }

    private static Resultado verificar(Contexto ctx, Params p) throws Exception {
        if (ctx.yo == null) {
            throw new ErrorNegocio("Este correo no tiene un registro pendiente. Primero envíe "
                    + "REGISTRAR[\"nombre\",\"perfil\",\"identificador\"].");
        }
        if (ctx.yo.verificado()) {
            throw new ErrorNegocio("Su cuenta ya está verificada. Envíe HELP para ver sus comandos.");
        }
        String codigo = p.texto(0, "código", 6, 6);
        if (!codigo.matches("\\d{6}")) {
            throw new ErrorNegocio("El código de verificación tiene 6 dígitos.");
        }
        Map<String, Object> otp = Sql.fila(ctx.cn, """
                SELECT id, codigo_hash, intentos, expira_en < now() AS vencido
                  FROM codigos_otp WHERE usuario_id = ? AND usado_en IS NULL
                 ORDER BY created_at DESC, id DESC LIMIT 1 FOR UPDATE""", ctx.yo.id());
        if (otp == null || Sql.bool(otp, "vencido")) {
            throw new ErrorNegocio("Su código venció. Envíe REENVIAR para recibir uno nuevo.");
        }
        int intentos = ((Number) otp.get("intentos")).intValue();
        if (intentos >= 5) {
            throw new ErrorNegocio("Agotó los 5 intentos de este código. Envíe REENVIAR para recibir uno nuevo.");
        }
        if (!hash(ctx, ctx.yo.id(), codigo).equals(otp.get("codigo_hash"))) {
            Sql.ejecutar(ctx.cn, "UPDATE codigos_otp SET intentos = intentos + 1 WHERE id = ?", otp.get("id"));
            return Resultado.error("Código incorrecto. Le quedan " + (4 - intentos) + " intentos.");
        }
        Sql.ejecutar(ctx.cn, "UPDATE codigos_otp SET usado_en = now() WHERE id = ?", otp.get("id"));
        Sql.ejecutar(ctx.cn, "UPDATE usuarios SET verificado_en = now() WHERE id = ?", ctx.yo.id());
        return Resultado.exito("Cuenta verificada", Html.p("¡Bienvenido(a), " + ctx.yo.nombre()
                + "! Su cuenta quedó activa con el rol Usuario.")
                + Html.pHtml("Para registrar una solicitud de soporte envíe " + Html.codigo(
                "INSTIC[\"asunto\",\"descripción\",\"categoría\"]") + ". Para ver todos sus comandos envíe "
                + Html.codigo("HELP") + "."));
    }

    private static Resultado reenviar(Contexto ctx, Params p) throws Exception {
        if (ctx.yo == null || ctx.yo.verificado()) {
            throw new ErrorNegocio(ctx.yo == null ? "Este correo no tiene un registro pendiente."
                    : "Su cuenta ya está verificada.");
        }
        long espera = Sql.numero(ctx.cn, """
                SELECT coalesce(ceil(60 - extract(epoch FROM now() - max(created_at))), 0)
                  FROM codigos_otp WHERE usuario_id = ?""", ctx.yo.id());
        if (espera > 0) {
            throw new ErrorNegocio("Debe esperar " + espera + " segundos antes de pedir otro código.");
        }
        Sql.ejecutar(ctx.cn, "UPDATE codigos_otp SET usado_en = now() WHERE usuario_id = ? AND usado_en IS NULL",
                ctx.yo.id());
        String codigo = nuevoCodigo(ctx, ctx.yo.id());
        return Resultado.exito("Código reenviado", Html.pHtml("Su nuevo código es: <b style=\"font-size:20px;"
                + "letter-spacing:3px\">" + codigo + "</b>. Envíe " + Html.codigo("VERIFICAR[\"" + codigo + "\"]")
                + ". Vence en 10 minutos."));
    }

    private static String nuevoCodigo(Contexto ctx, long usuarioId) throws SQLException {
        String codigo = String.format("%06d", AZAR.nextInt(1_000_000));
        Sql.ejecutar(ctx.cn, """
                INSERT INTO codigos_otp (usuario_id, codigo_hash, expira_en)
                VALUES (?, ?, now() + interval '10 minutes')""", usuarioId, hash(ctx, usuarioId, codigo));
        return codigo;
    }

    /** HMAC-SHA256 del código: en la base solo se guarda el hash. */
    private static String hash(Contexto ctx, long usuarioId, String codigo) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(ctx.cfg.get("APP_SECRETO", "cambiar-este-secreto")
                    .getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((usuarioId + ":" + codigo).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ perfil

    private static Resultado miPerfil(Contexto ctx, Params p) throws Exception {
        return Resultado.exito("Mi perfil", fichaUsuario(ctx, ctx.yoId()));
    }

    private static Resultado modPerfil(Contexto ctx, Params p) throws Exception {
        String nombre = p.opcional(0) == null ? null : nombre(p, 0);
        String perfilTxt = p.opcional(1);
        String identTxt = p.opcional(2);
        if (ctx.esPersonal() && (perfilTxt != null || identTxt != null)) {
            throw new ErrorNegocio("El personal del DEDTE solo puede cambiar su nombre.");
        }
        if (nombre == null && perfilTxt == null && identTxt == null) {
            throw new ErrorNegocio("No indicó ningún dato para cambiar.");
        }
        if (nombre != null) {
            Sql.ejecutar(ctx.cn, "UPDATE usuarios SET nombre = ? WHERE id = ?", nombre, ctx.yoId());
        }
        if (perfilTxt != null || identTxt != null) {
            Map<String, Object> perfil = perfilTxt != null ? perfil(ctx, perfilTxt)
                    : Sql.fila(ctx.cn, "SELECT * FROM perfiles WHERE id = ?", ctx.yo.perfilId().shortValue());
            String ident = identificador(ctx, p, 2, perfil, ctx.yoId());
            if (ident == null && perfil.get("etiqueta_identificador") != null) {
                ident = ctx.yo.identificador();
                if (ident == null) {
                    throw new ErrorNegocio("El perfil " + perfil.get("nombre") + " requiere su "
                            + perfil.get("etiqueta_identificador") + " (parámetro 3).");
                }
            }
            Sql.ejecutar(ctx.cn, "UPDATE usuarios SET perfil_id = ?, identificador = ? WHERE id = ?",
                    ((Number) perfil.get("id")).shortValue(), ident, ctx.yoId());
        }
        return Resultado.exito("Perfil actualizado", fichaUsuario(ctx, ctx.yoId()));
    }

    // ------------------------------------------------------- administración

    private static Resultado listar(Contexto ctx, Params p) throws Exception {
        String f = p.opcional(0);
        String filtro = f == null ? "*" : f.toLowerCase();
        String where;
        List<Object> params = new ArrayList<>();
        switch (filtro) {
            case "*", "todos" -> where = "TRUE";
            case "usuario", "soporte_n1", "soporte_n2", "director" -> {
                where = "u.rol = ?";
                params.add(filtro);
            }
            case "activos" -> where = "u.activo AND u.verificado_en IS NOT NULL";
            case "inactivos" -> where = "NOT u.activo";
            case "pendientes" -> where = "u.verificado_en IS NULL";
            default -> {
                if (filtro.length() < 2) {
                    throw new ErrorNegocio("El texto de búsqueda debe tener al menos 2 caracteres.");
                }
                where = "(u.nombre ILIKE ? OR u.correo ILIKE ? OR u.identificador ILIKE ?)";
                String like = "%" + filtro.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                params.add(like);
                params.add(like);
                params.add(like);
            }
        }
        List<Map<String, Object>> filas = Sql.lista(ctx.cn, """
                SELECT u.id, u.nombre, u.correo, r.nombre AS rol, pf.nombre AS perfil, u.identificador,
                       CASE WHEN NOT u.activo THEN 'Inactivo' WHEN u.verificado_en IS NULL THEN 'Pendiente'
                            ELSE 'Activo' END AS estado,
                       (SELECT count(*) FROM tickets t JOIN estados e ON e.id = t.estado_id
                         WHERE t.responsable_id = u.id AND NOT e.es_final) AS en_curso
                  FROM usuarios u JOIN roles r ON r.codigo = u.rol LEFT JOIN perfiles pf ON pf.id = u.perfil_id
                 WHERE\s""" + where + " ORDER BY u.rol, u.nombre LIMIT 100", params.toArray());
        return Resultado.exito(filas.size() + " usuario(s)", Html.tabla(filas,
                new String[]{"id", "nombre", "correo", "rol", "perfil", "identificador", "estado", "en_curso"},
                new String[]{"ID", "Nombre", "Correo", "Rol", "Perfil", "Identificador", "Estado", "Tickets en curso"}));
    }

    private static Resultado ver(Contexto ctx, Params p) throws Exception {
        Map<String, Object> u = porCorreo(ctx, p.correo(0, "correo"));
        return Resultado.exito("Usuario " + u.get("correo"), fichaUsuario(ctx, Sql.largo(u, "id")));
    }

    private static Resultado insertar(Contexto ctx, Params p) throws Exception {
        String nombre = nombre(p, 0);
        String correo = p.correo(1, "correo");
        String rol = p.opcion(2, "rol", true, ROLES);
        if (correo.equalsIgnoreCase(ctx.cfg.correoSistema())) {
            throw new ErrorNegocio("No puede registrar el correo del propio sistema.");
        }
        if (Sql.valor(ctx.cn, "SELECT 1 FROM usuarios WHERE correo = ?", correo) != null) {
            throw new ErrorNegocio("Ya existe una cuenta con el correo " + correo + ".");
        }
        Short perfilId = null;
        String ident = null;
        if (rol.equals("usuario")) {
            Map<String, Object> perfil = perfil(ctx, p.texto(3, "perfil", 3, 20));
            perfilId = ((Number) perfil.get("id")).shortValue();
            ident = identificador(ctx, p, 4, perfil, null);
        } else if (p.opcional(3) != null || p.opcional(4) != null) {
            throw new ErrorNegocio("Perfil e identificador solo corresponden al rol usuario.");
        }
        long id = Sql.insertar(ctx.cn, """
                INSERT INTO usuarios (nombre, correo, rol, perfil_id, identificador, verificado_en)
                VALUES (?, ?, ?, ?, ?, now()) RETURNING id""", nombre, correo, rol, perfilId, ident);
        String rolNombre = (String) Sql.valor(ctx.cn, "SELECT nombre FROM roles WHERE codigo = ?", rol);
        ctx.enviarCorreo(correo, "HelpDesk DEDTE - Su cuenta fue creada", Html.p("Hola " + nombre + ",")
                + Html.p("El Director del DEDTE creó su cuenta con el rol " + rolNombre + ". Ya puede usar el sistema"
                + " escribiendo comandos en el asunto de sus correos a " + ctx.cfg.correoSistema() + ".")
                + Html.pHtml("Envíe " + Html.codigo("HELP") + " para ver los comandos de su rol."));
        return Resultado.exito("Cuenta creada", fichaUsuario(ctx, id));
    }

    private static Resultado modificar(Contexto ctx, Params p) throws Exception {
        Map<String, Object> u = porCorreoBloqueado(ctx, p.correo(0, "correo"));
        long id = Sql.largo(u, "id");
        String nombre = p.opcional(1) == null ? (String) u.get("nombre") : nombre(p, 1);
        String rolActual = (String) u.get("rol");
        String rol = p.opcion(2, "rol", false, ROLES);
        rol = rol == null ? rolActual : rol;
        if (id == ctx.yoId() && !rol.equals(rolActual)) {
            throw new ErrorNegocio("No puede cambiar su propio rol.");
        }
        if (!rol.equals(rolActual)) {
            protegerCambio(ctx, u, "cambiar el rol de");
        }
        Short perfilId = null;
        String ident = null;
        if (rol.equals("usuario")) {
            Map<String, Object> perfil;
            if (p.opcional(3) != null) {
                perfil = perfil(ctx, p.opcional(3));
            } else if (u.get("perfil_id") != null) {
                perfil = Sql.fila(ctx.cn, "SELECT * FROM perfiles WHERE id = ?", u.get("perfil_id"));
            } else {
                throw new ErrorNegocio("Para el rol usuario indique el perfil (parámetro 4).");
            }
            perfilId = ((Number) perfil.get("id")).shortValue();
            ident = identificador(ctx, p, 4, perfil, id);
            if (ident == null && perfil.get("etiqueta_identificador") != null) {
                ident = (String) u.get("identificador");
                if (ident == null) {
                    throw new ErrorNegocio("El perfil " + perfil.get("nombre") + " requiere el "
                            + perfil.get("etiqueta_identificador") + " (parámetro 5).");
                }
            }
        } else if (p.opcional(3) != null || p.opcional(4) != null) {
            throw new ErrorNegocio("Perfil e identificador solo corresponden al rol usuario.");
        }
        Sql.ejecutar(ctx.cn, "UPDATE usuarios SET nombre = ?, rol = ?, perfil_id = ?, identificador = ? WHERE id = ?",
                nombre, rol, perfilId, ident, id);
        if (!rol.equals(rolActual)) {
            String rolNombre = (String) Sql.valor(ctx.cn, "SELECT nombre FROM roles WHERE codigo = ?", rol);
            ctx.notificar(id, null, "cuenta", "El Director cambió su rol a " + rolNombre
                    + ". Envíe HELP para ver sus nuevos comandos.");
        }
        return Resultado.exito("Cuenta actualizada", fichaUsuario(ctx, id));
    }

    private static Resultado cambiarEstado(Contexto ctx, Params p) throws Exception {
        Map<String, Object> u = porCorreoBloqueado(ctx, p.correo(0, "correo"));
        boolean activar = p.opcion(1, "estado", true, "activo", "inactivo").equals("activo");
        long id = Sql.largo(u, "id");
        if (Sql.bool(u, "activo") == activar) {
            throw new ErrorNegocio("La cuenta ya está " + (activar ? "activa" : "inactiva") + ".");
        }
        if (!activar) {
            if (id == ctx.yoId()) {
                throw new ErrorNegocio("No puede desactivar su propia cuenta.");
            }
            protegerCambio(ctx, u, "desactivar a");
        }
        Sql.ejecutar(ctx.cn, "UPDATE usuarios SET activo = ? WHERE id = ?", activar, id);
        if (activar) {
            ctx.notificar(id, null, "cuenta", "Su cuenta del HelpDesk DEDTE fue activada nuevamente.");
        } else {
            ctx.enviarCorreo((String) u.get("correo"), "HelpDesk DEDTE - Cuenta desactivada",
                    Html.p("Hola " + u.get("nombre") + ", su cuenta del HelpDesk DEDTE fue desactivada por el Director."));
        }
        return Resultado.exito("Cuenta " + (activar ? "activada" : "desactivada"), fichaUsuario(ctx, id));
    }

    /** Protecciones: siempre debe quedar un Director activo y un técnico no puede irse con tickets en curso. */
    private static void protegerCambio(Contexto ctx, Map<String, Object> u, String accion) throws SQLException {
        String rol = (String) u.get("rol");
        if (rol.equals("director") && Sql.numero(ctx.cn,
                "SELECT count(*) FROM usuarios WHERE rol = 'director' AND activo AND id <> ?", u.get("id")) == 0) {
            throw new ErrorNegocio("No puede " + accion + " " + u.get("correo") + ": es el único Director activo.");
        }
        long enCurso = Sql.numero(ctx.cn, """
                SELECT count(*) FROM tickets t JOIN estados e ON e.id = t.estado_id
                 WHERE t.responsable_id = ? AND NOT e.es_final""", u.get("id"));
        if (enCurso > 0) {
            throw new ErrorNegocio("No puede " + accion + " " + u.get("correo") + ": tiene " + enCurso
                    + " ticket(s) en curso. Reasígnelos primero con ASIGNAR[\"codigo\",\"correo_tecnico\"].");
        }
    }

    // ------------------------------------------------------------- utilidades

    private static Map<String, Object> porCorreo(Contexto ctx, String correo) throws SQLException {
        Map<String, Object> u = Sql.fila(ctx.cn, "SELECT * FROM usuarios WHERE correo = ?", correo);
        if (u == null) {
            throw new ErrorNegocio("No existe una cuenta con el correo " + correo + ".");
        }
        return u;
    }

    private static Map<String, Object> porCorreoBloqueado(Contexto ctx, String correo) throws SQLException {
        Map<String, Object> u = Sql.fila(ctx.cn, "SELECT * FROM usuarios WHERE correo = ? FOR UPDATE", correo);
        if (u == null) {
            throw new ErrorNegocio("No existe una cuenta con el correo " + correo + ".");
        }
        return u;
    }

    private static String nombre(Params p, int i) {
        String n = p.texto(i, "nombre", 3, 150).replaceAll("\\s+", " ");
        if (!n.matches(PATRON_NOMBRE)) {
            throw new ErrorNegocio("El nombre solo puede contener letras, espacios, puntos, apóstrofos y guiones.");
        }
        return n;
    }

    static Map<String, Object> perfil(Contexto ctx, String texto) throws SQLException {
        Map<String, Object> pf = Sql.fila(ctx.cn,
                "SELECT * FROM perfiles WHERE activo AND (lower(codigo) = lower(?) OR lower(nombre) = lower(?))",
                texto.strip(), texto.strip());
        if (pf == null) {
            throw new ErrorNegocio("Perfil no válido «" + texto + "». Use: universitario, docente, administrativo o visitante.");
        }
        return pf;
    }

    /** Valida el identificador según el perfil: obligatorio salvo visitante, único por perfil. */
    private static String identificador(Contexto ctx, Params p, int i, Map<String, Object> perfil, Long excluir)
            throws SQLException {
        String etiqueta = (String) perfil.get("etiqueta_identificador");
        String v = p.opcional(i);
        if (etiqueta == null) {
            if (v != null) {
                throw new ErrorNegocio("El perfil Visitante no lleva identificador; deje ese parámetro vacío.");
            }
            return null;
        }
        if (v == null) {
            if (excluir != null) {
                return null; // al modificar, se conserva el actual
            }
            throw new ErrorNegocio("El perfil " + perfil.get("nombre") + " requiere su " + etiqueta
                    + " (parámetro " + (i + 1) + ").");
        }
        if (!v.matches(PATRON_IDENTIFICADOR)) {
            throw new ErrorNegocio("El " + etiqueta + " debe tener de 3 a 20 letras, números o guiones.");
        }
        if (Sql.valor(ctx.cn, "SELECT 1 FROM usuarios WHERE perfil_id = ? AND lower(identificador) = lower(?) AND id <> ?",
                perfil.get("id"), v, excluir == null ? -1L : excluir) != null) {
            throw new ErrorNegocio("Ya existe una cuenta con ese " + etiqueta + ".");
        }
        return v;
    }

    static String fichaUsuario(Contexto ctx, long id) throws SQLException {
        Map<String, Object> u = Sql.fila(ctx.cn, """
                SELECT u.nombre, u.correo, r.nombre AS rol, pf.nombre AS perfil, pf.etiqueta_identificador,
                       u.identificador, u.activo, u.verificado_en IS NOT NULL AS verificado,
                       to_char(u.created_at, 'DD/MM/YYYY HH24:MI') AS creado,
                       (SELECT count(*) FROM tickets t WHERE t.usuario_id = u.id) AS solicitados,
                       (SELECT count(*) FROM tickets t JOIN estados e ON e.id = t.estado_id
                         WHERE t.responsable_id = u.id AND NOT e.es_final) AS en_curso
                  FROM usuarios u JOIN roles r ON r.codigo = u.rol LEFT JOIN perfiles pf ON pf.id = u.perfil_id
                 WHERE u.id = ?""", id);
        List<Object> pares = new ArrayList<>(List.of("Nombre", u.get("nombre"), "Correo", u.get("correo"),
                "Rol", u.get("rol")));
        if (u.get("perfil") != null) {
            pares.add("Perfil");
            pares.add(u.get("perfil"));
            if (u.get("etiqueta_identificador") != null) {
                pares.add("Identificador (" + u.get("etiqueta_identificador") + ")");
                pares.add(u.get("identificador"));
            }
            pares.add("Tickets solicitados");
            pares.add(u.get("solicitados"));
        } else {
            pares.add("Tickets en curso a su cargo");
            pares.add(u.get("en_curso"));
        }
        pares.addAll(List.of("Cuenta activa", u.get("activo"), "Verificada", u.get("verificado"),
                "Registrada", u.get("creado")));
        return Html.ficha(pares.toArray());
    }
}
