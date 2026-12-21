package bo.uagrm.helpdesk.util;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** Arma el HTML de los correos de respuesta (estilos en línea para clientes de correo). */
public final class Html {

    private static final String TABLA = "border-collapse:collapse;width:100%;font-size:13px;margin:6px 0 12px 0";
    private static final String TH = "background:#1f3a5f;color:#fff;text-align:left;padding:6px 8px;border:1px solid #1f3a5f";
    private static final String TD = "padding:5px 8px;border:1px solid #d5dbe3;vertical-align:top";
    private static final String CLAVE = "padding:5px 8px;border:1px solid #d5dbe3;background:#f1f4f8;font-weight:bold;width:32%;vertical-align:top";

    private Html() {
    }

    /** Escapa texto para HTML; null se muestra como «—». */
    public static String e(Object o) {
        if (o == null) {
            return "—";
        }
        String s = o instanceof BigDecimal b ? b.stripTrailingZeros().toPlainString() : o.toString();
        if (o instanceof Boolean b) {
            s = b ? "Sí" : "No";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;").replace("\n", "<br>");
    }

    public static String h(String titulo) {
        return "<h3 style=\"color:#1f3a5f;margin:14px 0 6px 0;font-size:15px\">" + e(titulo) + "</h3>";
    }

    public static String p(String texto) {
        return "<p style=\"margin:6px 0\">" + e(texto) + "</p>";
    }

    /** Párrafo con HTML ya armado (no escapa). */
    public static String pHtml(String html) {
        return "<p style=\"margin:6px 0\">" + html + "</p>";
    }

    public static String nota(String texto) {
        return "<p style=\"margin:6px 0;color:#5b6573;font-size:12px\">" + e(texto) + "</p>";
    }

    public static String codigo(String texto) {
        return "<code style=\"background:#eef2f7;padding:1px 4px;border-radius:3px\">" + e(texto) + "</code>";
    }

    /** Ficha de dos columnas: pares clave, valor. */
    public static String ficha(Object... pares) {
        StringBuilder sb = new StringBuilder("<table style=\"" + TABLA + "\">");
        for (int i = 0; i + 1 < pares.length; i += 2) {
            sb.append("<tr><td style=\"").append(CLAVE).append("\">").append(e(pares[i])).append("</td><td style=\"")
                    .append(TD).append("\">").append(e(pares[i + 1])).append("</td></tr>");
        }
        return sb.append("</table>").toString();
    }

    /** Tabla a partir de filas de la base: columnas = claves del mapa, titulos = encabezados. */
    public static String tabla(List<Map<String, Object>> filas, String[] columnas, String[] titulos) {
        if (filas.isEmpty()) {
            return nota("No hay registros.");
        }
        StringBuilder sb = new StringBuilder("<table style=\"" + TABLA + "\"><tr>");
        for (String t : titulos) {
            sb.append("<th style=\"").append(TH).append("\">").append(e(t)).append("</th>");
        }
        sb.append("</tr>");
        for (Map<String, Object> f : filas) {
            sb.append("<tr>");
            for (String c : columnas) {
                sb.append("<td style=\"").append(TD).append("\">").append(e(f.get(c))).append("</td>");
            }
            sb.append("</tr>");
        }
        return sb.append("</table>").toString();
    }

    /** Tabla a partir de listas de valores. */
    public static String tablaValores(String[] titulos, List<Object[]> filas) {
        if (filas.isEmpty()) {
            return nota("No hay registros.");
        }
        StringBuilder sb = new StringBuilder("<table style=\"" + TABLA + "\"><tr>");
        for (String t : titulos) {
            sb.append("<th style=\"").append(TH).append("\">").append(e(t)).append("</th>");
        }
        sb.append("</tr>");
        for (Object[] f : filas) {
            sb.append("<tr>");
            for (Object v : f) {
                sb.append("<td style=\"").append(TD).append("\">").append(e(v)).append("</td>");
            }
            sb.append("</tr>");
        }
        return sb.append("</table>").toString();
    }

    /** Bloque de resultado de un comando: verde si tuvo éxito, rojo si no. */
    public static String bloque(boolean exito, String comando, String titulo, String contenido) {
        String color = exito ? "#1e7b34" : "#b42318";
        String fondo = exito ? "#e8f5ec" : "#fdecea";
        String estado = exito ? "Éxito" : "Error";
        return "<div style=\"border:1px solid " + color + ";border-radius:6px;margin:12px 0;overflow:hidden\">"
                + "<div style=\"background:" + fondo + ";color:" + color + ";padding:8px 12px;font-weight:bold\">"
                + estado + ": " + e(comando) + (titulo == null || titulo.isBlank() ? "" : " — " + e(titulo)) + "</div>"
                + "<div style=\"padding:8px 12px\">" + contenido + "</div></div>";
    }

    /** Documento completo del correo. */
    public static String documento(String titulo, String contenido) {
        return "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"><title>" + e(titulo) + "</title></head>"
                + "<body style=\"font-family:Segoe UI,Arial,sans-serif;color:#1c2430;background:#f6f8fb;margin:0;padding:16px\">"
                + "<div style=\"max-width:820px;margin:0 auto;background:#fff;border:1px solid #d5dbe3;border-radius:8px\">"
                + "<div style=\"background:#1f3a5f;color:#fff;padding:14px 18px;border-radius:8px 8px 0 0\">"
                + "<div style=\"font-size:18px;font-weight:bold\">HelpDesk DEDTE</div>"
                + "<div style=\"font-size:12px;opacity:.85\">Departamento de Educación a Distancia y Tecnologías Educativas — sistema vía correo</div></div>"
                + "<div style=\"padding:12px 18px\">" + contenido + "</div>"
                + "<div style=\"padding:10px 18px;font-size:11px;color:#5b6573;border-top:1px solid #d5dbe3\">"
                + "Escriba el comando en el ASUNTO del correo, por ejemplo HELP. Los parámetros van entre corchetes y comillas: "
                + "COMANDO[\"valor1\",\"valor2\"]. Este correo fue generado automáticamente.</div></div></body></html>";
    }
}
