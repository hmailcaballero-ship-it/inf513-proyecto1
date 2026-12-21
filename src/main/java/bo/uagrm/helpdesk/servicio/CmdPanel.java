package bo.uagrm.helpdesk.servicio;

import bo.uagrm.helpdesk.comando.Contexto;
import bo.uagrm.helpdesk.comando.ErrorNegocio;
import bo.uagrm.helpdesk.comando.Params;
import bo.uagrm.helpdesk.comando.Resultado;
import bo.uagrm.helpdesk.db.Sql;
import bo.uagrm.helpdesk.util.Html;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** CU2 - Dashboard por perfil (PANEL) y búsqueda global (BUSCAR). */
public final class CmdPanel {

    private CmdPanel() {
    }

    public static void registrar(Map<String, Resultado.Accion> m) {
        m.put("PANEL", CmdPanel::panel);
        m.put("BUSCAR", CmdPanel::buscar);
    }

    private static Resultado panel(Contexto ctx, Params p) throws Exception {
        long yo = ctx.yoId();
        StringBuilder sb = new StringBuilder();
        long nuevas = Sql.numero(ctx.cn, "SELECT count(*) FROM notificaciones WHERE usuario_id = ? AND leida_en IS NULL", yo);
        sb.append(Html.p("Hola " + ctx.yo.nombre() + ". Tiene " + nuevas + " notificación(es) sin leer (comando NOTIF)."));

        switch (ctx.rol) {
            case "usuario" -> {
                Map<String, Object> k = Sql.fila(ctx.cn, """
                        SELECT count(*) AS total,
                               count(*) FILTER (WHERE NOT e.es_final) AS en_curso,
                               count(*) FILTER (WHERE e.codigo = 'resuelto') AS resueltos,
                               count(*) FILTER (WHERE e.codigo = 'cancelado') AS cancelados,
                               count(*) FILTER (WHERE e.pausa_tiempo) AS en_espera
                          FROM tickets t JOIN estados e ON e.id = t.estado_id WHERE t.usuario_id = ?""", yo);
                sb.append(Html.h("Mis solicitudes")).append(Html.ficha("Total", k.get("total"), "En curso", k.get("en_curso"),
                        "En espera (docente, unidad o aprobación)", k.get("en_espera"), "Resueltas", k.get("resueltos"),
                        "Canceladas", k.get("cancelados")));
                sb.append(Html.h("Últimas solicitudes")).append(Html.tabla(Sql.lista(ctx.cn, """
                        SELECT t.codigo, t.asunto, e.nombre AS estado, to_char(t.updated_at, 'DD/MM/YYYY HH24:MI') AS actualizado
                          FROM tickets t JOIN estados e ON e.id = t.estado_id WHERE t.usuario_id = ?
                         ORDER BY t.updated_at DESC LIMIT 5""", yo),
                        new String[]{"codigo", "asunto", "estado", "actualizado"},
                        new String[]{"Código", "Asunto", "Estado", "Actualizado"}));
                sb.append(Html.nota("Nueva solicitud: INSTIC[\"asunto\",\"descripción\",\"categoría\"]. "
                        + "Antes de registrarla puede consultar FAQ[\"su pregunta\"]."));
            }
            case "soporte_n1", "soporte_n2" -> {
                Map<String, Object> k = Sql.fila(ctx.cn, """
                        SELECT count(*) FILTER (WHERE NOT e.es_final) AS en_curso,
                               count(*) FILTER (WHERE e.codigo = 'en_atencion') AS en_atencion,
                               count(*) FILTER (WHERE e.pausa_tiempo) AS en_pausa,
                               count(*) FILTER (WHERE NOT e.es_final AND NOT e.pausa_tiempo
                                                AND fn_horas_plazo(t.id) > fn_limite_plazo(t.nivel_actual)) AS vencidos,
                               count(*) FILTER (WHERE NOT e.es_final AND p.codigo = 'alta') AS alta
                          FROM tickets t JOIN estados e ON e.id = t.estado_id JOIN prioridades p ON p.id = t.prioridad_id
                         WHERE t.responsable_id = ?""", yo);
                long resueltos = Sql.numero(ctx.cn, """
                        SELECT count(DISTINCT h.ticket_id) FROM historial_tickets h
                         WHERE h.usuario_id = ? AND h.accion = 'resuelto' AND h.created_at >= now() - interval '30 days'""", yo);
                sb.append(Html.h("Mi bandeja (Soporte Nivel " + (ctx.es("soporte_n1") ? "1, plazo 24 h" : "2, plazo 48 h") + ")"))
                        .append(Html.ficha("Tickets en curso", k.get("en_curso"), "En atención", k.get("en_atencion"),
                                "En pausa (espera o aprobación)", k.get("en_pausa"), "Vencidos", k.get("vencidos"),
                                "Prioridad alta", k.get("alta"), "Resueltos en los últimos 30 días", resueltos));
                sb.append(Html.h("Tickets a mi cargo")).append(Html.tabla(Sql.lista(ctx.cn, """
                        SELECT t.codigo, t.asunto, p.nombre AS prioridad, e.nombre AS estado,
                               fn_horas_plazo(t.id) || ' / ' || fn_limite_plazo(t.nivel_actual) || ' h' AS plazo
                          FROM tickets t JOIN estados e ON e.id = t.estado_id JOIN prioridades p ON p.id = t.prioridad_id
                         WHERE t.responsable_id = ? AND NOT e.es_final
                         ORDER BY p.orden, t.created_at LIMIT 15""", yo),
                        new String[]{"codigo", "asunto", "prioridad", "estado", "plazo"},
                        new String[]{"Código", "Asunto", "Prioridad", "Estado", "Plazo consumido"}));
            }
            default -> {
                Map<String, Object> k = Sql.fila(ctx.cn, """
                        SELECT count(*) FILTER (WHERE NOT e.es_final) AS en_curso,
                               count(*) FILTER (WHERE NOT e.es_final AND t.responsable_id IS NULL) AS sin_asignar,
                               count(*) FILTER (WHERE NOT e.es_final AND t.nivel_actual = 1) AS n1,
                               count(*) FILTER (WHERE NOT e.es_final AND t.nivel_actual = 2) AS n2,
                               count(*) FILTER (WHERE NOT e.es_final AND NOT e.pausa_tiempo
                                                AND fn_horas_plazo(t.id) > fn_limite_plazo(t.nivel_actual)) AS vencidos,
                               count(*) FILTER (WHERE t.created_at >= date_trunc('day', now())) AS hoy,
                               count(*) FILTER (WHERE e.codigo = 'resuelto' AND t.fecha_resolucion >= now() - interval '30 days') AS resueltos_30
                          FROM tickets t JOIN estados e ON e.id = t.estado_id""");
                long derivaciones = Sql.numero(ctx.cn, "SELECT count(*) FROM derivaciones WHERE decision = 'pendiente'");
                sb.append(Html.h("Resumen general")).append(Html.ficha("Tickets en curso", k.get("en_curso"),
                        "Sin asignar", k.get("sin_asignar"), "En Nivel 1", k.get("n1"), "En Nivel 2", k.get("n2"),
                        "Vencidos", k.get("vencidos"), "Creados hoy", k.get("hoy"),
                        "Resueltos (30 días)", k.get("resueltos_30"), "Derivaciones por aprobar", derivaciones));
                sb.append(Html.h("Tickets por estado")).append(Html.tabla(Sql.lista(ctx.cn, """
                        SELECT e.nombre AS estado, count(t.id) AS cantidad FROM estados e
                          LEFT JOIN tickets t ON t.estado_id = e.id GROUP BY e.id, e.nombre, e.orden ORDER BY e.orden"""),
                        new String[]{"estado", "cantidad"}, new String[]{"Estado", "Cantidad"}));
                sb.append(Html.h("Carga de los técnicos")).append(Html.tabla(Sql.lista(ctx.cn, """
                        SELECT u.nombre, r.nombre AS rol,
                               count(t.id) FILTER (WHERE NOT e.es_final) AS en_curso,
                               count(t.id) FILTER (WHERE NOT e.es_final AND NOT e.pausa_tiempo
                                                   AND fn_horas_plazo(t.id) > fn_limite_plazo(t.nivel_actual)) AS vencidos
                          FROM usuarios u JOIN roles r ON r.codigo = u.rol
                          LEFT JOIN tickets t ON t.responsable_id = u.id LEFT JOIN estados e ON e.id = t.estado_id
                         WHERE u.rol IN ('soporte_n1', 'soporte_n2') AND u.activo
                         GROUP BY u.id, u.nombre, r.nombre ORDER BY r.nombre, en_curso DESC"""),
                        new String[]{"nombre", "rol", "en_curso", "vencidos"},
                        new String[]{"Técnico", "Rol", "En curso", "Vencidos"}));
                sb.append(Html.h("Usuarios")).append(Html.tabla(Sql.lista(ctx.cn, """
                        SELECT r.nombre AS rol, count(u.id) FILTER (WHERE u.activo AND u.verificado_en IS NOT NULL) AS activos,
                               count(u.id) FILTER (WHERE u.verificado_en IS NULL) AS pendientes,
                               count(u.id) FILTER (WHERE NOT u.activo) AS inactivos
                          FROM roles r LEFT JOIN usuarios u ON u.rol = r.codigo
                         WHERE r.asignable GROUP BY r.codigo, r.nombre ORDER BY r.nombre"""),
                        new String[]{"rol", "activos", "pendientes", "inactivos"},
                        new String[]{"Rol", "Activos", "Pendientes de verificar", "Inactivos"}));
            }
        }
        return Resultado.exito("Panel de " + Sql.valor(ctx.cn, "SELECT nombre FROM roles WHERE codigo = ?", ctx.rol),
                sb.toString());
    }

    private static Resultado buscar(Contexto ctx, Params p) throws Exception {
        String q = p.texto(0, "texto", 2, 100);
        String like = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        StringBuilder sb = new StringBuilder();
        int total = 0;

        Flujo.Filtro vis = Flujo.visibles(ctx);
        List<Object> params = new ArrayList<>(List.of(q, like, like));
        params.addAll(vis.params());
        List<Map<String, Object>> tickets = Sql.lista(ctx.cn, """
                SELECT t.codigo, t.asunto, e.nombre AS estado, to_char(t.created_at, 'DD/MM/YYYY') AS creado
                  FROM tickets t JOIN estados e ON e.id = t.estado_id
                 WHERE (t.busqueda @@ plainto_tsquery('spanish', fn_sin_tildes(?)) OR t.codigo ILIKE ? OR t.asunto ILIKE ?) AND\s"""
                + vis.sql() + " ORDER BY t.created_at DESC LIMIT 10", params.toArray());
        total += tickets.size();
        sb.append(Html.h("Tickets (" + tickets.size() + ")")).append(Html.tabla(tickets,
                new String[]{"codigo", "asunto", "estado", "creado"}, new String[]{"Código", "Asunto", "Estado", "Creado"}));

        List<Map<String, Object>> faqs = Sql.lista(ctx.cn, """
                SELECT f.id, f.pregunta, c.nombre AS categoria FROM preguntas_frecuentes f
                  LEFT JOIN categorias c ON c.id = f.categoria_id
                 WHERE f.activo AND (f.busqueda @@ plainto_tsquery('spanish', fn_sin_tildes(?)) OR f.pregunta ILIKE ?)
                 ORDER BY f.id LIMIT 10""", q, like);
        total += faqs.size();
        sb.append(Html.h("Preguntas frecuentes (" + faqs.size() + ")")).append(Html.tabla(faqs,
                new String[]{"id", "pregunta", "categoria"}, new String[]{"ID", "Pregunta", "Categoría"}));

        List<Map<String, Object>> comandos = Sql.lista(ctx.cn, """
                SELECT c.codigo, c.sintaxis, c.descripcion FROM comandos c
                  JOIN rol_comando rc ON rc.comando = c.codigo AND rc.rol = ?
                 WHERE c.codigo ILIKE ? OR c.descripcion ILIKE ? ORDER BY c.orden LIMIT 10""", ctx.rol, like, like);
        total += comandos.size();
        sb.append(Html.h("Comandos (" + comandos.size() + ")")).append(Html.tabla(comandos,
                new String[]{"codigo", "sintaxis", "descripcion"}, new String[]{"Comando", "Sintaxis", "Descripción"}));

        if (ctx.es("director")) {
            List<Map<String, Object>> usuarios = Sql.lista(ctx.cn, """
                    SELECT u.nombre, u.correo, r.nombre AS rol FROM usuarios u JOIN roles r ON r.codigo = u.rol
                     WHERE u.nombre ILIKE ? OR u.correo ILIKE ? OR u.identificador ILIKE ? ORDER BY u.nombre LIMIT 10""",
                    like, like, like);
            total += usuarios.size();
            sb.append(Html.h("Usuarios (" + usuarios.size() + ")")).append(Html.tabla(usuarios,
                    new String[]{"nombre", "correo", "rol"}, new String[]{"Nombre", "Correo", "Rol"}));
        }
        if (total == 0 && q.isBlank()) {
            throw new ErrorNegocio("Escriba un texto para buscar.");
        }
        return Resultado.exito(total + " resultado(s) para «" + q + "»", sb.toString());
    }
}
