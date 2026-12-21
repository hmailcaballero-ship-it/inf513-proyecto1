package bo.uagrm.helpdesk.mail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Enviador del simulador: en lugar de enviar por SMTP guarda cada correo en la
 * carpeta "salida" (HTML para verlo en el navegador y .eml para abrirlo en un
 * cliente de correo). Así se prueban los comandos sin depender del servidor.
 */
public final class EnviadorSimulado implements Correos.Enviador {

    private static final DateTimeFormatter FORMATO = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS");
    private final Path carpeta;
    private final String remitente;
    private final String nombreRemitente;
    public final List<Path> generados = new ArrayList<>();
    private int contador;

    public EnviadorSimulado(Path carpeta, String remitente, String nombreRemitente) {
        this.carpeta = carpeta;
        this.remitente = remitente;
        this.nombreRemitente = nombreRemitente;
    }

    @Override
    public void enviar(Correos.Saliente c) throws IOException {
        Files.createDirectories(carpeta);
        String base = LocalDateTime.now().format(FORMATO) + "_" + (++contador) + "_"
                + c.para.replaceAll("[^A-Za-z0-9.@_-]", "_");
        String cabecera = "<div style=\"font-family:Consolas,monospace;font-size:12px;background:#fffbe6;border:1px solid #e5c100;"
                + "padding:8px;margin:8px\"><b>SIMULADOR</b> — Para: " + escapar(c.para) + "<br>Asunto: " + escapar(c.asunto)
                + (c.adjuntos.isEmpty() ? "" : "<br>Adjuntos: " + c.adjuntos.size()) + "</div>";
        String html = c.html.replaceFirst("(?i)<body([^>]*)>", "<body$1>" + java.util.regex.Matcher.quoteReplacement(cabecera));
        Path archivo = carpeta.resolve(base + ".html");
        Files.writeString(archivo, html, StandardCharsets.UTF_8);
        Files.writeString(carpeta.resolve(base + ".eml"), SmtpClient.construir(c, remitente, nombreRemitente),
                StandardCharsets.UTF_8);
        for (Correos.Adjunto a : c.adjuntos) {
            Files.write(carpeta.resolve(base + "_" + a.nombre().replaceAll("[\\\\/:*?\"<>|]", "_")), a.datos());
        }
        generados.add(archivo);
    }

    private static String escapar(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
