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
 * CU4 - Clasificar, enrutar, asignar y establecer la prioridad de los tickets;
 * escalamiento N1→N2 y devolución N2→N1; catálogos de categorías y unidades externas.
 */
public final class CmdGestion {

    private CmdGestion() {
    }

    public static void registrar(Map<String, Resultado.Accion> m) {
        m.put("CLASIFICAR", CmdGestion::clasificar);
        m.put("ASIGNAR", CmdGestion::asignar);
        m.put("LISTEC", CmdGestion::tecnicos);
        m.put("ESCALAR", CmdGestion::escalar);
        m.put("DEVOLVER", CmdGestion::devolver);
        m.put("INSCAT", CmdGestion::insCategoria);
        m.put("MODCAT", CmdGestion::modCategoria);
        m.put("LISUNI", CmdGestion::unidades);
        m.put("INSUNI", CmdGestion::insUnidad);
        m.put("MODUNI", CmdGestion::modUnidad);
    }

    // ------------------------------------------------------------------ tickets

    private static Resultado clasificar(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        Map<String, Object> t = Flujo.ticket(ctx, codigo, true);
        Flujo.exigir(ctx, t, "CLASIFICAR");
        String catTxt = p.opcional(1);
        String prioridad = p.opcion(2, "prioridad", false, "alta", "media", "baja");
        if (catTxt == null && prioridad == null) {
            throw new ErrorNegocio("Indique la nueva categoría, la nueva prioridad o ambas.");
        }
        Map<String, Object> cat = catTxt == null ? null : CmdTickets.categoria(ctx, catTxt);
        String antes = "Categoría: " + Html.e(t.get("categoria")) + ", prioridad: " + t.get("prioridad");
        if (cat != null) {
            Sql.ejecutar(ctx.cn, "UPDATE tickets SET categoria_id = ? WHERE id = ?",
                    ((Number) cat.get("id")).shortValue(), Flujo.id(t));
        }
        if (prioridad != null) {
            Sql.ejecutar(ctx.cn, "UPDATE tickets SET prioridad_id = (SELECT id FROM prioridades WHERE codigo = ?) WHERE id = ?",
                    prioridad, Flujo.id(t));
        }
        String despues = "Categoría: " + (cat == null ? Html.e(t.get("categoria")) : cat.get("nombre"))
                + ", prioridad: " + (prioridad == null ? t.get("prioridad") : prioridad);
        Flujo.historial(ctx, Flujo.id(t), "clasificado", "Antes → " + antes + ". Ahora → " + despues + ".");
        return Resultado.exito("Ticket " + codigo + " clasificado", Html.ficha("Antes", antes, "Ahora", despues));
    }

    private static Resultado asignar(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        String correo = p.correo(1, "correo del técnico");
        Map<String, Object> t = Flujo.ticket(ctx, codigo, true);
        Flujo.exigir(ctx, t, "ASIGNAR");
        String estado = (String) t.get("estado");
        if (estado.equals("pendiente_aprobacion") || estado.equals("espera_externa")) {
            throw new ErrorNegocio("El ticket " + codigo + " está «" + t.get("estado_nombre")
                    + "»; podrá reasignarlo cuando vuelva a En atención.");
        }
        Map<String, Object> tec = Sql.fila(ctx.cn, """
                SELECT id, nombre, rol FROM usuarios
                 WHERE correo = ? AND rol IN ('soporte_n1', 'soporte_n2') AND activo AND verificado_en IS NOT NULL""", correo);
        if (tec == null) {
            throw new ErrorNegocio(correo + " no es un técnico de soporte activo. Vea los técnicos con LISTEC.");
        }
        int nivel = tec.get("rol").equals("soporte_n1") ? 1 : 2;
        int nivelActual = Flujo.nivel(t);
        if (nivelActual != 0 && nivelActual != nivel) {
            throw new ErrorNegocio("El ticket está en el Nivel " + nivelActual + " y " + tec.get("nombre")
                    + " es de Nivel " + nivel + ". Para cambiar de nivel use ESCALAR o DEVOLVER.");
        }
        Long anterior = Sql.largoONulo(t, "responsable_id");
        if (anterior != null && anterior == Sql.largo(tec, "id")) {
            throw new ErrorNegocio("El ticket ya está asignado a " + tec.get("nombre") + ".");
        }
        Sql.ejecutar(ctx.cn, """
                UPDATE tickets SET responsable_id = ?, nivel_actual = ?,
                       estado_id = CASE WHEN estado_id = (SELECT id FROM estados WHERE codigo = 'abierto')
                                        THEN (SELECT id FROM estados WHERE codigo = 'en_atencion') ELSE estado_id END
                 WHERE id = ?""", tec.get("id"), (short) nivel, Flujo.id(t));
        Flujo.historial(ctx, Flujo.id(t), "asignado", "Reasignado por el Director a " + tec.get("nombre")
                + (anterior == null ? "" : " (antes: " + t.get("responsable") + ")") + ".");
        ctx.notificar(Sql.largo(tec, "id"), Flujo.id(t), "ticket_asignado", "El Director le asignó el ticket "
                + codigo + ": " + t.get("asunto"));
        if (anterior != null) {
            ctx.notificar(anterior, Flujo.id(t), "ticket_reasignado", "El ticket " + codigo
                    + " fue reasignado a " + tec.get("nombre") + ".");
        }
        return Resultado.exito("Ticket " + codigo + " asignado", Html.ficha("Ticket", codigo,
                "Nuevo responsable", tec.get("nombre") + " (Nivel " + nivel + ")",
                "Responsable anterior", anterior == null ? "Sin asignar" : t.get("responsable")));
    }

    private static Resultado tecnicos(Contexto ctx, Params p) throws Exception {
        String nivel = p.opcion(0, "nivel", false, "1", "2");
        List<Map<String, Object>> filas = Sql.lista(ctx.cn, """
                SELECT u.nombre, u.correo, r.nombre AS rol, u.activo,
                       (SELECT count(*) FROM tickets t JOIN estados e ON e.id = t.estado_id
                         WHERE t.responsable_id = u.id AND NOT e.es_final) AS en_curso,
                       (SELECT count(*) FROM tickets t JOIN estados e ON e.id = t.estado_id
                         WHERE t.responsable_id = u.id AND NOT e.es_final
                           AND fn_horas_plazo(t.id) > fn_limite_plazo(t.nivel_actual)) AS vencidos
                  FROM usuarios u JOIN roles r ON r.codigo = u.rol
                 WHERE u.rol IN ('soporte_n1', 'soporte_n2') AND (?::text IS NULL OR u.rol = ?::text)
                 ORDER BY u.rol, en_curso, u.nombre""",
                nivel == null ? null : "soporte_n" + nivel, nivel == null ? null : "soporte_n" + nivel);
        return Resultado.exito(filas.size() + " técnico(s)", Html.tabla(filas,
                new String[]{"nombre", "correo", "rol", "activo", "en_curso", "vencidos"},
                new String[]{"Nombre", "Correo", "Rol", "Activo", "En curso", "Vencidos"}));
    }

    private static Resultado escalar(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        String diagnostico = p.texto(1, "diagnóstico", 10, 2000);
        String acciones = p.texto(2, "acciones realizadas", 10, 2000);
        String justificacion = p.texto(3, "justificación", 10, 2000);
        Map<String, Object> t = Flujo.ticket(ctx, codigo, true);
        Flujo.exigir(ctx, t, "ESCALAR");
        Map<String, Object> n2 = Flujo.tecnicoMenosCarga(ctx, "soporte_n2", ctx.yoId());
        if (n2 == null) {
            throw new ErrorNegocio("No hay Soporte Nivel 2 activo para recibir el ticket. Informe al Director.");
        }
        Sql.ejecutar(ctx.cn, """
                INSERT INTO escalamientos (ticket_id, tipo, origen_id, destino_id, nivel_origen, nivel_destino,
                                           diagnostico, acciones_realizadas, justificacion)
                VALUES (?, 'escalamiento', ?, ?, 1, 2, ?, ?, ?)""",
                Flujo.id(t), ctx.yoId(), n2.get("id"), diagnostico, acciones, justificacion);
        Sql.ejecutar(ctx.cn, "UPDATE tickets SET responsable_id = ?, nivel_actual = 2 WHERE id = ?",
                n2.get("id"), Flujo.id(t));
        Flujo.historial(ctx, Flujo.id(t), "escalado", "Escalado a " + n2.get("nombre") + ". Justificación: " + justificacion);
        ctx.notificar(Sql.largo(n2, "id"), Flujo.id(t), "ticket_escalado", "Recibió el ticket " + codigo
                + " escalado por " + ctx.yo.nombre() + ".\nDiagnóstico: " + diagnostico + "\nAcciones realizadas: "
                + acciones + "\nJustificación: " + justificacion);
        ctx.notificar(Sql.largo(t, "usuario_id"), Flujo.id(t), "ticket_escalado", "Su ticket " + codigo
                + " fue escalado al Soporte Nivel 2 para una atención especializada (plazo: 48 horas).");
        return Resultado.exito("Ticket " + codigo + " escalado", Html.ficha("Ticket", codigo,
                "Nuevo responsable", n2.get("nombre") + " (Soporte Nivel 2, menor carga)", "Diagnóstico", diagnostico,
                "Acciones realizadas", acciones, "Justificación", justificacion));
    }

    private static Resultado devolver(Contexto ctx, Params p) throws Exception {
        String codigo = p.codigoTicket(0);
        String justificacion = p.texto(1, "justificación", 10, 2000);
        Map<String, Object> t = Flujo.ticket(ctx, codigo, true);
        Flujo.exigir(ctx, t, "DEVOLVER");
        Map<String, Object> n1 = Sql.fila(ctx.cn, """
                SELECT u.id, u.nombre FROM escalamientos es JOIN usuarios u ON u.id = es.origen_id
                 WHERE es.ticket_id = ? AND es.tipo = 'escalamiento' AND u.activo AND u.rol = 'soporte_n1'
                 ORDER BY es.id DESC LIMIT 1""", Flujo.id(t));
        if (n1 == null) {
            n1 = Flujo.tecnicoMenosCarga(ctx, "soporte_n1", null);
        }
        if (n1 == null) {
            throw new ErrorNegocio("No hay Soporte Nivel 1 activo para recibir el ticket.");
        }
        Sql.ejecutar(ctx.cn, """
                INSERT INTO escalamientos (ticket_id, tipo, origen_id, destino_id, nivel_origen, nivel_destino, justificacion)
                VALUES (?, 'devolucion', ?, ?, 2, 1, ?)""", Flujo.id(t), ctx.yoId(), n1.get("id"), justificacion);
        Sql.ejecutar(ctx.cn, "UPDATE tickets SET responsable_id = ?, nivel_actual = 1 WHERE id = ?",
                n1.get("id"), Flujo.id(t));
        Flujo.historial(ctx, Flujo.id(t), "devuelto", "Devuelto a " + n1.get("nombre") + ". Justificación: " + justificacion);
        ctx.notificar(Sql.largo(n1, "id"), Flujo.id(t), "ticket_devuelto", "El Soporte Nivel 2 le devolvió el ticket "
                + codigo + ".\nJustificación: " + justificacion);
        return Resultado.exito("Ticket " + codigo + " devuelto", Html.ficha("Ticket", codigo,
                "Devuelto a", n1.get("nombre") + " (Soporte Nivel 1)", "Justificación", justificacion));
    }

    // --------------------------------------------------------------- catálogos

    private static Resultado insCategoria(Contexto ctx, Params p) throws Exception {
        String nombre = p.texto(0, "nombre", 3, 80);
        String descripcion = p.textoOpcional(1, "descripción", 3, 500);
        String claves = palabrasClave(p.textoOpcional(2, "palabras clave", 2, 1000));
        existeNombre(ctx, "categorias", nombre, -1);
        long id = Sql.insertar(ctx.cn, "INSERT INTO categorias (nombre, descripcion, palabras_clave) VALUES (?, ?, ?) RETURNING id",
                nombre, descripcion, claves);
        return Resultado.exito("Categoría creada", Html.ficha("ID", id, "Nombre", nombre, "Descripción", descripcion,
                "Palabras clave", claves));
    }

    private static Resultado modCategoria(Contexto ctx, Params p) throws Exception {
        long id = p.entero(0, "id", 1, 32000);
        Map<String, Object> c = Sql.fila(ctx.cn, "SELECT * FROM categorias WHERE id = ? FOR UPDATE", (short) id);
        if (c == null) {
            throw new ErrorNegocio("No existe la categoría " + id + ". Vea las categorías con LISCAT.");
        }
        String nombre = p.textoOpcional(1, "nombre", 3, 80);
        if (nombre != null) {
            existeNombre(ctx, "categorias", nombre, id);
        }
        String descripcion = p.textoOpcional(2, "descripción", 3, 500);
        String claves = palabrasClave(p.textoOpcional(3, "palabras clave", 2, 1000));
        Boolean activa = p.siNo(4, "activa");
        if (Boolean.FALSE.equals(activa) && Sql.numero(ctx.cn,
                "SELECT count(*) FROM categorias WHERE activo AND id <> ?", (short) id) == 0) {
            throw new ErrorNegocio("Debe quedar al menos una categoría activa.");
        }
        Sql.ejecutar(ctx.cn, """
                UPDATE categorias SET nombre = coalesce(?, nombre), descripcion = coalesce(?, descripcion),
                       palabras_clave = coalesce(?, palabras_clave), activo = coalesce(?, activo) WHERE id = ?""",
                nombre, descripcion, claves, activa, (short) id);
        Map<String, Object> n = Sql.fila(ctx.cn, "SELECT * FROM categorias WHERE id = ?", (short) id);
        return Resultado.exito("Categoría actualizada", Html.ficha("ID", id, "Nombre", n.get("nombre"),
                "Descripción", n.get("descripcion"), "Palabras clave", n.get("palabras_clave"), "Activa", n.get("activo")));
    }

    private static Resultado unidades(Contexto ctx, Params p) throws Exception {
        List<Map<String, Object>> filas = Sql.lista(ctx.cn, (ctx.es("director")
                ? "SELECT id, nombre, descripcion, contacto, ubicacion, activo FROM unidades_externas"
                : "SELECT id, nombre, descripcion, contacto, ubicacion, activo FROM unidades_externas WHERE activo")
                + " ORDER BY id");
        return Resultado.exito(filas.size() + " unidad(es) externa(s)", Html.tabla(filas,
                new String[]{"id", "nombre", "descripcion", "contacto", "ubicacion", "activo"},
                new String[]{"ID", "Nombre", "Descripción", "Contacto", "Ubicación", "Activa"}));
    }

    private static Resultado insUnidad(Contexto ctx, Params p) throws Exception {
        String nombre = p.texto(0, "nombre", 3, 150);
        String descripcion = p.textoOpcional(1, "descripción", 3, 500);
        String contacto = p.textoOpcional(2, "contacto", 3, 300);
        String ubicacion = p.textoOpcional(3, "ubicación", 3, 300);
        existeNombre(ctx, "unidades_externas", nombre, -1);
        long id = Sql.insertar(ctx.cn, """
                INSERT INTO unidades_externas (nombre, descripcion, contacto, ubicacion) VALUES (?, ?, ?, ?) RETURNING id""",
                nombre, descripcion, contacto, ubicacion);
        return Resultado.exito("Unidad externa creada", Html.ficha("ID", id, "Nombre", nombre,
                "Descripción", descripcion, "Contacto", contacto, "Ubicación", ubicacion));
    }

    private static Resultado modUnidad(Contexto ctx, Params p) throws Exception {
        long id = p.entero(0, "id", 1, 32000);
        if (Sql.valor(ctx.cn, "SELECT 1 FROM unidades_externas WHERE id = ? FOR UPDATE", (short) id) == null) {
            throw new ErrorNegocio("No existe la unidad externa " + id + ". Vea las unidades con LISUNI.");
        }
        String nombre = p.textoOpcional(1, "nombre", 3, 150);
        if (nombre != null) {
            existeNombre(ctx, "unidades_externas", nombre, id);
        }
        String descripcion = p.textoOpcional(2, "descripción", 3, 500);
        String contacto = p.textoOpcional(3, "contacto", 3, 300);
        String ubicacion = p.textoOpcional(4, "ubicación", 3, 300);
        Boolean activa = p.siNo(5, "activa");
        Sql.ejecutar(ctx.cn, """
                UPDATE unidades_externas SET nombre = coalesce(?, nombre), descripcion = coalesce(?, descripcion),
                       contacto = coalesce(?, contacto), ubicacion = coalesce(?, ubicacion), activo = coalesce(?, activo)
                 WHERE id = ?""", nombre, descripcion, contacto, ubicacion, activa, (short) id);
        Map<String, Object> u = Sql.fila(ctx.cn, "SELECT * FROM unidades_externas WHERE id = ?", (short) id);
        return Resultado.exito("Unidad externa actualizada", Html.ficha("ID", id, "Nombre", u.get("nombre"),
                "Descripción", u.get("descripcion"), "Contacto", u.get("contacto"), "Ubicación", u.get("ubicacion"),
                "Activa", u.get("activo")));
    }

    /** Nombre único sin distinguir mayúsculas. La tabla es una constante del código, nunca un dato del correo. */
    private static void existeNombre(Contexto ctx, String tabla, String nombre, long excluir) throws SQLException {
        String sql = tabla.equals("categorias")
                ? "SELECT 1 FROM categorias WHERE lower(nombre) = lower(?) AND id <> ?"
                : "SELECT 1 FROM unidades_externas WHERE lower(nombre) = lower(?) AND id <> ?";
        if (Sql.valor(ctx.cn, sql, nombre, (short) excluir) != null) {
            throw new ErrorNegocio("Ya existe un registro con el nombre «" + nombre + "».");
        }
    }

    private static String palabrasClave(String claves) {
        if (claves == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String k : claves.split(",")) {
            String w = k.strip().toLowerCase();
            if (!w.isEmpty()) {
                sb.append(sb.length() == 0 ? "" : ",").append(w);
            }
        }
        return sb.toString();
    }
}
