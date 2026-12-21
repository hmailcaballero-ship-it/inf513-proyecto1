package bo.uagrm.helpdesk.servicio;

import bo.uagrm.helpdesk.comando.Contexto;
import bo.uagrm.helpdesk.comando.ErrorNegocio;
import bo.uagrm.helpdesk.comando.Params;
import bo.uagrm.helpdesk.comando.Resultado;
import bo.uagrm.helpdesk.db.Sql;
import bo.uagrm.helpdesk.mail.Correos;
import bo.uagrm.helpdesk.util.Html;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * CU3 - Registro de tickets con adjuntos, clasificación automática y código único.
 * CU6 - Consultar, filtrar y explorar el histórico de tickets.
 */
public final class CmdTickets {

    private static final int POR_PAGINA = 15;
    private static final String[] PALABRAS_ALTA = {"urgente", "examen", "evaluacion", "parcial", "final", "hoy",
            "bloquead", "no puedo ingresar", "no puedo entrar", "caido", "caida", "vence", "plazo", "inmediat"};
    private static final String[] PALABRAS_BAJA = {"consulta", "sugerencia", "informacion", "duda", "como puedo",
            "quisiera saber", "pregunta"};

    private CmdTickets() {
    }

    public static void registrar(Map<String, Resultado.Accion> m) {
        m.put("INSTIC", CmdTickets::insertar);
        m.put("LISCAT", CmdTickets::categorias);
        m.put("LISTIC", CmdTickets::listar);
        m.put("VERTIC", CmdTickets::ver);
        m.put("HISTIC", CmdTickets::historial);
        m.put("VERADJ", CmdTickets::adjunto);
    }

    // --------------------------------------------------------------------- CU3

    private static Resultado insertar(Contexto ctx, Params p) throws Exception {
        String asunto = p.texto(0, "asunto", 5, 200);
        String descripcion = ctx.textoOCuerpo(p, 1, "la descripción", 10, 5000);
        String catTxt = p.opcional(2);

        Map<String, Object> categoria;
        String origenCategoria;
        if (catTxt != null) {
            categoria = categoria(ctx, catTxt);
            origenCategoria = "indicada por el usuario";
        } else {
            categoria = clasificar(ctx, asunto + " " + descripcion);
            origenCategoria = categoria == null ? "sin categoría (no se reconocieron palabras clave)"
                    : "clasificación automática por palabras clave";
        }
        String prioridad = prioridad(asunto + " " + descripcion);

        long id = Sql.insertar(ctx.cn, """
                INSERT INTO tickets (usuario_id, categoria_id, prioridad_id, estado_id, asunto, descripcion)
                VALUES (?, ?, (SELECT id FROM prioridades WHERE codigo = ?), (SELECT id FROM estados WHERE codigo = 'abierto'), ?, ?)
                RETURNING id""",
                ctx.yoId(), categoria == null ? null : ((Number) categoria.get("id")).shortValue(), prioridad,
                asunto, descripcion);
        String codigo = (String) Sql.valor(ctx.cn, "SELECT codigo FROM tickets WHERE id = ?", id);
        Flujo.historial(ctx, id, "creado", "Categoría: " + (categoria == null ? "—" : categoria.get("nombre"))
                + " (" + origenCategoria + "). Prioridad: " + prioridad + ".");

        List<String> adjuntos = Flujo.guardarAdjuntos(ctx, id, codigo, null);

        // Enrutamiento: Soporte Nivel 1 activo con menos tickets en curso.
        Map<String, Object> tecnico = Flujo.tecnicoMenosCarga(ctx, "soporte_n1", null);
        String asignado;
        if (tecnico != null) {
            Sql.ejecutar(ctx.cn, """
                    UPDATE tickets SET responsable_id = ?, nivel_actual = 1,
                           estado_id = (SELECT id FROM estados WHERE codigo = 'en_atencion') WHERE id = ?""",
                    tecnico.get("id"), id);
            Sql.ejecutar(ctx.cn, """
                    INSERT INTO historial_tickets (ticket_id, usuario_id, accion, estado_id, nivel, responsable_id, detalle)
                    SELECT id, NULL, 'asignado', estado_id, nivel_actual, responsable_id, ? FROM tickets WHERE id = ?""",
                    "Asignación automática al Soporte Nivel 1 con menor carga.", id);
            ctx.notificar(Sql.largo(tecnico, "id"), id, "ticket_asignado", "Se le asignó el ticket " + codigo
                    + " (prioridad " + prioridad + "): " + asunto);
            asignado = tecnico.get("nombre") + " (Soporte Nivel 1)";
        } else {
            for (Map<String, Object> d : directores(ctx)) {
                ctx.notificar(Sql.largo(d, "id"), id, "ticket_sin_asignar", "El ticket " + codigo
                        + " quedó sin asignar porque no hay Soporte Nivel 1 activo. Asígnelo con ASIGNAR.");
            }
            asignado = "Pendiente (se asignará a un técnico)";
        }

        return Resultado.exito("Ticket " + codigo + " registrado", Html.pHtml("Su solicitud fue registrada con el código"
                + " <b style=\"font-size:16px\">" + Html.e(codigo) + "</b>. Guárdelo para el seguimiento.")
                + Html.ficha("Código", codigo, "Asunto", asunto, "Categoría",
                categoria == null ? "Sin categoría" : categoria.get("nombre"), "Prioridad", prioridad,
                "Atendido por", asignado, "Adjuntos", adjuntos.isEmpty() ? "Ninguno" : String.join(", ", adjuntos),
                "Plazo de atención", "24 horas en Nivel 1 (48 horas si se escala al Nivel 2)")
                + Html.pHtml("Consulte el avance con " + Html.codigo("VERTIC[\"" + codigo + "\"]")
                + " o agregue información con " + Html.codigo("RESPONDER[\"" + codigo + "\",\"mensaje\"]") + "."));
    }

    static List<Map<String, Object>> directores(Contexto ctx) throws SQLException {
        return Sql.lista(ctx.cn, "SELECT id, correo, nombre FROM usuarios WHERE rol = 'director' AND activo"
                + " AND verificado_en IS NOT NULL");
    }

    /** Categoría activa por id o por nombre (sin distinguir mayúsculas ni tildes). */
    static Map<String, Object> categoria(Contexto ctx, String texto) throws SQLException {
        String t = texto.strip();
        Map<String, Object> c = null;
        if (t.matches("\\d{1,4}")) {
            c = Sql.fila(ctx.cn, "SELECT id, nombre FROM categorias WHERE activo AND id = ?", Short.parseShort(t));
        }
        if (c == null) {
            for (Map<String, Object> f : Sql.lista(ctx.cn, "SELECT id, nombre FROM categorias WHERE activo")) {
                if (Flujo.normalizar((String) f.get("nombre")).equals(Flujo.normalizar(t))) {
                    c = f;
                }
            }
        }
        if (c == null) {
            List<String> nombres = new ArrayList<>();
            for (Map<String, Object> f : Sql.lista(ctx.cn, "SELECT nombre FROM categorias WHERE activo ORDER BY nombre")) {
                nombres.add((String) f.get("nombre"));
            }
            throw new ErrorNegocio("Categoría no válida «" + texto + "». Categorías: " + String.join(", ", nombres) + ".");
        }
        return c;
    }

    /** Clasificación por reglas: la categoría con más palabras clave presentes en el texto. */
    static Map<String, Object> clasificar(Contexto ctx, String texto) throws SQLException {
        String t = " " + Flujo.normalizar(texto).replaceAll("[^a-z0-9ñ]+", " ") + " ";
        Map<String, Object> mejor = null;
        int puntos = 0;
        for (Map<String, Object> c : Sql.lista(ctx.cn,
                "SELECT id, nombre, palabras_clave FROM categorias WHERE activo ORDER BY id")) {
            int n = 0;
            String claves = (String) c.get("palabras_clave");
            if (claves == null) {
                continue;
            }
            for (String clave : claves.split(",")) {
                String k = Flujo.normalizar(clave).strip();
                if (!k.isEmpty() && t.contains(" " + k)) {
                    n += k.contains(" ") ? 2 : 1;
                }
            }
            if (n > puntos) {
                puntos = n;
                mejor = c;
            }
        }
        return mejor;
    }

    static String prioridad(String texto) {
        String t = Flujo.normalizar(texto);
        for (String w : PALABRAS_ALTA) {
            if (t.contains(w)) {
                return "alta";
            }
        }
        for (String w : PALABRAS_BAJA) {
            if (t.contains(w)) {
                return "baja";
            }
        }
        return "media";
    }

    private static Resultado categorias(Contexto ctx, Params p) throws Exception {
        List<Map<String, Object>> filas = Sql.lista(ctx.cn, ctx.es("director")
                ? "SELECT id, nombre, descripcion, palabras_clave, activo FROM categorias ORDER BY id"
                : "SELECT id, nombre, descripcion FROM categorias WHERE activo ORDER BY id");
        return Resultado.exito(filas.size() + " categoría(s)", ctx.es("director")
                ? Html.tabla(filas, new String[]{"id", "nombre", "descripcion", "palabras_clave", "activo"},
                new String[]{"ID", "Nombre", "Descripción", "Palabras clave", "Activa"})
                : Html.tabla(filas, new String[]{"id", "nombre", "descripcion"},
                new String[]{"ID", "Nombre", "Descripción"}));
    }

    // --------------------------------------------------------------------- CU6

    private static Resultado listar(Contexto ctx, Params p) throws Exception {
        String filtro = p.opcional(0) == null ? "*" : p.opcional(0);
        LocalDate desde = p.fecha(1, "desde");
        LocalDate hasta = p.fecha(2, "hasta");
        long pagina = p.opcional(3) == null ? 1 : p.entero(3, "página", 1, 1000);
        if (desde != null && hasta != null && hasta.isBefore(desde)) {
            throw new ErrorNegocio("La fecha hasta no puede ser anterior a la fecha desde.");
        }

        Flujo.Filtro vis = Flujo.visibles(ctx);
        StringBuilder where = new StringBuilder(vis.sql());
        List<Object> params = new ArrayList<>(vis.params());
        String f = Flujo.normalizar(filtro).strip();
        String descripcion;
        switch (f) {
            case "*", "todos" -> descripcion = "todos";
            case "abierto", "en_atencion", "pendiente_aprobacion", "espera_externa", "resuelto", "cancelado" -> {
                where.append(" AND e.codigo = ?");
                params.add(f);
                descripcion = "estado " + f;
            }
            case "en_curso" -> {
                where.append(" AND NOT e.es_final");
                descripcion = "en curso";
            }
            case "alta", "media", "baja" -> {
                where.append(" AND p.codigo = ?");
                params.add(f);
                descripcion = "prioridad " + f;
            }
            case "vencidos" -> {
                where.append(" AND NOT e.es_final AND fn_horas_plazo(t.id) > fn_limite_plazo(t.nivel_actual)");
                descripcion = "vencidos";
            }
            case "sin_asignar" -> {
                where.append(" AND t.responsable_id IS NULL AND NOT e.es_final");
                descripcion = "sin asignar";
            }
            case "asignados" -> {
                where.append(" AND t.responsable_id = ?");
                params.add(ctx.yoId());
                descripcion = "asignados a mí";
            }
            case "n1", "n2" -> {
                where.append(" AND t.nivel_actual = ?");
                params.add(f.equals("n1") ? 1 : 2);
                descripcion = "Nivel " + f.substring(1);
            }
            default -> {
                Map<String, Object> cat = null;
                for (Map<String, Object> c : Sql.lista(ctx.cn, "SELECT id, nombre FROM categorias")) {
                    if (Flujo.normalizar((String) c.get("nombre")).equals(f)) {
                        cat = c;
                    }
                }
                if (cat != null) {
                    where.append(" AND t.categoria_id = ?");
                    params.add(cat.get("id"));
                    descripcion = "categoría " + cat.get("nombre");
                } else {
                    if (filtro.strip().length() < 2) {
                        throw new ErrorNegocio("El texto de búsqueda debe tener al menos 2 caracteres.");
                    }
                    String like = "%" + filtro.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                    where.append(" AND (t.busqueda @@ plainto_tsquery('spanish', fn_sin_tildes(?)) OR t.codigo ILIKE ? OR t.asunto ILIKE ?)");
                    params.add(filtro.strip());
                    params.add(like);
                    params.add(like);
                    descripcion = "texto «" + filtro.strip() + "»";
                }
            }
        }
        if (desde != null) {
            where.append(" AND t.created_at >= ?");
            params.add(desde.atStartOfDay(java.time.ZoneId.of("America/La_Paz")).toOffsetDateTime());
        }
        if (hasta != null) {
            where.append(" AND t.created_at < ?");
            params.add(hasta.plusDays(1).atStartOfDay(java.time.ZoneId.of("America/La_Paz")).toOffsetDateTime());
        }
        String base = """
                  FROM tickets t
                  JOIN estados e ON e.id = t.estado_id
                  JOIN prioridades p ON p.id = t.prioridad_id
                  JOIN usuarios s ON s.id = t.usuario_id
                  LEFT JOIN categorias c ON c.id = t.categoria_id
                  LEFT JOIN usuarios r ON r.id = t.responsable_id
                 WHERE\s""" + where;
        long total = Sql.numero(ctx.cn, "SELECT count(*) " + base, params.toArray());
        List<Object> pagParams = new ArrayList<>(params);
        pagParams.add(POR_PAGINA);
        pagParams.add((pagina - 1) * POR_PAGINA);
        List<Map<String, Object>> filas = Sql.lista(ctx.cn, """
                SELECT t.codigo, t.asunto, e.nombre AS estado, p.nombre AS prioridad, c.nombre AS categoria,
                       CASE WHEN t.nivel_actual IS NULL THEN '—' ELSE 'N' || t.nivel_actual END AS nivel,
                       s.nombre AS solicitante, r.nombre AS responsable,
                       to_char(t.created_at, 'DD/MM/YYYY HH24:MI') AS creado,
                       CASE WHEN e.es_final THEN 'Concluido'
                            WHEN e.pausa_tiempo THEN 'En pausa'
                            WHEN fn_horas_plazo(t.id) > fn_limite_plazo(t.nivel_actual) THEN 'VENCIDO'
                            ELSE fn_horas_plazo(t.id) || ' / ' || fn_limite_plazo(t.nivel_actual) || ' h' END AS plazo
                """ + base + " ORDER BY t.created_at DESC, t.id DESC LIMIT ? OFFSET ?", pagParams.toArray());
        long paginas = Math.max(1, (total + POR_PAGINA - 1) / POR_PAGINA);
        String[] cols = ctx.es("usuario")
                ? new String[]{"codigo", "asunto", "estado", "prioridad", "categoria", "responsable", "creado"}
                : new String[]{"codigo", "asunto", "estado", "prioridad", "categoria", "nivel", "solicitante",
                "responsable", "creado", "plazo"};
        String[] tit = ctx.es("usuario")
                ? new String[]{"Código", "Asunto", "Estado", "Prioridad", "Categoría", "Atendido por", "Creado"}
                : new String[]{"Código", "Asunto", "Estado", "Prioridad", "Categoría", "Nivel", "Solicitante",
                "Responsable", "Creado", "Plazo"};
        return Resultado.exito(total + " ticket(s)", Html.nota("Filtro: " + descripcion
                + (desde != null ? ", desde " + desde : "") + (hasta != null ? ", hasta " + hasta : "")
                + ". Página " + pagina + " de " + paginas + ".")
                + Html.tabla(filas, cols, tit)
                + (pagina < paginas ? Html.nota("Siguiente página: LISTIC[\"" + filtro + "\",\""
                + (desde == null ? "" : desde) + "\",\"" + (hasta == null ? "" : hasta) + "\",\"" + (pagina + 1) + "\"]") : ""));
    }

    private static Resultado ver(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        Map<String, Object> t = Flujo.ticket(ctx, codigo, false);
        long id = Flujo.id(t);
        StringBuilder sb = new StringBuilder();
        sb.append(Html.ficha("Código", t.get("codigo"), "Asunto", t.get("asunto"), "Estado", t.get("estado_nombre"),
                "Prioridad", t.get("prioridad_nombre"), "Categoría", t.get("categoria"),
                "Solicitante", t.get("solicitante") + " <" + t.get("solicitante_correo") + ">",
                "Responsable", t.get("responsable") == null ? "Sin asignar"
                        : t.get("responsable") + " (Nivel " + Flujo.nivel(t) + ")",
                "Creado", t.get("creado"), "Última actualización", t.get("actualizado"),
                "Resuelto", t.get("resuelto_en"), "Plazo técnico", Flujo.plazo(t)));
        sb.append(Html.h("Descripción")).append(Html.p((String) t.get("descripcion")));

        List<Map<String, Object>> mensajes = Sql.lista(ctx.cn, """
                SELECT to_char(m.created_at, 'DD/MM/YYYY HH24:MI') AS fecha, u.nombre AS autor,
                       CASE m.visibilidad WHEN 'interna' THEN 'Nota interna' ELSE 'Público' END AS tipo, m.contenido
                  FROM mensajes m JOIN usuarios u ON u.id = m.remitente_id
                 WHERE m.ticket_id = ? AND (m.visibilidad = 'publica' OR ?)
                 ORDER BY m.created_at, m.id""", id, ctx.esPersonal());
        sb.append(Html.h("Mensajes (" + mensajes.size() + ")")).append(Html.tabla(mensajes,
                new String[]{"fecha", "autor", "tipo", "contenido"}, new String[]{"Fecha", "Autor", "Tipo", "Mensaje"}));

        List<Map<String, Object>> adj = Sql.lista(ctx.cn, """
                SELECT a.id, a.nombre_archivo, round(a.tamano / 1024.0, 1) || ' KB' AS tamano, u.nombre AS subido_por,
                       to_char(a.created_at, 'DD/MM/YYYY HH24:MI') AS fecha
                  FROM adjuntos a JOIN usuarios u ON u.id = a.usuario_id WHERE a.ticket_id = ? ORDER BY a.id""", id);
        if (!adj.isEmpty()) {
            sb.append(Html.h("Adjuntos")).append(Html.tabla(adj,
                    new String[]{"id", "nombre_archivo", "tamano", "subido_por", "fecha"},
                    new String[]{"ID", "Archivo", "Tamaño", "Subido por", "Fecha"}))
                    .append(Html.nota("Para recibir un archivo envíe VERADJ[\"id\"]."));
        }

        List<Map<String, Object>> doc = Sql.lista(ctx.cn, """
                SELECT d.correo_docente, d.materia, to_char(d.enviado_en, 'DD/MM/YYYY HH24:MI') AS enviado,
                       coalesce(d.respuesta, 'Esperando respuesta') AS respuesta
                  FROM derivaciones_docentes d WHERE d.ticket_id = ? ORDER BY d.id""", id);
        List<Map<String, Object>> der = Sql.lista(ctx.cn, """
                SELECT ue.nombre AS unidad, CASE d.tipo WHEN 'A' THEN 'A - técnica' ELSE 'B - administrativa' END AS tipo,
                       d.decision, d.observacion, coalesce(d.respuesta_externa, '—') AS respuesta,
                       to_char(d.fecha_solicitud, 'DD/MM/YYYY HH24:MI') AS solicitada
                  FROM derivaciones d JOIN unidades_externas ue ON ue.id = d.unidad_id WHERE d.ticket_id = ? ORDER BY d.id""", id);
        if (!doc.isEmpty() && ctx.esPersonal()) {
            sb.append(Html.h("Consultas al docente")).append(Html.tabla(doc,
                    new String[]{"correo_docente", "materia", "enviado", "respuesta"},
                    new String[]{"Docente", "Materia", "Enviado", "Respuesta"}));
        }
        if (!der.isEmpty()) {
            sb.append(Html.h("Derivaciones a unidades externas")).append(Html.tabla(der,
                    new String[]{"unidad", "tipo", "decision", "observacion", "respuesta", "solicitada"},
                    new String[]{"Unidad", "Tipo", "Decisión", "Observación", "Respuesta", "Solicitada"}));
        }

        List<String> acciones = Flujo.acciones(ctx, t);
        if (!acciones.isEmpty()) {
            List<Object[]> filas = new ArrayList<>();
            for (Map<String, Object> c : Sql.lista(ctx.cn,
                    "SELECT codigo, sintaxis, descripcion FROM comandos WHERE codigo = ANY (?) ORDER BY orden",
                    (Object) ctx.cn.createArrayOf("varchar", acciones.toArray()))) {
                filas.add(new Object[]{c.get("codigo"), c.get("sintaxis"), c.get("descripcion")});
            }
            sb.append(Html.h("Acciones disponibles para usted")).append(Html.tablaValores(
                    new String[]{"Comando", "Sintaxis", "Qué hace"}, filas));
        }
        sb.append(Html.nota("Historial completo: HISTIC[\"" + codigo + "\"]"));
        return Resultado.exito("Ticket " + codigo, sb.toString());
    }

    private static Resultado historial(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        Map<String, Object> t = Flujo.ticket(ctx, codigo, false);
        List<Map<String, Object>> filas = Sql.lista(ctx.cn, """
                SELECT to_char(h.created_at, 'DD/MM/YYYY HH24:MI:SS') AS fecha, h.accion, e.nombre AS estado,
                       CASE WHEN h.nivel IS NULL THEN '—' ELSE 'N' || h.nivel END AS nivel,
                       r.nombre AS responsable, coalesce(u.nombre, 'Sistema') AS realizado_por, h.detalle
                  FROM historial_tickets h
                  JOIN estados e ON e.id = h.estado_id
                  LEFT JOIN usuarios r ON r.id = h.responsable_id
                  LEFT JOIN usuarios u ON u.id = h.usuario_id
                 WHERE h.ticket_id = ? AND (? OR h.accion <> 'nota_interna')
                 ORDER BY h.created_at, h.id""", Flujo.id(t), ctx.esPersonal());
        return Resultado.exito("Historial de " + codigo, Html.ficha("Ticket", codigo, "Asunto", t.get("asunto"),
                "Estado actual", t.get("estado_nombre"))
                + Html.tabla(filas, new String[]{"fecha", "accion", "estado", "nivel", "responsable", "realizado_por", "detalle"},
                new String[]{"Fecha", "Acción", "Estado", "Nivel", "Responsable", "Realizado por", "Detalle"})
                + Html.nota("El historial es de solo inserción: ningún registro puede modificarse ni borrarse."));
    }

    private static Resultado adjunto(Contexto ctx, Params p) throws Exception {
        long id = p.entero(0, "id del adjunto", 1, Long.MAX_VALUE / 2);
        Map<String, Object> a = Sql.fila(ctx.cn, """
                SELECT a.*, t.codigo FROM adjuntos a JOIN tickets t ON t.id = a.ticket_id WHERE a.id = ?""", id);
        if (a == null) {
            throw new ErrorNegocio("No existe el adjunto " + id + " o no tiene acceso a él.");
        }
        try {
            Flujo.ticket(ctx, (String) a.get("codigo"), false);
        } catch (ErrorNegocio e) {
            throw new ErrorNegocio("No existe el adjunto " + id + " o no tiene acceso a él.");
        }
        Path base = ctx.dirAdjuntos();
        Path archivo = base.resolve((String) a.get("ruta")).normalize();
        if (!archivo.startsWith(base) || !Files.isRegularFile(archivo)) {
            throw new ErrorNegocio("El archivo del adjunto " + id + " no se encuentra en el servidor.");
        }
        Resultado r = Resultado.exito("Adjunto " + a.get("nombre_archivo"), Html.p("Le enviamos el archivo «"
                + a.get("nombre_archivo") + "» del ticket " + a.get("codigo") + " como adjunto de este correo."));
        r.adjuntos.add(new Correos.Adjunto((String) a.get("nombre_archivo"), (String) a.get("tipo"),
                Files.readAllBytes(archivo)));
        return r;
    }
}
