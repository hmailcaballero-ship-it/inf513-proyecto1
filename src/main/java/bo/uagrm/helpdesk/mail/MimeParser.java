package bo.uagrm.helpdesk.mail;

import java.io.ByteArrayOutputStream;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decodifica un correo crudo (RFC 5322 / MIME): cabeceras plegadas, palabras
 * codificadas RFC 2047 (=?UTF-8?B?...?=), multipart anidado, base64,
 * quoted-printable, juegos de caracteres y nombres de adjuntos RFC 2231.
 */
public final class MimeParser {

    private static final Pattern PALABRA_CODIFICADA =
            Pattern.compile("=\\?([^?\\s]+)\\?([BbQq])\\?([^?]*)\\?=");
    private static final Pattern ESPACIO_ENTRE_PALABRAS =
            Pattern.compile("(=\\?[^?\\s]+\\?[BbQq]\\?[^?]*\\?=)\\s+(?==\\?)");
    private static final Pattern DIRECCION = Pattern.compile("<([^<>\\s]+@[^<>\\s]+)>");
    private static final Pattern DIRECCION_SUELTA = Pattern.compile("([A-Za-z0-9._%+'-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,})");

    private MimeParser() {
    }

    public static Correos.Entrante analizar(byte[] crudo) {
        // ISO-8859-1 conserva cada byte como un carácter: se decodifica después según el charset.
        String texto = new String(crudo, StandardCharsets.ISO_8859_1);
        Parte raiz = parte(texto);
        Correos.Entrante c = new Correos.Entrante();

        String from = decodificarCabecera(raiz.cabecera("from"));
        Matcher m = DIRECCION.matcher(from);
        if (m.find()) {
            c.remitente = m.group(1).toLowerCase(Locale.ROOT);
            c.nombreRemitente = from.substring(0, m.start()).replace("\"", "").strip();
        } else {
            Matcher s = DIRECCION_SUELTA.matcher(from);
            c.remitente = s.find() ? s.group(1).toLowerCase(Locale.ROOT) : null;
            c.nombreRemitente = "";
        }
        c.asunto = decodificarCabecera(raiz.cabecera("subject")).strip();
        String mid = raiz.cabecera("message-id").strip();
        c.messageId = mid.isEmpty() ? null : mid;
        c.autenticacion = raiz.cabeceras.getOrDefault("authentication-results", "");

        String autoSubmitted = raiz.cabecera("auto-submitted").toLowerCase(Locale.ROOT);
        String precedence = raiz.cabecera("precedence").toLowerCase(Locale.ROOT);
        c.automatico = (!autoSubmitted.isEmpty() && !autoSubmitted.startsWith("no"))
                || precedence.contains("bulk") || precedence.contains("junk") || precedence.contains("list")
                || !raiz.cabecera("x-autoreply").isEmpty()
                || !raiz.cabecera("x-autorespond").isEmpty()
                || !raiz.cabecera("list-id").isEmpty()
                || (c.remitente != null && (c.remitente.startsWith("mailer-daemon@")
                    || c.remitente.startsWith("postmaster@") || c.remitente.contains("no-reply")
                    || c.remitente.contains("noreply")));

        Recolector r = new Recolector();
        recorrer(raiz, r, c);
        if (r.texto != null) {
            c.cuerpo = r.texto;
        } else if (r.html != null) {
            c.cuerpo = htmlATexto(r.html);
        }
        c.cuerpo = c.cuerpo.replace("\r\n", "\n").replace('\r', '\n').strip();
        return c;
    }

    // ------------------------------------------------------------------ partes

    private static final class Parte {
        final Map<String, String> cabeceras = new LinkedHashMap<>();
        String cuerpo;

        String cabecera(String nombre) {
            return cabeceras.getOrDefault(nombre, "");
        }
    }

    private static final class Recolector {
        String texto;
        String html;
    }

    private static Parte parte(String texto) {
        Parte p = new Parte();
        int fin = texto.indexOf("\r\n\r\n");
        int saltar = 4;
        int finLf = texto.indexOf("\n\n");
        if (fin < 0 || (finLf >= 0 && finLf < fin)) {
            fin = finLf;
            saltar = 2;
        }
        String cab = fin < 0 ? texto : texto.substring(0, fin);
        p.cuerpo = fin < 0 ? "" : texto.substring(fin + saltar);

        String[] lineas = cab.split("\r?\n");
        StringBuilder actual = null;
        for (String l : lineas) {
            if (!l.isEmpty() && (l.charAt(0) == ' ' || l.charAt(0) == '\t') && actual != null) {
                actual.append(' ').append(l.strip());
            } else {
                guardarCabecera(p, actual);
                actual = new StringBuilder(l);
            }
        }
        guardarCabecera(p, actual);
        return p;
    }

    private static void guardarCabecera(Parte p, StringBuilder linea) {
        if (linea == null) {
            return;
        }
        int dp = linea.indexOf(":");
        if (dp <= 0) {
            return;
        }
        String nombre = linea.substring(0, dp).strip().toLowerCase(Locale.ROOT);
        String valor = linea.substring(dp + 1).strip();
        if (nombre.equals("authentication-results") && p.cabeceras.containsKey(nombre)) {
            p.cabeceras.put(nombre, p.cabeceras.get(nombre) + " ; " + valor);
        } else {
            p.cabeceras.putIfAbsent(nombre, valor);
        }
    }

    private static void recorrer(Parte p, Recolector r, Correos.Entrante c) {
        String ct = p.cabecera("content-type");
        String tipo = ct.isEmpty() ? "text/plain" : ct.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        Map<String, String> paramsCt = parametros(ct);

        if (tipo.startsWith("multipart/")) {
            String limite = paramsCt.get("boundary");
            if (limite == null) {
                return;
            }
            String sep = "--" + limite;
            String cuerpo = p.cuerpo;
            int i = indiceLinea(cuerpo, sep, 0);
            while (i >= 0) {
                int inicio = cuerpo.indexOf('\n', i);
                if (inicio < 0) {
                    break;
                }
                if (cuerpo.startsWith(sep + "--", i)) {
                    break;
                }
                int sig = indiceLinea(cuerpo, sep, inicio + 1);
                String contenido = sig < 0 ? cuerpo.substring(inicio + 1) : cuerpo.substring(inicio + 1, sig);
                if (contenido.endsWith("\r\n")) {
                    contenido = contenido.substring(0, contenido.length() - 2);
                } else if (contenido.endsWith("\n")) {
                    contenido = contenido.substring(0, contenido.length() - 1);
                }
                recorrer(parte(contenido), r, c);
                i = sig;
            }
            return;
        }

        String disp = p.cabecera("content-disposition");
        Map<String, String> paramsDisp = parametros(disp);
        String nombre = paramsDisp.get("filename");
        if (nombre == null) {
            nombre = paramsCt.get("name");
        }
        if (nombre != null) {
            nombre = decodificarCabecera(nombre);
        }
        boolean esAdjunto = nombre != null || disp.toLowerCase(Locale.ROOT).startsWith("attachment")
                || tipo.equals("message/rfc822");
        byte[] datos = decodificarCuerpo(p.cuerpo, p.cabecera("content-transfer-encoding"));

        if (!esAdjunto && tipo.equals("text/plain")) {
            if (r.texto == null) {
                r.texto = new String(datos, charset(paramsCt.get("charset")));
            }
        } else if (!esAdjunto && tipo.equals("text/html")) {
            if (r.html == null) {
                r.html = new String(datos, charset(paramsCt.get("charset")));
            }
        } else if (esAdjunto) {
            if (nombre == null || nombre.isBlank()) {
                nombre = tipo.equals("message/rfc822") ? "mensaje.eml" : "adjunto";
            }
            c.adjuntos.add(new Correos.Adjunto(nombre.strip(), tipo, datos));
        }
    }

    /** Busca una línea que empiece con el separador. */
    private static int indiceLinea(String s, String sep, int desde) {
        int i = s.indexOf(sep, desde);
        while (i >= 0) {
            if (i == 0 || s.charAt(i - 1) == '\n') {
                return i;
            }
            i = s.indexOf(sep, i + 1);
        }
        return -1;
    }

    // ------------------------------------------------------------ decodificación

    private static Charset charset(String nombre) {
        if (nombre == null || nombre.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(nombre.strip());
        } catch (Exception e) {
            return StandardCharsets.UTF_8;
        }
    }

    static byte[] decodificarCuerpo(String cuerpo, String cte) {
        String enc = cte.strip().toLowerCase(Locale.ROOT);
        byte[] bytes = cuerpo.getBytes(StandardCharsets.ISO_8859_1);
        if (enc.equals("base64")) {
            String limpio = cuerpo.replaceAll("[^A-Za-z0-9+/=]", "");
            try {
                return Base64.getMimeDecoder().decode(limpio);
            } catch (IllegalArgumentException e) {
                return new byte[0];
            }
        }
        if (enc.equals("quoted-printable")) {
            return quotedPrintable(cuerpo, false);
        }
        return bytes;
    }

    static byte[] quotedPrintable(String s, boolean guionBajoEsEspacio) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '=') {
                if (i + 1 < s.length() && (s.charAt(i + 1) == '\n' || s.charAt(i + 1) == '\r')) {
                    i++;
                    if (s.charAt(i) == '\r' && i + 1 < s.length() && s.charAt(i + 1) == '\n') {
                        i++;
                    }
                    continue;
                }
                if (i + 2 < s.length()) {
                    int hi = Character.digit(s.charAt(i + 1), 16);
                    int lo = Character.digit(s.charAt(i + 2), 16);
                    if (hi >= 0 && lo >= 0) {
                        out.write(hi * 16 + lo);
                        i += 2;
                        continue;
                    }
                }
                out.write('=');
            } else if (ch == '_' && guionBajoEsEspacio) {
                out.write(' ');
            } else {
                out.write(ch & 0xFF);
            }
        }
        return out.toByteArray();
    }

    /** Decodifica una cabecera: bytes UTF-8 crudos y palabras RFC 2047. */
    public static String decodificarCabecera(String valor) {
        if (valor == null || valor.isEmpty()) {
            return "";
        }
        String v = valor;
        boolean noAscii = v.chars().anyMatch(ch -> ch > 127);
        if (noAscii) {
            v = new String(v.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
        }
        v = ESPACIO_ENTRE_PALABRAS.matcher(v).replaceAll("$1");
        Matcher m = PALABRA_CODIFICADA.matcher(v);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            Charset cs = charset(m.group(1).split("\\*")[0]);
            byte[] b;
            if (m.group(2).equalsIgnoreCase("B")) {
                try {
                    b = Base64.getMimeDecoder().decode(m.group(3));
                } catch (IllegalArgumentException e) {
                    b = m.group(0).getBytes(StandardCharsets.US_ASCII);
                }
            } else {
                b = quotedPrintable(m.group(3), true);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(new String(b, cs)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** Parámetros de Content-Type / Content-Disposition, con RFC 2231 (name*=utf-8''...). */
    static Map<String, String> parametros(String cabecera) {
        Map<String, String> r = new LinkedHashMap<>();
        Map<String, StringBuilder> partes = new LinkedHashMap<>();
        Map<String, Boolean> codificado = new LinkedHashMap<>();
        if (cabecera == null) {
            return r;
        }
        int i = cabecera.indexOf(';');
        if (i < 0) {
            return r;
        }
        String resto = cabecera.substring(i + 1);
        int pos = 0;
        while (pos < resto.length()) {
            int igual = resto.indexOf('=', pos);
            if (igual < 0) {
                break;
            }
            String clave = resto.substring(pos, igual).replace(";", "").strip().toLowerCase(Locale.ROOT);
            pos = igual + 1;
            String valor;
            if (pos < resto.length() && resto.charAt(pos) == '"') {
                StringBuilder sb = new StringBuilder();
                pos++;
                while (pos < resto.length() && resto.charAt(pos) != '"') {
                    if (resto.charAt(pos) == '\\' && pos + 1 < resto.length()) {
                        pos++;
                    }
                    sb.append(resto.charAt(pos++));
                }
                pos++;
                valor = sb.toString();
                int pc = resto.indexOf(';', pos);
                pos = pc < 0 ? resto.length() : pc + 1;
            } else {
                int pc = resto.indexOf(';', pos);
                valor = (pc < 0 ? resto.substring(pos) : resto.substring(pos, pc)).strip();
                pos = pc < 0 ? resto.length() : pc + 1;
            }
            // RFC 2231: name*0*=..., name*1*=..., name*=utf-8''...
            String base = clave;
            boolean esCod = false;
            if (base.endsWith("*")) {
                esCod = true;
                base = base.substring(0, base.length() - 1);
            }
            int ast = base.indexOf('*');
            if (ast >= 0) {
                base = base.substring(0, ast);
            }
            partes.computeIfAbsent(base, k -> new StringBuilder()).append(valor);
            codificado.merge(base, esCod, (a, b) -> a || b);
        }
        for (Map.Entry<String, StringBuilder> e : partes.entrySet()) {
            String v = e.getValue().toString();
            if (codificado.get(e.getKey())) {
                int a1 = v.indexOf('\'');
                int a2 = a1 < 0 ? -1 : v.indexOf('\'', a1 + 1);
                String cs = a1 > 0 ? v.substring(0, a1) : "UTF-8";
                String dato = a2 >= 0 ? v.substring(a2 + 1) : v;
                try {
                    v = URLDecoder.decode(dato.replace("+", "%2B"), charset(cs));
                } catch (IllegalArgumentException ex) {
                    v = dato;
                }
            }
            r.put(e.getKey(), v);
        }
        return r;
    }

    /** Convierte HTML en texto simple (para correos que solo traen HTML). */
    public static String htmlATexto(String html) {
        String t = html.replaceAll("(?is)<(script|style|head)[^>]*>.*?</\\1>", " ")
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</(p|div|tr|li|h[1-6])>", "\n")
                .replaceAll("<[^>]+>", "")
                .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&");
        return t.replaceAll("[ \\t]+", " ").replaceAll("\\n\\s*\\n+", "\n\n").strip();
    }
}
