package bo.uagrm.helpdesk.servicio;

import bo.uagrm.helpdesk.comando.Contexto;
import bo.uagrm.helpdesk.comando.ErrorNegocio;
import bo.uagrm.helpdesk.db.Sql;
import bo.uagrm.helpdesk.mail.Correos;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Reglas del ciclo de vida del ticket (las mismas del sistema web):
 * quién ve cada ticket, qué acciones admite según su estado y el rol,
 * historial de solo inserción, asignación por menor carga y adjuntos.
 */
public final class Flujo {

    public static final int MAX_ADJUNTOS = 5;
    public static final long MAX_BYTES = 5L * 1024 * 1024;
    public static final Set<String> EXTENSIONES = Set.of("jpg", "jpeg", "png", "gif", "webp", "bmp", "pdf",
            "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "txt", "csv", "zip");

    private Flujo() {
    }

    /** Fragmento SQL (constante) + parámetros que limitan los tickets visibles para el remitente. */
    public record Filtro(String sql, List<Object> params) {
    }

    public static Filtro visibles(Contexto ctx) {
        List<Object> p = new ArrayList<>();
        switch (ctx.rol) {
            case "director":
                return new Filtro("TRUE", p);
            case "usuario":
                p.add(ctx.yoId());
                return new Filtro("t.usuario_id = ?", p);
            default:
                p.add(ctx.yoId());
                p.add(ctx.yoId());
                return new Filtro("(t.responsable_id = ? OR EXISTS (SELECT 1 FROM historial_tickets hv "
                        + "WHERE hv.ticket_id = t.id AND hv.responsable_id = ?))", p);
        }
    }

    public static final String SELECT_TICKET = """
            SELECT t.id, t.codigo, t.usuario_id, t.responsable_id, t.nivel_actual, t.asunto, t.descripcion,
                   t.categoria_id, c.nombre AS categoria, p.codigo AS prioridad, p.nombre AS prioridad_nombre,
                   e.codigo AS estado, e.nombre AS estado_nombre, e.es_final, e.pausa_tiempo,
                   s.nombre AS solicitante, s.correo AS solicitante_correo,
                   r.nombre AS responsable, r.correo AS responsable_correo,
                   to_char(t.created_at, 'DD/MM/YYYY HH24:MI') AS creado,
                   to_char(t.updated_at, 'DD/MM/YYYY HH24:MI') AS actualizado,
                   to_char(t.fecha_resolucion, 'DD/MM/YYYY HH24:MI') AS resuelto_en,
                   fn_horas_plazo(t.id) AS horas, fn_limite_plazo(t.nivel_actual) AS limite
              FROM tickets t
              JOIN estados e ON e.id = t.estado_id
              JOIN prioridades p ON p.id = t.prioridad_id
              JOIN usuarios s ON s.id = t.usuario_id
              LEFT JOIN categorias c ON c.id = t.categoria_id
              LEFT JOIN usuarios r ON r.id = t.responsable_id
            """;

    /** Ticket visible para el remitente; con bloquear=true se toma con FOR UPDATE. */
    public static Map<String, Object> ticket(Contexto ctx, String codigo, boolean bloquear) throws SQLException {
        Filtro f = visibles(ctx);
        List<Object> params = new ArrayList<>();
        params.add(codigo);
        params.addAll(f.params());
        Map<String, Object> t = Sql.fila(ctx.cn, SELECT_TICKET + " WHERE t.codigo = ? AND " + f.sql()
                + (bloquear ? " FOR UPDATE OF t" : ""), params.toArray());
        if (t == null) {
            throw new ErrorNegocio("No existe el ticket " + codigo + " o no tiene acceso a él.");
        }
        return t;
    }

    public static long id(Map<String, Object> t) {
        return Sql.largo(t, "id");
    }

    public static int nivel(Map<String, Object> t) {
        Object n = t.get("nivel_actual");
        return n == null ? 0 : ((Number) n).intValue();
    }

    /** Comandos que el remitente puede aplicar ahora al ticket (equivale a FlujoTicket::acciones del sistema web). */
    public static List<String> acciones(Contexto ctx, Map<String, Object> t) throws SQLException {
        List<String> a = new ArrayList<>();
        if (ctx.yo == null) {
            return a;
        }
        String estado = (String) t.get("estado");
        boolean esDueno = Sql.largo(t, "usuario_id") == ctx.yo.id();
        Long resp = Sql.largoONulo(t, "responsable_id");
        boolean esResponsable = resp != null && resp == ctx.yo.id() && ctx.esSoporte();
        boolean supervisor = ctx.es("director");
        int nivel = nivel(t);

        if (!Sql.bool(t, "es_final")) {
            if (esDueno || esResponsable || supervisor) {
                a.add("RESPONDER");
            }
            if (esResponsable || supervisor) {
                a.add("NOTA");
                a.add("CLASIFICAR");
            }
            if (supervisor) {
                a.add("ASIGNAR");
            }
            if ((esDueno || supervisor) && (estado.equals("abierto") || estado.equals("en_atencion"))) {
                a.add("CANCELAR");
            }
        }
        if (esResponsable && estado.equals("en_atencion")) {
            a.add("RESOLVER");
            if (nivel == 1 && ctx.es("soporte_n1")) {
                a.add("ESCALAR");
            }
            if (nivel == 2 && ctx.es("soporte_n2")) {
                a.add("DEVOLVER");
                a.add("DERIVAR");
            }
            a.add("DERIVDOC");
        }
        if (esResponsable && estado.equals("espera_externa")) {
            if (docenteAbierta(ctx, id(t)) != null) {
                a.add("RESPDOC");
            } else if (nivel == 2) {
                a.add("RESPEXT");
            }
        }
        if (estado.equals("pendiente_aprobacion") && supervisor) {
            a.add("REVDERIV");
        }
        return a;
    }

    /** Verifica que la acción esté disponible; si no, explica por qué. */
    public static void exigir(Contexto ctx, Map<String, Object> t, String accion) throws SQLException {
        List<String> a = acciones(ctx, t);
        if (!a.contains(accion)) {
            throw new ErrorNegocio("La acción " + accion + " no está disponible para el ticket " + t.get("codigo")
                    + " en su estado actual (" + t.get("estado_nombre") + ")"
                    + (Sql.largoONulo(t, "responsable_id") != null && ctx.esSoporte()
                    && Sql.largo(t, "responsable_id") != ctx.yo.id() ? "; usted no es el técnico responsable" : "")
                    + ". Acciones disponibles: " + (a.isEmpty() ? "ninguna" : String.join(", ", a)) + ".");
        }
    }

    public static Map<String, Object> docenteAbierta(Contexto ctx, long ticketId) throws SQLException {
        return Sql.fila(ctx.cn, "SELECT * FROM derivaciones_docentes WHERE ticket_id = ? AND respondido_en IS NULL",
                ticketId);
    }

    public static short estadoId(Contexto ctx, String codigo) throws SQLException {
        return ((Number) Sql.valor(ctx.cn, "SELECT id FROM estados WHERE codigo = ?", codigo)).shortValue();
    }

    public static void cambiarEstado(Contexto ctx, long ticketId, String estado) throws SQLException {
        Sql.ejecutar(ctx.cn, "UPDATE tickets SET estado_id = (SELECT id FROM estados WHERE codigo = ?) WHERE id = ?",
                estado, ticketId);
    }

    /** Registra en el historial la foto actual del ticket (estado, nivel y responsable). */
    public static void historial(Contexto ctx, long ticketId, String accion, String detalle) throws SQLException {
        Sql.ejecutar(ctx.cn, """
                INSERT INTO historial_tickets (ticket_id, usuario_id, accion, estado_id, nivel, responsable_id, detalle)
                SELECT id, ?, ?, estado_id, nivel_actual, responsable_id, ? FROM tickets WHERE id = ?""",
                ctx.yo == null ? null : ctx.yo.id(), accion, detalle, ticketId);
    }

    /** Técnico activo del rol indicado con menos tickets en curso (asignación automática). */
    public static Map<String, Object> tecnicoMenosCarga(Contexto ctx, String rol, Long excluir) throws SQLException {
        return Sql.fila(ctx.cn, """
                SELECT u.id, u.nombre, u.correo,
                       (SELECT count(*) FROM tickets t JOIN estados e ON e.id = t.estado_id
                         WHERE t.responsable_id = u.id AND NOT e.es_final) AS carga
                  FROM usuarios u
                 WHERE u.rol = ? AND u.activo AND u.verificado_en IS NOT NULL AND u.id <> ?
                 ORDER BY carga, u.id
                 LIMIT 1""", rol, excluir == null ? -1L : excluir);
    }

    // --------------------------------------------------------------- adjuntos

    /** Guarda los adjuntos del correo en disco y en la tabla adjuntos. Devuelve sus nombres. */
    public static List<String> guardarAdjuntos(Contexto ctx, long ticketId, String codigo, Long mensajeId)
            throws SQLException, IOException {
        List<Correos.Adjunto> lista = ctx.tomarAdjuntos();
        List<String> nombres = new ArrayList<>();
        if (lista.isEmpty()) {
            return nombres;
        }
        if (lista.size() > MAX_ADJUNTOS) {
            throw new ErrorNegocio("Se permiten como máximo " + MAX_ADJUNTOS + " adjuntos por correo y llegaron "
                    + lista.size() + ".");
        }
        for (Correos.Adjunto a : lista) {
            String ext = extension(a.nombre());
            if (!EXTENSIONES.contains(ext)) {
                throw new ErrorNegocio("El adjunto «" + a.nombre() + "» no está permitido. Tipos válidos: imágenes, PDF,"
                        + " documentos de Office, texto, CSV o ZIP.");
            }
            if (a.datos().length == 0) {
                throw new ErrorNegocio("El adjunto «" + a.nombre() + "» está vacío.");
            }
            if (a.datos().length > MAX_BYTES) {
                throw new ErrorNegocio("El adjunto «" + a.nombre() + "» supera los 5 MB.");
            }
        }
        Path dir = ctx.dirAdjuntos().resolve(codigo);
        Files.createDirectories(dir);
        for (Correos.Adjunto a : lista) {
            String ext = extension(a.nombre());
            String archivo = UUID.randomUUID() + "." + ext;
            Path destino = dir.resolve(archivo);
            Files.write(destino, a.datos());
            ctx.archivosCreados.add(destino);
            String nombre = nombreSeguro(a.nombre());
            Sql.ejecutar(ctx.cn, """
                    INSERT INTO adjuntos (ticket_id, mensaje_id, usuario_id, nombre_archivo, ruta, tipo, tamano)
                    VALUES (?, ?, ?, ?, ?, ?, ?)""",
                    ticketId, mensajeId, ctx.yoId(), nombre, codigo + "/" + archivo,
                    a.tipo() == null ? "application/octet-stream" : a.tipo(), (long) a.datos().length);
            nombres.add(nombre);
        }
        return nombres;
    }

    static String extension(String nombre) {
        int p = nombre.lastIndexOf('.');
        return p < 0 ? "" : nombre.substring(p + 1).toLowerCase(Locale.ROOT).strip();
    }

    static String nombreSeguro(String nombre) {
        String n = nombre.replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_").strip();
        return n.length() > 200 ? n.substring(n.length() - 200) : n;
    }

    /** Minúsculas y sin tildes, para comparar palabras clave. */
    public static String normalizar(String s) {
        String n = Normalizer.normalize(s == null ? "" : s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        return n.replaceAll("\\p{M}", "");
    }

    /** Horas consumidas del plazo técnico, en texto. */
    public static String plazo(Map<String, Object> t) {
        if (Sql.bool(t, "es_final")) {
            return "Concluido";
        }
        Object h = t.get("horas");
        double horas = h == null ? 0 : ((Number) h).doubleValue();
        int limite = ((Number) t.get("limite")).intValue();
        String base = String.format(Locale.ROOT, "%.1f de %d h (Nivel %d)", horas, limite, Math.max(nivel(t), 1));
        if (Sql.bool(t, "pausa_tiempo")) {
            return base + " — en pausa";
        }
        return horas > limite ? base + " — VENCIDO" : base;
    }
}
