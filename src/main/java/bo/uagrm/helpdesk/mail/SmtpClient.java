package bo.uagrm.helpdesk.mail;

import bo.uagrm.helpdesk.config.Config;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;

/**
 * Cliente SMTP (RFC 5321) sobre socket, puerto 25. Arma el mensaje MIME:
 * texto + HTML en UTF-8 y adjuntos en base64.
 */
public final class SmtpClient implements Correos.Enviador {

    private final String host;
    private final int puerto;
    private final String usuario;
    private final String clave;
    private final String ehlo;
    private final String remitente;
    private final String nombreRemitente;

    public SmtpClient(Config cfg) {
        host = cfg.get("SMTP_HOST", "mail.tecnoweb.org.bo");
        puerto = cfg.entero("SMTP_PORT", 25);
        usuario = cfg.get("SMTP_USER", null);
        clave = cfg.get("SMTP_PASSWORD", null);
        ehlo = cfg.get("SMTP_EHLO", "tecnoweb.org.bo");
        remitente = cfg.correoSistema();
        nombreRemitente = cfg.get("MAIL_FROM_NAME", "HelpDesk DEDTE");
    }

    @Override
    public void enviar(Correos.Saliente c) throws IOException {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, puerto), 20000);
            s.setSoTimeout(60000);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            OutputStream out = s.getOutputStream();
            esperar(in, 220, "conexión");
            enviarLinea(out, "EHLO " + ehlo);
            esperar(in, 250, "EHLO");
            if (usuario != null && clave != null) {
                enviarLinea(out, "AUTH LOGIN");
                esperar(in, 334, "AUTH");
                enviarLinea(out, b64(usuario));
                esperar(in, 334, "AUTH usuario");
                enviarLinea(out, b64(clave));
                esperar(in, 235, "AUTH (credenciales SMTP incorrectas)");
            }
            enviarLinea(out, "MAIL FROM:<" + remitente + ">");
            esperar(in, 250, "MAIL FROM");
            enviarLinea(out, "RCPT TO:<" + c.para + ">");
            esperar(in, 250, "RCPT TO (" + c.para + ")");
            enviarLinea(out, "DATA");
            esperar(in, 354, "DATA");
            String mensaje = construir(c, remitente, nombreRemitente);
            StringBuilder datos = new StringBuilder();
            for (String linea : mensaje.split("\r\n", -1)) {
                datos.append(linea.startsWith(".") ? "." + linea : linea).append("\r\n");
            }
            datos.append(".\r\n");
            out.write(datos.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            esperar(in, 250, "fin de DATA");
            enviarLinea(out, "QUIT");
        }
    }

    /** Mensaje MIME completo (cabeceras + cuerpo), con líneas CRLF. Lo usa también el simulador (.eml). */
    public static String construir(Correos.Saliente c, String remitente, String nombreRemitente) {
        String mixto = "mix_" + UUID.randomUUID().toString().replace("-", "");
        String alterno = "alt_" + UUID.randomUUID().toString().replace("-", "");
        String dominio = remitente.substring(remitente.indexOf('@') + 1);
        StringBuilder m = new StringBuilder();
        m.append("From: ").append(palabraCodificada(nombreRemitente)).append(" <").append(remitente).append(">\r\n");
        m.append("To: <").append(c.para).append(">\r\n");
        m.append("Subject: ").append(palabraCodificada(c.asunto)).append("\r\n");
        m.append("Date: ").append(ZonedDateTime.now().format(DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.ENGLISH))).append("\r\n");
        m.append("Message-ID: <").append(UUID.randomUUID()).append('@').append(dominio).append(">\r\n");
        if (c.enRespuestaA != null && c.enRespuestaA.matches("<[^<>\\r\\n]+>")) {
            m.append("In-Reply-To: ").append(c.enRespuestaA).append("\r\n");
            m.append("References: ").append(c.enRespuestaA).append("\r\n");
        }
        m.append("Auto-Submitted: auto-replied\r\n");
        m.append("MIME-Version: 1.0\r\n");
        m.append("Content-Type: multipart/mixed; boundary=\"").append(mixto).append("\"\r\n\r\n");
        m.append("--").append(mixto).append("\r\n");
        m.append("Content-Type: multipart/alternative; boundary=\"").append(alterno).append("\"\r\n\r\n");
        m.append("--").append(alterno).append("\r\n");
        m.append("Content-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n");
        m.append(b64Lineas(MimeParser.htmlATexto(c.html).getBytes(StandardCharsets.UTF_8))).append("\r\n");
        m.append("--").append(alterno).append("\r\n");
        m.append("Content-Type: text/html; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n");
        m.append(b64Lineas(c.html.getBytes(StandardCharsets.UTF_8))).append("\r\n");
        m.append("--").append(alterno).append("--\r\n");
        for (Correos.Adjunto a : c.adjuntos) {
            String nombre = palabraCodificada(a.nombre()).replace("\"", "");
            String tipo = a.tipo() == null || !a.tipo().matches("[\\w.+-]+/[\\w.+-]+") ? "application/octet-stream" : a.tipo();
            m.append("--").append(mixto).append("\r\n");
            m.append("Content-Type: ").append(tipo).append("; name=\"").append(nombre).append("\"\r\n");
            m.append("Content-Disposition: attachment; filename=\"").append(nombre).append("\"\r\n");
            m.append("Content-Transfer-Encoding: base64\r\n\r\n");
            m.append(b64Lineas(a.datos())).append("\r\n");
        }
        m.append("--").append(mixto).append("--\r\n");
        return m.toString();
    }

    /** RFC 2047: =?UTF-8?B?...?= en trozos de hasta 45 bytes, sin cortar caracteres. */
    static String palabraCodificada(String texto) {
        String t = texto.replaceAll("[\\r\\n]+", " ");
        if (t.chars().allMatch(ch -> ch >= 32 && ch < 127)) {
            return t;
        }
        StringBuilder r = new StringBuilder();
        StringBuilder trozo = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < t.length(); ) {
            int cp = t.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            int n = ch.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + n > 45) {
                r.append(r.length() == 0 ? "" : "\r\n ").append("=?UTF-8?B?").append(b64(trozo.toString())).append("?=");
                trozo.setLength(0);
                bytes = 0;
            }
            trozo.append(ch);
            bytes += n;
            i += Character.charCount(cp);
        }
        if (trozo.length() > 0) {
            r.append(r.length() == 0 ? "" : "\r\n ").append("=?UTF-8?B?").append(b64(trozo.toString())).append("?=");
        }
        return r.toString();
    }

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String b64Lineas(byte[] datos) {
        return Base64.getMimeEncoder(76, "\r\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(datos);
    }

    private static void enviarLinea(OutputStream out, String linea) throws IOException {
        out.write((linea + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /** Lee una respuesta (posiblemente multilínea "250-...") y verifica el código. */
    private static void esperar(BufferedReader in, int codigo, String paso) throws IOException {
        String linea;
        StringBuilder todo = new StringBuilder();
        do {
            linea = in.readLine();
            if (linea == null) {
                throw new IOException("SMTP: el servidor cerró la conexión en " + paso);
            }
            todo.append(linea).append(' ');
        } while (linea.length() > 3 && linea.charAt(3) == '-');
        if (!linea.startsWith(String.valueOf(codigo))) {
            String detalle = todo.toString().strip();
            if (detalle.toLowerCase(Locale.ROOT).contains("relay")) {
                detalle += " (el servidor solo acepta enviar desde IPs autorizadas: ejecute el sistema en el servidor"
                        + " del docente o configure SMTP_USER y SMTP_PASSWORD)";
            }
            throw new IOException("SMTP " + paso + ": " + detalle);
        }
    }
}
