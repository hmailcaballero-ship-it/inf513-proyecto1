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

/**
 * CU7 - Base de conocimiento (FAQ) para auto-resolución. El comando FAQ es el
 * asistente por correo: responde solo con la información de la base y, si no
 * encuentra respuesta, recomienda registrar un ticket.
 */
public final class CmdConocimiento {

    private CmdConocimiento() {
    }

    public static void registrar(Map<String, Resultado.Accion> m) {
        m.put("FAQ", CmdConocimiento::asistente);
        m.put("VERFAQ", CmdConocimiento::ver);
        m.put("LISFAQ", CmdConocimiento::listar);
        m.put("INSFAQ", CmdConocimiento::insertar);
        m.put("MODFAQ", CmdConocimiento::modificar);
    }

    /** Perfil del remitente (para filtrar las FAQ dirigidas a un perfil). */
    private static Integer perfil(Contexto ctx) {
        return ctx.yo == null || !ctx.es("usuario") ? null : ctx.yo.perfilId();
    }

    private static Resultado asistente(Contexto ctx, Params p) throws Exception {
        String consulta = p.texto(0, "consulta", 3, 500);
        // Consulta OR con las palabras significativas (letras y números), sin operadores del usuario.
        List<String> palabras = new ArrayList<>();
        for (String w : Flujo.normalizar(consulta).split("[^a-z0-9ñ]+")) {
            if (w.length() >= 3 && palabras.size() < 15) {
                palabras.add(w);
            }
        }
        List<Map<String, Object>> encontradas = new ArrayList<>();
        if (!palabras.isEmpty()) {
            encontradas = Sql.lista(ctx.cn, """
                    SELECT f.id, f.pregunta, f.respuesta, c.nombre AS categoria,
                           ts_rank(f.busqueda, to_tsquery('spanish', ?)) AS rango
                      FROM preguntas_frecuentes f LEFT JOIN categorias c ON c.id = f.categoria_id
                     WHERE f.activo AND (f.perfil_id IS NULL OR f.perfil_id = ?::smallint)
                       AND f.busqueda @@ to_tsquery('spanish', ?)
                     ORDER BY rango DESC, f.id LIMIT 3""",
                    String.join(" | ", palabras), perfil(ctx), String.join(" | ", palabras));
        }
        Long faqId = encontradas.isEmpty() ? null : Sql.largo(encontradas.get(0), "id");
        Sql.ejecutar(ctx.cn, "INSERT INTO consultas_faq (usuario_id, correo, consulta, faq_id, resultado) VALUES (?, ?, ?, ?, ?)",
                ctx.yo == null ? null : ctx.yo.id(), ctx.correo.remitente, consulta, faqId,
                encontradas.isEmpty() ? "sin_resultado" : "respondida");

        if (encontradas.isEmpty()) {
            String sugerencia = ctx.es("usuario")
                    ? "Le recomendamos registrar un ticket: INSTIC[\"asunto\",\"descripción de su problema\",\"categoría\"]."
                    : ctx.yo == null || !ctx.yo.verificado()
                    ? "Para registrar un ticket primero cree su cuenta: REGISTRAR[\"nombre\",\"perfil\",\"identificador\"]."
                    : "Puede revisar todas las preguntas con LISFAQ.";
            return Resultado.exito("Sin respuesta en la base de conocimiento", Html.p("No encontramos una respuesta"
                    + " para «" + consulta + "» en la base de conocimiento del DEDTE.") + Html.p(sugerencia));
        }
        StringBuilder sb = new StringBuilder(Html.p("Esto encontramos en la base de conocimiento del DEDTE:"));
        for (Map<String, Object> f : encontradas) {
            sb.append(Html.h("#" + f.get("id") + " " + f.get("pregunta")))
                    .append(Html.nota("Categoría: " + (f.get("categoria") == null ? "General" : f.get("categoria"))))
                    .append(Html.p((String) f.get("respuesta")));
        }
        sb.append(Html.nota(ctx.es("usuario")
                ? "¿No resolvió su problema? Registre un ticket con INSTIC[\"asunto\",\"descripción\",\"categoría\"]."
                : "Si su problema continúa, regístrese con REGISTRAR y luego cree un ticket con INSTIC."));
        return Resultado.exito(encontradas.size() + " respuesta(s) encontrada(s)", sb.toString());
    }

    private static Resultado ver(Contexto ctx, Params p) throws Exception {
        long id = p.entero(0, "id", 1, Long.MAX_VALUE / 2);
        Map<String, Object> f = Sql.fila(ctx.cn, """
                SELECT f.*, c.nombre AS categoria, pf.nombre AS perfil, u.nombre AS autor,
                       to_char(f.updated_at, 'DD/MM/YYYY HH24:MI') AS actualizada
                  FROM preguntas_frecuentes f LEFT JOIN categorias c ON c.id = f.categoria_id
                  LEFT JOIN perfiles pf ON pf.id = f.perfil_id JOIN usuarios u ON u.id = f.autor_id
                 WHERE f.id = ? AND (f.activo OR ?)""", id, ctx.esPersonal());
        if (f == null) {
            throw new ErrorNegocio("No existe la pregunta frecuente " + id + ".");
        }
        return Resultado.exito("Pregunta frecuente #" + id, Html.h((String) f.get("pregunta"))
                + Html.p((String) f.get("respuesta"))
                + Html.ficha("Categoría", f.get("categoria") == null ? "General" : f.get("categoria"),
                "Dirigida a", f.get("perfil") == null ? "Todos los perfiles" : f.get("perfil"),
                "Publicada", f.get("activo"), "Autor", f.get("autor"), "Actualizada", f.get("actualizada")));
    }

    private static Resultado listar(Contexto ctx, Params p) throws Exception {
        String filtro = p.opcional(0);
        String f = filtro == null ? "*" : Flujo.normalizar(filtro).strip();
        StringBuilder where = new StringBuilder(ctx.esPersonal() ? "TRUE" : "f.activo AND (f.perfil_id IS NULL OR f.perfil_id = ?::smallint)");
        List<Object> params = new ArrayList<>();
        if (!ctx.esPersonal()) {
            params.add(perfil(ctx));
        }
        String desc = "todas";
        if (f.equals("borradores")) {
            where.append(" AND NOT f.activo");
            desc = "borradores";
        } else if (!f.equals("*") && !f.equals("todas")) {
            Map<String, Object> cat = null;
            for (Map<String, Object> c : Sql.lista(ctx.cn, "SELECT id, nombre FROM categorias")) {
                if (Flujo.normalizar((String) c.get("nombre")).equals(f)) {
                    cat = c;
                }
            }
            if (cat != null) {
                where.append(" AND f.categoria_id = ?");
                params.add(cat.get("id"));
                desc = "categoría " + cat.get("nombre");
            } else {
                String like = "%" + filtro.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                where.append(" AND (f.pregunta ILIKE ? OR f.respuesta ILIKE ?)");
                params.add(like);
                params.add(like);
                desc = "texto «" + filtro.strip() + "»";
            }
        }
        List<Map<String, Object>> filas = Sql.lista(ctx.cn, """
                SELECT f.id, f.pregunta, coalesce(c.nombre, 'General') AS categoria,
                       coalesce(pf.nombre, 'Todos') AS perfil, CASE WHEN f.activo THEN 'Publicada' ELSE 'Borrador' END AS estado
                  FROM preguntas_frecuentes f LEFT JOIN categorias c ON c.id = f.categoria_id
                  LEFT JOIN perfiles pf ON pf.id = f.perfil_id
                 WHERE\s""" + where + " ORDER BY c.nombre NULLS FIRST, f.id LIMIT 100", params.toArray());
        String[] cols = ctx.esPersonal() ? new String[]{"id", "pregunta", "categoria", "perfil", "estado"}
                : new String[]{"id", "pregunta", "categoria"};
        String[] tit = ctx.esPersonal() ? new String[]{"ID", "Pregunta", "Categoría", "Perfil", "Estado"}
                : new String[]{"ID", "Pregunta", "Categoría"};
        return Resultado.exito(filas.size() + " pregunta(s) frecuente(s)", Html.nota("Filtro: " + desc + ".")
                + Html.tabla(filas, cols, tit) + Html.nota("Para leer una respuesta envíe VERFAQ[\"id\"]."));
    }

    private static Resultado insertar(Contexto ctx, Params p) throws Exception {
        String pregunta = p.texto(0, "pregunta", 10, 500);
        String respuesta = p.texto(1, "respuesta", 10, 5000);
        String catTxt = p.opcional(2);
        Short categoria = catTxt == null ? null : ((Number) CmdTickets.categoria(ctx, catTxt).get("id")).shortValue();
        String perfTxt = p.opcional(3);
        Short perfil = perfTxt == null ? null : ((Number) CmdUsuarios.perfil(ctx, perfTxt).get("id")).shortValue();
        Boolean publicar = p.siNo(4, "publicar");
        long id = Sql.insertar(ctx.cn, """
                INSERT INTO preguntas_frecuentes (categoria_id, perfil_id, pregunta, respuesta, autor_id, activo)
                VALUES (?, ?, ?, ?, ?, ?) RETURNING id""",
                categoria, perfil, pregunta, respuesta, ctx.yoId(), publicar == null || publicar);
        return ver(ctx, new Params("VERFAQ", List.of(String.valueOf(id))));
    }

    private static Resultado modificar(Contexto ctx, Params p) throws Exception {
        long id = p.entero(0, "id", 1, Long.MAX_VALUE / 2);
        if (Sql.valor(ctx.cn, "SELECT 1 FROM preguntas_frecuentes WHERE id = ? FOR UPDATE", id) == null) {
            throw new ErrorNegocio("No existe la pregunta frecuente " + id + ".");
        }
        String pregunta = p.textoOpcional(1, "pregunta", 10, 500);
        String respuesta = p.textoOpcional(2, "respuesta", 10, 5000);
        String catTxt = p.opcional(3);
        String perfTxt = p.opcional(4);
        Boolean publicar = p.siNo(5, "publicar");
        if (pregunta == null && respuesta == null && catTxt == null && perfTxt == null && publicar == null) {
            throw new ErrorNegocio("No indicó ningún dato para cambiar.");
        }
        Sql.ejecutar(ctx.cn, """
                UPDATE preguntas_frecuentes SET pregunta = coalesce(?, pregunta), respuesta = coalesce(?, respuesta),
                       activo = coalesce(?, activo) WHERE id = ?""", pregunta, respuesta, publicar, id);
        if (catTxt != null) {
            Short c = catTxt.equalsIgnoreCase("ninguna") ? null
                    : ((Number) CmdTickets.categoria(ctx, catTxt).get("id")).shortValue();
            Sql.ejecutar(ctx.cn, "UPDATE preguntas_frecuentes SET categoria_id = ? WHERE id = ?", c, id);
        }
        if (perfTxt != null) {
            Short pf = perfTxt.equalsIgnoreCase("ninguna") || perfTxt.equalsIgnoreCase("todos") ? null
                    : ((Number) CmdUsuarios.perfil(ctx, perfTxt).get("id")).shortValue();
            Sql.ejecutar(ctx.cn, "UPDATE preguntas_frecuentes SET perfil_id = ? WHERE id = ?", pf, id);
        }
        return ver(ctx, new Params("VERFAQ", List.of(String.valueOf(id))));
    }
}
