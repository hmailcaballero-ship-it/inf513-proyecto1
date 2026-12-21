package bo.uagrm.helpdesk.servicio;

import bo.uagrm.helpdesk.comando.Contexto;
import bo.uagrm.helpdesk.comando.ErrorNegocio;
import bo.uagrm.helpdesk.comando.Params;
import bo.uagrm.helpdesk.comando.Resultado;
import bo.uagrm.helpdesk.db.Sql;
import bo.uagrm.helpdesk.util.Html;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** CU8 - Reportes y estadísticas por rango de fechas y bitácora de auditoría (Director). */
public final class CmdReportes {

    private static final ZoneId ZONA = ZoneId.of("America/La_Paz");

    private CmdReportes() {
    }

    public static void registrar(Map<String, Resultado.Accion> m) {
        m.put("REPORTE", CmdReportes::reporte);
        m.put("BITACORA", CmdReportes::bitacora);
    }

    private static Resultado reporte(Contexto ctx, Params p) throws Exception {
        LocalDate hasta = p.fecha(1, "hasta");
        LocalDate desde = p.fecha(0, "desde");
        if (hasta == null) {
            hasta = LocalDate.now(ZONA);
        }
        if (desde == null) {
            desde = hasta.minusDays(29);
        }
        if (hasta.isBefore(desde)) {
            throw new ErrorNegocio("La fecha hasta no puede ser anterior a la fecha desde.");
        }
        if (ChronoUnit.DAYS.between(desde, hasta) > 366) {
            throw new ErrorNegocio("El periodo del reporte no puede superar un año (366 días).");
        }
        OffsetDateTime ini = desde.atStartOfDay(ZONA).toOffsetDateTime();
        OffsetDateTime fin = hasta.plusDays(1).atStartOfDay(ZONA).toOffsetDateTime();
        StringBuilder sb = new StringBuilder(Html.nota("Periodo: " + desde + " a " + hasta
                + " (tickets creados en el periodo)."));

        Map<String, Object> k = Sql.fila(ctx.cn, """
                SELECT count(*) AS creados,
                       count(*) FILTER (WHERE e.codigo = 'resuelto') AS resueltos,
                       count(*) FILTER (WHERE e.codigo = 'cancelado') AS cancelados,
                       count(*) FILTER (WHERE NOT e.es_final) AS en_curso,
                       round(avg(extract(epoch FROM t.fecha_resolucion - t.created_at) / 3600)
                             FILTER (WHERE e.codigo = 'resuelto'), 1) AS horas_resolucion,
                       count(*) FILTER (WHERE e.codigo = 'resuelto'
                                        AND fn_horas_plazo(t.id) <= fn_limite_plazo(t.nivel_actual)) AS en_plazo,
                       count(*) FILTER (WHERE NOT e.es_final AND NOT e.pausa_tiempo
                                        AND fn_horas_plazo(t.id) > fn_limite_plazo(t.nivel_actual)) AS vencidos
                  FROM tickets t JOIN estados e ON e.id = t.estado_id
                 WHERE t.created_at >= ? AND t.created_at < ?""", ini, fin);
        long resueltos = Sql.largo(k, "resueltos");
        String cumplimiento = resueltos == 0 ? "—"
                : Math.round(100.0 * Sql.largo(k, "en_plazo") / resueltos) + " % (" + k.get("en_plazo") + " de " + resueltos + ")";
        sb.append(Html.h("Resumen")).append(Html.ficha("Tickets creados", k.get("creados"), "Resueltos", resueltos,
                "Cancelados", k.get("cancelados"), "En curso", k.get("en_curso"),
                "Vencidos en curso", k.get("vencidos"),
                "Tiempo promedio de resolución", k.get("horas_resolucion") == null ? "—" : k.get("horas_resolucion") + " h",
                "Cumplimiento del plazo técnico", cumplimiento));

        sb.append(Html.h("Por estado")).append(Html.tabla(Sql.lista(ctx.cn, """
                SELECT e.nombre AS nombre, count(t.id) AS cantidad FROM estados e
                  LEFT JOIN tickets t ON t.estado_id = e.id AND t.created_at >= ? AND t.created_at < ?
                 GROUP BY e.id, e.nombre, e.orden ORDER BY e.orden""", ini, fin),
                new String[]{"nombre", "cantidad"}, new String[]{"Estado", "Tickets"}));
        sb.append(Html.h("Por prioridad")).append(Html.tabla(Sql.lista(ctx.cn, """
                SELECT pr.nombre AS nombre, count(t.id) AS cantidad FROM prioridades pr
                  LEFT JOIN tickets t ON t.prioridad_id = pr.id AND t.created_at >= ? AND t.created_at < ?
                 GROUP BY pr.id, pr.nombre, pr.orden ORDER BY pr.orden""", ini, fin),
                new String[]{"nombre", "cantidad"}, new String[]{"Prioridad", "Tickets"}));
        sb.append(Html.h("Por categoría")).append(Html.tabla(Sql.lista(ctx.cn, """
                SELECT coalesce(c.nombre, 'Sin categoría') AS nombre, count(*) AS cantidad
                  FROM tickets t LEFT JOIN categorias c ON c.id = t.categoria_id
                 WHERE t.created_at >= ? AND t.created_at < ? GROUP BY c.nombre ORDER BY cantidad DESC""", ini, fin),
                new String[]{"nombre", "cantidad"}, new String[]{"Categoría", "Tickets"}));

        Map<String, Object> es = Sql.fila(ctx.cn, """
                SELECT count(*) FILTER (WHERE tipo = 'escalamiento') AS escalados,
                       count(*) FILTER (WHERE tipo = 'devolucion') AS devueltos
                  FROM escalamientos WHERE created_at >= ? AND created_at < ?""", ini, fin);
        Map<String, Object> de = Sql.fila(ctx.cn, """
                SELECT count(*) AS solicitadas, count(*) FILTER (WHERE decision = 'aprobada') AS aprobadas,
                       count(*) FILTER (WHERE decision = 'observada') AS observadas,
                       count(*) FILTER (WHERE decision = 'rechazada') AS rechazadas,
                       count(*) FILTER (WHERE decision = 'pendiente') AS pendientes
                  FROM derivaciones WHERE fecha_solicitud >= ? AND fecha_solicitud < ?""", ini, fin);
        long docentes = Sql.numero(ctx.cn, "SELECT count(*) FROM derivaciones_docentes WHERE enviado_en >= ? AND enviado_en < ?",
                ini, fin);
        sb.append(Html.h("Escalamientos y derivaciones")).append(Html.ficha("Escalados a Nivel 2", es.get("escalados"),
                "Devueltos a Nivel 1", es.get("devueltos"), "Consultas a docentes", docentes,
                "Derivaciones solicitadas", de.get("solicitadas"), "Aprobadas", de.get("aprobadas"),
                "Observadas", de.get("observadas"), "Rechazadas", de.get("rechazadas"), "Pendientes", de.get("pendientes")));

        sb.append(Html.h("Desempeño de los técnicos")).append(Html.tabla(Sql.lista(ctx.cn, """
                SELECT u.nombre, r.nombre AS rol,
                       (SELECT count(DISTINCT h.ticket_id) FROM historial_tickets h
                         WHERE h.usuario_id = u.id AND h.accion = 'resuelto' AND h.created_at >= ? AND h.created_at < ?) AS resueltos,
                       (SELECT count(*) FROM escalamientos x
                         WHERE x.origen_id = u.id AND x.tipo = 'escalamiento' AND x.created_at >= ? AND x.created_at < ?) AS escalados,
                       (SELECT count(*) FROM mensajes m
                         WHERE m.remitente_id = u.id AND m.created_at >= ? AND m.created_at < ?) AS mensajes,
                       (SELECT count(*) FROM tickets t JOIN estados e ON e.id = t.estado_id
                         WHERE t.responsable_id = u.id AND NOT e.es_final) AS en_curso
                  FROM usuarios u JOIN roles r ON r.codigo = u.rol
                 WHERE u.rol IN ('soporte_n1', 'soporte_n2') ORDER BY resueltos DESC, u.nombre""",
                ini, fin, ini, fin, ini, fin),
                new String[]{"nombre", "rol", "resueltos", "escalados", "mensajes", "en_curso"},
                new String[]{"Técnico", "Rol", "Resueltos", "Escalados", "Mensajes", "En curso hoy"}));

        sb.append(Html.h("Asistente de auto-resolución (FAQ)")).append(Html.tabla(Sql.lista(ctx.cn, """
                SELECT CASE resultado WHEN 'respondida' THEN 'Respondidas con la base de conocimiento'
                                      WHEN 'sin_resultado' THEN 'Sin respuesta (se recomendó un ticket)'
                                      ELSE 'Generaron ticket' END AS resultado, count(*) AS cantidad
                  FROM consultas_faq WHERE created_at >= ? AND created_at < ? GROUP BY resultado ORDER BY resultado""",
                ini, fin), new String[]{"resultado", "cantidad"}, new String[]{"Resultado", "Consultas"}));

        sb.append(Html.h("Uso del sistema por correo")).append(Html.tabla(Sql.lista(ctx.cn, """
                SELECT b.comando, count(*) AS total, count(*) FILTER (WHERE b.resultado = 'exito') AS exito,
                       count(*) FILTER (WHERE b.resultado = 'fallo') AS fallo,
                       count(*) FILTER (WHERE b.resultado = 'denegado') AS denegado
                  FROM bitacora b WHERE b.created_at >= ? AND b.created_at < ?
                 GROUP BY b.comando ORDER BY total DESC LIMIT 25""", ini, fin),
                new String[]{"comando", "total", "exito", "fallo", "denegado"},
                new String[]{"Comando", "Total", "Éxito", "Fallo", "Denegado"}));
        long remitentes = Sql.numero(ctx.cn, "SELECT count(DISTINCT correo) FROM bitacora WHERE created_at >= ? AND created_at < ?",
                ini, fin);
        sb.append(Html.nota("Remitentes distintos en el periodo: " + remitentes + "."));
        return Resultado.exito("Reporte del " + desde + " al " + hasta, sb.toString());
    }

    private static Resultado bitacora(Contexto ctx, Params p) throws Exception {
        String filtro = p.opcional(0);
        LocalDate desde = p.fecha(1, "desde");
        LocalDate hasta = p.fecha(2, "hasta");
        StringBuilder where = new StringBuilder("TRUE");
        List<Object> params = new ArrayList<>();
        if (filtro != null && !filtro.equals("*")) {
            String f = filtro.strip().toLowerCase();
            if (f.equals("exito") || f.equals("fallo") || f.equals("denegado")) {
                where.append(" AND b.resultado = ?");
                params.add(f);
            } else if (f.contains("@")) {
                where.append(" AND b.correo = ?");
                params.add(f);
            } else {
                where.append(" AND b.comando = ?");
                params.add(f.toUpperCase());
            }
        }
        if (desde != null) {
            where.append(" AND b.created_at >= ?");
            params.add(desde.atStartOfDay(ZONA).toOffsetDateTime());
        }
        if (hasta != null) {
            where.append(" AND b.created_at < ?");
            params.add(hasta.plusDays(1).atStartOfDay(ZONA).toOffsetDateTime());
        }
        List<Map<String, Object>> filas = Sql.lista(ctx.cn, """
                SELECT to_char(b.created_at, 'DD/MM/YYYY HH24:MI:SS') AS fecha, b.correo, coalesce(u.rol, 'publico') AS rol,
                       b.comando, b.resultado, b.detalle
                  FROM bitacora b LEFT JOIN usuarios u ON u.id = b.usuario_id
                 WHERE\s""" + where + " ORDER BY b.created_at DESC, b.id DESC LIMIT 50", params.toArray());
        return Resultado.exito(filas.size() + " registro(s) de auditoría", Html.tabla(filas,
                new String[]{"fecha", "correo", "rol", "comando", "resultado", "detalle"},
                new String[]{"Fecha", "Remitente", "Rol", "Comando", "Resultado", "Detalle"})
                + Html.nota("La bitácora es de solo inserción. Se muestran los 50 registros más recientes."));
    }
}
