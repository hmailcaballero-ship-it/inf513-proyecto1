package bo.uagrm.helpdesk.servicio;

import bo.uagrm.helpdesk.comando.Contexto;
import bo.uagrm.helpdesk.comando.ErrorNegocio;
import bo.uagrm.helpdesk.comando.Params;
import bo.uagrm.helpdesk.comando.Resultado;
import bo.uagrm.helpdesk.db.Sql;
import bo.uagrm.helpdesk.util.Html;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/**
 * CU5 - Intercambiar mensajes, administrar estados y notificar cambios del ticket:
 * respuestas, notas internas, resolución, cancelación, consulta al docente,
 * derivación a unidades externas (con aprobación del Director) y notificaciones.
 */
public final class CmdAtencion {

    private CmdAtencion() {
    }

    public static void registrar(Map<String, Resultado.Accion> m) {
        m.put("RESPONDER", CmdAtencion::responder);
        m.put("NOTA", CmdAtencion::nota);
        m.put("RESOLVER", CmdAtencion::resolver);
        m.put("CANCELAR", CmdAtencion::cancelar);
        m.put("DERIVDOC", CmdAtencion::derivarDocente);
        m.put("RESPDOC", CmdAtencion::respuestaDocente);
        m.put("DERIVAR", CmdAtencion::derivar);
        m.put("LISDERIV", CmdAtencion::pendientes);
        m.put("REVDERIV", CmdAtencion::revisar);
        m.put("RESPEXT", CmdAtencion::respuestaExterna);
        m.put("NOTIF", CmdAtencion::notificaciones);
    }

    // ---------------------------------------------------------------- mensajes

    private static Resultado responder(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        String mensaje = ctx.textoOCuerpo(p, 1, "el mensaje", 2, 5000);
        Map<String, Object> t = Flujo.ticket(ctx, codigo, true);
        Flujo.exigir(ctx, t, "RESPONDER");
        long id = Flujo.id(t);
        long mensajeId = Sql.insertar(ctx.cn, """
                INSERT INTO mensajes (ticket_id, remitente_id, contenido, visibilidad) VALUES (?, ?, ?, 'publica') RETURNING id""",
                id, ctx.yoId(), mensaje);
        List<String> adjuntos = Flujo.guardarAdjuntos(ctx, id, codigo, mensajeId);
        Flujo.historial(ctx, id, "mensaje", "Mensaje de " + ctx.yo.nombre()
                + (adjuntos.isEmpty() ? "" : " con " + adjuntos.size() + " adjunto(s)"));
        String texto = ctx.yo.nombre() + " escribió en el ticket " + codigo + ":\n\n" + mensaje
                + (adjuntos.isEmpty() ? "" : "\n\nAdjuntos: " + String.join(", ", adjuntos));
        if (Sql.largo(t, "usuario_id") != ctx.yoId()) {
            ctx.notificar(Sql.largo(t, "usuario_id"), id, "mensaje_nuevo", texto);
        }
        Long resp = Sql.largoONulo(t, "responsable_id");
        if (resp != null && resp != ctx.yoId()) {
            ctx.notificar(resp, id, "mensaje_nuevo", texto);
        }
        return Resultado.exito("Mensaje registrado en " + codigo, Html.ficha("Ticket", codigo, "Mensaje", mensaje,
                "Adjuntos", adjuntos.isEmpty() ? "Ninguno" : String.join(", ", adjuntos)));
    }

    private static Resultado nota(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        String nota = ctx.textoOCuerpo(p, 1, "la nota", 2, 5000);
        Map<String, Object> t = Flujo.ticket(ctx, codigo, true);
        Flujo.exigir(ctx, t, "NOTA");
        Sql.ejecutar(ctx.cn, "INSERT INTO mensajes (ticket_id, remitente_id, contenido, visibilidad) VALUES (?, ?, ?, 'interna')",
                Flujo.id(t), ctx.yoId(), nota);
        Flujo.historial(ctx, Flujo.id(t), "nota_interna", "Nota interna de " + ctx.yo.nombre());
        return Resultado.exito("Nota interna registrada en " + codigo, Html.ficha("Ticket", codigo, "Nota", nota)
                + Html.nota("Las notas internas solo las ve el personal del DEDTE."));
    }

    // ------------------------------------------------------------------ estados

    private static Resultado resolver(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        String solucion = ctx.textoOCuerpo(p, 1, "la solución", 10, 5000);
        Map<String, Object> t = Flujo.ticket(ctx, codigo, true);
        Flujo.exigir(ctx, t, "RESOLVER");
        long id = Flujo.id(t);
        Sql.ejecutar(ctx.cn, "INSERT INTO mensajes (ticket_id, remitente_id, contenido, visibilidad) VALUES (?, ?, ?, 'publica')",
                id, ctx.yoId(), "Solución: " + solucion);
        Sql.ejecutar(ctx.cn, """
                UPDATE tickets SET estado_id = (SELECT id FROM estados WHERE codigo = 'resuelto'), fecha_resolucion = now()
                 WHERE id = ?""", id);
        Flujo.historial(ctx, id, "resuelto", solucion);
        ctx.notificar(Sql.largo(t, "usuario_id"), id, "ticket_resuelto", "Su ticket " + codigo + " fue resuelto por "
                + ctx.yo.nombre() + ".\n\nSolución: " + solucion);
        return Resultado.exito("Ticket " + codigo + " resuelto", Html.ficha("Ticket", codigo, "Solución", solucion,
                "Tiempo consumido", Flujo.plazo(t).replace(" — VENCIDO", " (fuera de plazo)")));
    }

    private static Resultado cancelar(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        String motivo = p.texto(1, "motivo", 5, 1000);
        Map<String, Object> t = Flujo.ticket(ctx, codigo, true);
        Flujo.exigir(ctx, t, "CANCELAR");
        long id = Flujo.id(t);
        Flujo.cambiarEstado(ctx, id, "cancelado");
        Flujo.historial(ctx, id, "cancelado", motivo);
        String quien = ctx.es("director") ? "el Director" : "el solicitante";
        ctx.notificar(Sql.largo(t, "usuario_id"), id, "ticket_cancelado", "El ticket " + codigo + " fue cancelado por "
                + quien + ". Motivo: " + motivo);
        Long resp = Sql.largoONulo(t, "responsable_id");
        if (resp != null) {
            ctx.notificar(resp, id, "ticket_cancelado", "El ticket " + codigo + " fue cancelado por " + quien
                    + ". Motivo: " + motivo);
        }
        return Resultado.exito("Ticket " + codigo + " cancelado", Html.ficha("Ticket", codigo, "Motivo", motivo));
    }

    // ------------------------------------------------------- consulta al docente

    private static Resultado derivarDocente(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        String correo = p.correo(1, "correo del docente");
        String materia = p.texto(2, "materia", 2, 150);
        String detalle = ctx.textoOCuerpo(p, 3, "el detalle de la consulta", 10, 3000);
        if (correo.equalsIgnoreCase(ctx.cfg.correoSistema())) {
            throw new ErrorNegocio("El correo del docente no puede ser el del propio sistema.");
        }
        Map<String, Object> t = Flujo.ticket(ctx, codigo, true);
        Flujo.exigir(ctx, t, "DERIVDOC");
        long id = Flujo.id(t);
        Sql.ejecutar(ctx.cn, """
                INSERT INTO derivaciones_docentes (ticket_id, encargado_id, correo_docente, materia, detalle)
                VALUES (?, ?, ?, ?, ?)""", id, ctx.yoId(), correo, materia, detalle);
        Flujo.cambiarEstado(ctx, id, "espera_externa");
        Flujo.historial(ctx, id, "derivado_docente", "Consulta enviada al docente " + correo + " (" + materia + ").");
        ctx.enviarCorreo(correo, "[" + codigo + "] Consulta del DEDTE - " + materia,
                Html.p("Estimado(a) docente:")
                + Html.p("El Departamento de Educación a Distancia y Tecnologías Educativas (DEDTE) atiende la solicitud "
                + codigo + " relacionada con su materia " + materia + " y necesita su colaboración:")
                + Html.ficha("Solicitud", codigo, "Asunto", t.get("asunto"), "Solicitante", t.get("solicitante"),
                "Consulta del DEDTE", detalle, "Encargado", ctx.yo.nombre())
                + Html.pHtml("<b>Para responder, simplemente responda a este correo</b> (conserve el código " + codigo
                + " en el asunto). Su respuesta se registrará automáticamente en la solicitud."));
        ctx.notificar(Sql.largo(t, "usuario_id"), id, "consulta_docente", "Para atender su ticket " + codigo
                + " consultamos al docente de " + materia + ". Le avisaremos cuando responda.");
        return Resultado.exito("Consulta enviada al docente", Html.ficha("Ticket", codigo, "Docente", correo,
                "Materia", materia, "Detalle", detalle, "Nuevo estado", "En espera de respuesta externa (plazo en pausa)")
                + Html.nota("Cuando el docente responda el correo, su respuesta se registrará sola. También puede"
                + " registrarla con RESPDOC[\"" + codigo + "\",\"respuesta\"]."));
    }

    private static Resultado respuestaDocente(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        String respuesta = ctx.textoOCuerpo(p, 1, "la respuesta del docente", 2, 5000);
        Map<String, Object> t = Flujo.ticket(ctx, codigo, true);
        Flujo.exigir(ctx, t, "RESPDOC");
        Map<String, Object> d = Flujo.docenteAbierta(ctx, Flujo.id(t));
        aplicarRespuestaDocente(ctx, t, d, respuesta, "manual");
        return Resultado.exito("Respuesta del docente registrada", Html.ficha("Ticket", codigo,
                "Docente", d.get("correo_docente"), "Respuesta", respuesta, "Nuevo estado", "En atención"));
    }

    /** Registra la respuesta del docente (manual o recibida por correo) y reanuda la atención. */
    public static void aplicarRespuestaDocente(Contexto ctx, Map<String, Object> t, Map<String, Object> d,
                                               String respuesta, String origen) throws SQLException {
        long id = Flujo.id(t);
        Sql.ejecutar(ctx.cn, """
                UPDATE derivaciones_docentes SET respuesta = ?, respondido_en = now(), origen_respuesta = ? WHERE id = ?""",
                respuesta, origen, d.get("id"));
        Flujo.cambiarEstado(ctx, id, "en_atencion");
        Flujo.historial(ctx, id, "respuesta_docente", "Respuesta del docente " + d.get("correo_docente")
                + (origen.equals("correo") ? " (recibida por correo)" : "") + ": " + respuesta);
        Sql.ejecutar(ctx.cn, "INSERT INTO mensajes (ticket_id, remitente_id, contenido, visibilidad) VALUES (?, ?, ?, 'interna')",
                id, Sql.largo(d, "encargado_id"), "Respuesta del docente " + d.get("correo_docente") + ":\n" + respuesta);
        Long resp = Sql.largoONulo(t, "responsable_id");
        if (resp != null) {
            ctx.notificar(resp, id, "respuesta_docente", "El docente " + d.get("correo_docente")
                    + " respondió la consulta del ticket " + t.get("codigo") + ":\n\n" + respuesta);
        }
        ctx.notificar(Sql.largo(t, "usuario_id"), id, "respuesta_docente", "El docente respondió la consulta de su ticket "
                + t.get("codigo") + ". La atención continúa.");
    }

    /**
     * Respuesta de un docente que contesta el correo de DERIVDOC: si el remitente es el
     * docente consultado y el asunto trae el código del ticket, se registra sola.
     * Devuelve el código del ticket o null si el correo no es una respuesta de docente.
     */
    public static String recibirRespuestaDocente(Contexto ctx, String codigo, String texto) throws SQLException {
        Map<String, Object> d = Sql.fila(ctx.cn, """
                SELECT d.* FROM derivaciones_docentes d JOIN tickets t ON t.id = d.ticket_id
                 WHERE t.codigo = ? AND d.correo_docente = ? AND d.respondido_en IS NULL FOR UPDATE OF d""",
                codigo, ctx.correo.remitente);
        if (d == null) {
            return null;
        }
        Map<String, Object> t = Sql.fila(ctx.cn, Flujo.SELECT_TICKET + " WHERE t.id = ? FOR UPDATE OF t", d.get("ticket_id"));
        if (!"espera_externa".equals(t.get("estado"))) {
            return null;
        }
        aplicarRespuestaDocente(ctx, t, d, texto, "correo");
        return codigo;
    }

    // ---------------------------------------------------- derivación externa

    private static Resultado derivar(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        String unidadTxt = p.texto(1, "unidad", 1, 150);
        String tipo = p.opcion(2, "tipo", true, "A", "B");
        String informe = p.texto(3, "informe", 10, 3000);
        String justificacion = p.texto(4, "justificación", 10, 2000);
        Map<String, Object> t = Flujo.ticket(ctx, codigo, true);
        Flujo.exigir(ctx, t, "DERIVAR");
        Map<String, Object> u = unidadTxt.matches("\\d{1,4}")
                ? Sql.fila(ctx.cn, "SELECT id, nombre FROM unidades_externas WHERE activo AND id = ?", Short.parseShort(unidadTxt))
                : Sql.fila(ctx.cn, "SELECT id, nombre FROM unidades_externas WHERE activo AND lower(nombre) = lower(?)", unidadTxt);
        if (u == null) {
            throw new ErrorNegocio("Unidad externa no válida «" + unidadTxt + "». Vea las unidades con LISUNI.");
        }
        long id = Flujo.id(t);
        // Si una solicitud anterior fue observada, la nueva queda enlazada a ella.
        long anterior = Sql.numero(ctx.cn, """
                SELECT coalesce(max(d.id), 0) FROM derivaciones d
                 WHERE d.ticket_id = ? AND d.decision = 'observada'
                   AND NOT EXISTS (SELECT 1 FROM derivaciones x WHERE x.derivacion_anterior_id = d.id)""", id);
        Sql.ejecutar(ctx.cn, """
                INSERT INTO derivaciones (ticket_id, derivacion_anterior_id, solicitante_id, unidad_id, tipo, informe, justificacion)
                VALUES (?, ?, ?, ?, ?, ?, ?)""",
                id, anterior == 0 ? null : anterior, ctx.yoId(), u.get("id"), tipo, informe, justificacion);
        Flujo.cambiarEstado(ctx, id, "pendiente_aprobacion");
        Flujo.historial(ctx, id, "derivacion_solicitada", "Derivación tipo " + tipo + " a " + u.get("nombre")
                + ". Justificación: " + justificacion);
        for (Map<String, Object> dir : CmdTickets.directores(ctx)) {
            ctx.notificar(Sql.largo(dir, "id"), id, "derivacion_pendiente", ctx.yo.nombre() + " solicita derivar el ticket "
                    + codigo + " a " + u.get("nombre") + " (tipo " + tipo + ").\nInforme: " + informe
                    + "\nJustificación: " + justificacion + "\n\nPara decidir envíe REVDERIV[\"" + codigo
                    + "\",\"aprobada|observada|rechazada\",\"observación\"].");
        }
        return Resultado.exito("Derivación solicitada", Html.ficha("Ticket", codigo, "Unidad", u.get("nombre"),
                "Tipo", tipo.equals("A") ? "A - técnica (la unidad responde)" : "B - administrativa (se orienta al usuario)",
                "Informe", informe, "Justificación", justificacion,
                "Nuevo estado", "Pendiente de aprobación del Director (plazo en pausa)"));
    }

    private static Resultado pendientes(Contexto ctx, Params p) throws Exception {
        List<Map<String, Object>> filas = Sql.lista(ctx.cn, """
                SELECT t.codigo, t.asunto, ue.nombre AS unidad, d.tipo, s.nombre AS solicitante, d.informe, d.justificacion,
                       to_char(d.fecha_solicitud, 'DD/MM/YYYY HH24:MI') AS fecha
                  FROM derivaciones d
                  JOIN tickets t ON t.id = d.ticket_id
                  JOIN unidades_externas ue ON ue.id = d.unidad_id
                  JOIN usuarios s ON s.id = d.solicitante_id
                 WHERE d.decision = 'pendiente' ORDER BY d.fecha_solicitud""");
        return Resultado.exito(filas.size() + " derivación(es) pendiente(s)", Html.tabla(filas,
                new String[]{"codigo", "asunto", "unidad", "tipo", "solicitante", "informe", "justificacion", "fecha"},
                new String[]{"Ticket", "Asunto", "Unidad", "Tipo", "Solicitada por", "Informe", "Justificación", "Fecha"})
                + Html.nota("Decida con REVDERIV[\"codigo\",\"aprobada|observada|rechazada\",\"observación\"]."));
    }

    private static Resultado revisar(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        String decision = p.opcion(1, "decisión", true, "aprobada", "observada", "rechazada");
        String observacion = p.textoOpcional(2, "observación", 5, 2000);
        if (!decision.equals("aprobada") && observacion == null) {
            throw new ErrorNegocio("La observación es obligatoria al observar o rechazar una derivación.");
        }
        Map<String, Object> t = Flujo.ticket(ctx, codigo, true);
        Flujo.exigir(ctx, t, "REVDERIV");
        long id = Flujo.id(t);
        Map<String, Object> d = Sql.fila(ctx.cn, """
                SELECT d.*, ue.nombre AS unidad, ue.contacto, ue.ubicacion FROM derivaciones d
                  JOIN unidades_externas ue ON ue.id = d.unidad_id
                 WHERE d.ticket_id = ? AND d.decision = 'pendiente' FOR UPDATE OF d""", id);
        if (d == null) {
            throw new ErrorNegocio("El ticket " + codigo + " no tiene una derivación pendiente.");
        }
        Sql.ejecutar(ctx.cn, """
                UPDATE derivaciones SET decision = ?, observacion = ?, director_id = ?, fecha_revision = now() WHERE id = ?""",
                decision, observacion, ctx.yoId(), d.get("id"));
        String nuevo = !decision.equals("aprobada") ? "en_atencion" : d.get("tipo").equals("A") ? "espera_externa" : "resuelto";
        Flujo.cambiarEstado(ctx, id, nuevo);
        Flujo.historial(ctx, id, "derivacion_revisada", "Derivación " + decision + " por el Director"
                + (observacion == null ? "." : ". Observación: " + observacion));
        String verbo = decision.equals("aprobada") ? "aprobó" : decision.equals("observada") ? "observó" : "rechazó";
        ctx.notificar(Sql.largo(d, "solicitante_id"), id, "derivacion_revisada", "El Director " + verbo
                + " la derivación del ticket " + codigo + " a " + d.get("unidad") + "."
                + (observacion == null ? "" : "\nObservación: " + observacion)
                + (decision.equals("observada") ? "\nCorrija y vuelva a solicitarla con DERIVAR." : ""));
        if (nuevo.equals("espera_externa")) {
            ctx.notificar(Sql.largo(t, "usuario_id"), id, "ticket_derivado", "Su ticket " + codigo + " fue derivado a "
                    + d.get("unidad") + ". Le informaremos cuando tengamos la respuesta.");
        } else if (nuevo.equals("resuelto")) {
            StringBuilder orientacion = new StringBuilder("Su solicitud corresponde a " + d.get("unidad") + ".");
            if (d.get("ubicacion") != null) {
                orientacion.append("\nUbicación: ").append(d.get("ubicacion")).append('.');
            }
            if (d.get("contacto") != null) {
                orientacion.append("\nContacto: ").append(d.get("contacto")).append('.');
            }
            if (observacion != null) {
                orientacion.append('\n').append(observacion);
            }
            Sql.ejecutar(ctx.cn, "INSERT INTO mensajes (ticket_id, remitente_id, contenido, visibilidad) VALUES (?, ?, ?, 'publica')",
                    id, ctx.yoId(), orientacion.toString());
            Sql.ejecutar(ctx.cn, "UPDATE tickets SET fecha_resolucion = now() WHERE id = ?", id);
            Flujo.historial(ctx, id, "resuelto", "Derivación administrativa: se orientó al usuario hacia " + d.get("unidad") + ".");
            ctx.notificar(Sql.largo(t, "usuario_id"), id, "ticket_resuelto", "Su ticket " + codigo + " fue resuelto.\n\n"
                    + orientacion);
        }
        return Resultado.exito("Derivación " + decision, Html.ficha("Ticket", codigo, "Unidad", d.get("unidad"),
                "Tipo", d.get("tipo"), "Decisión", decision, "Observación", observacion,
                "Nuevo estado", Sql.valor(ctx.cn, "SELECT nombre FROM estados WHERE codigo = ?", nuevo)));
    }

    private static Resultado respuestaExterna(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        String respuesta = ctx.textoOCuerpo(p, 1, "la respuesta de la unidad", 5, 5000);
        Map<String, Object> t = Flujo.ticket(ctx, codigo, true);
        Flujo.exigir(ctx, t, "RESPEXT");
        long id = Flujo.id(t);
        Map<String, Object> d = Sql.fila(ctx.cn, """
                SELECT d.id, ue.nombre AS unidad FROM derivaciones d JOIN unidades_externas ue ON ue.id = d.unidad_id
                 WHERE d.ticket_id = ? AND d.decision = 'aprobada' AND d.tipo = 'A' AND d.fecha_respuesta_externa IS NULL
                 FOR UPDATE OF d""", id);
        if (d == null) {
            throw new ErrorNegocio("El ticket " + codigo + " no tiene una derivación técnica aprobada esperando respuesta.");
        }
        Sql.ejecutar(ctx.cn, "UPDATE derivaciones SET respuesta_externa = ?, fecha_respuesta_externa = now() WHERE id = ?",
                respuesta, d.get("id"));
        Flujo.cambiarEstado(ctx, id, "en_atencion");
        Flujo.historial(ctx, id, "respuesta_externa", "Respuesta de " + d.get("unidad") + ": " + respuesta);
        ctx.notificar(Sql.largo(t, "usuario_id"), id, "respuesta_externa", d.get("unidad")
                + " respondió sobre su ticket " + codigo + ". La atención continúa.");
        return Resultado.exito("Respuesta externa registrada", Html.ficha("Ticket", codigo, "Unidad", d.get("unidad"),
                "Respuesta", respuesta, "Nuevo estado", "En atención"));
    }

    // ------------------------------------------------------------ notificaciones

    private static Resultado notificaciones(Contexto ctx, Params p) throws Exception {
        List<Map<String, Object>> filas = Sql.lista(ctx.cn, """
                SELECT to_char(n.created_at, 'DD/MM/YYYY HH24:MI') AS fecha, t.codigo, n.contenido,
                       CASE WHEN n.leida_en IS NULL THEN 'Nueva' ELSE 'Leída' END AS estado
                  FROM notificaciones n LEFT JOIN tickets t ON t.id = n.ticket_id
                 WHERE n.usuario_id = ? ORDER BY n.created_at DESC, n.id DESC LIMIT 20""", ctx.yoId());
        int nuevas = Sql.ejecutar(ctx.cn, "UPDATE notificaciones SET leida_en = now() WHERE usuario_id = ? AND leida_en IS NULL",
                ctx.yoId());
        return Resultado.exito(nuevas + " notificación(es) nueva(s)", Html.tabla(filas,
                new String[]{"fecha", "codigo", "contenido", "estado"}, new String[]{"Fecha", "Ticket", "Notificación", "Estado"}));
    }
}
