package bo.uagrm.helpdesk.util;

import java.io.IOException;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bitácoras locales exigidas por el proyecto:
 * logs/access.log (cada comando recibido) y logs/error.log (errores con su traza).
 *
 * En la consola cada correo se muestra como un bloque ordenado:
 * <pre>
 * ┌─ Correo recibido ─────────────────────────────── 19:05:40
 * │ De        : juan@gmail.com
 * │ Asunto    : HELP
 * │ Rol       : Público
 * │ Comando   : HELP → ÉXITO (35 ms) · 7 comandos disponibles para Público
 * │ Respuesta : NO ENVIADA · el servidor de correo no permite enviar desde esta IP
 * └──────────────────────────────────────────────────────────
 * </pre>
 */
public final class Log {

    private static final DateTimeFormatter FORMATO = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final int ANCHO = 64;
    private static final Map<String, String> ROLES = Map.of(
            "publico", "Público (sin cuenta verificada)", "usuario", "Usuario", "soporte_n1", "Soporte Nivel 1",
            "soporte_n2", "Soporte Nivel 2", "director", "Director", "docente", "Docente");
    private static final Pattern IP = Pattern.compile("\\[(\\d{1,3}(?:\\.\\d{1,3}){3})]");

    private static Path carpeta = Path.of("logs");
    private static PrintStream out = System.out;
    private static boolean unicode = false;
    private static String flecha = "->";
    private static String punto = "-";
    private static boolean color = false;
    private static boolean enBloque = false;
    private static boolean simulado = false;

    private Log() {
    }

    public static synchronized void iniciar(Path dir) throws IOException {
        carpeta = dir;
        Files.createDirectories(dir);
    }

    /**
     * Prepara la consola: escribe con la codificación real de la terminal (en Windows suele ser 850 o 437,
     * por eso antes se veía "v├¡a" en lugar de "vía"), usa marcos Unicode solo si la terminal puede mostrarlos
     * y colores solo en terminales que los entienden (Windows Terminal, VS Code, Linux).
     */
    public static synchronized void prepararConsola(String colores) {
        Charset cs = StandardCharsets.UTF_8;
        String enc = System.getProperty("stdout.encoding");
        try {
            if (enc != null && System.console() != null) {   // salida redirigida a archivo o tubería: UTF-8
                cs = Charset.forName(enc);
            }
        } catch (RuntimeException ignorada) {
            cs = StandardCharsets.UTF_8;
        }
        out = new PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, cs);
        System.setOut(out);
        System.setErr(new PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.err), true, cs));
        CharsetEncoder enc2 = cs.newEncoder();
        unicode = enc2.canEncode("┌─│└═");
        flecha = enc2.canEncode("→") ? "→" : "->";
        punto = enc2.canEncode("·") ? "·" : "-";
        boolean terminalAnsi = System.getenv("WT_SESSION") != null || System.getenv("TERM_PROGRAM") != null
                || System.getenv("ConEmuANSI") != null
                || (System.getenv("TERM") != null && !System.getProperty("os.name", "").startsWith("Windows"));
        color = System.getenv("NO_COLOR") == null && !"false".equalsIgnoreCase(colores) && terminalAnsi;
    }

    /** En el simulador las respuestas no se envían: se guardan en archivos. */
    public static void modoSimulado(boolean s) {
        simulado = s;
    }

    private static String ahora() {
        return LocalDateTime.now().format(FORMATO);
    }

    private static String hora() {
        return LocalDateTime.now().format(HORA);
    }

    // ------------------------------------------------------------- consola

    private static String c(String codigo, String texto) {
        return color ? "\u001B[" + codigo + "m" + texto + "\u001B[0m" : texto;
    }

    private static String verde(String t) {
        return c("1;32", t);
    }

    private static String rojo(String t) {
        return c("1;31", t);
    }

    private static String amarillo(String t) {
        return c("1;33", t);
    }

    private static String gris(String t) {
        return c("90", t);
    }

    private static String cian(String t) {
        return c("1;36", t);
    }

    private static String h() {
        return unicode ? "─" : "-";
    }

    private static String flecha() {
        return flecha;
    }

    private static String punto() {
        return punto;
    }

    /** Banner al iniciar el servicio. */
    public static synchronized void banner(String titulo, String... lineas) {
        String doble = (unicode ? "═" : "=").repeat(ANCHO);
        out.println();
        out.println(cian(doble));
        out.println("  " + cian(titulo));
        for (String l : lineas) {
            out.println("  " + l);
        }
        out.println(cian(doble));
    }

    /** Abre el bloque de un correo recibido. */
    public static synchronized void correo(int numero, String remitente, String asunto) {
        cerrarBloque();
        String titulo = (unicode ? "┌" : "+") + h() + " Correo recibido #" + numero + " ";
        String hora = " " + hora();
        int relleno = Math.max(3, ANCHO - titulo.length() - hora.length());
        out.println();
        out.println(cian(titulo) + gris(h().repeat(relleno)) + cian(hora));
        enBloque = true;
        campo("De", remitente);
        campo("Asunto", asunto == null || asunto.isBlank() ? gris("(vacío)") : asunto);
    }

    private static void campo(String etiqueta, String valor) {
        out.println(cian(unicode ? "│" : "|") + " " + String.format("%-10s", etiqueta) + ": " + valor);
    }

    /** Cierra el bloque abierto (si lo hay). */
    public static synchronized void cerrarBloque() {
        if (enBloque) {
            out.println(cian((unicode ? "└" : "+") + h().repeat(ANCHO - 1)));
            enBloque = false;
        }
    }

    /** Resultado de enviar la respuesta (o una notificación) por SMTP. */
    public static synchronized void envio(String tipo, String para, Throwable error) {
        String etiqueta = tipo.equals("respuesta") ? "Respuesta" : "Notific.";
        String valor;
        if (error == null) {
            valor = simulado ? verde("GUARDADA") + gris(" (simulador, no se envía) a " + para)
                    : verde("ENVIADA") + " a " + para;
        } else {
            valor = rojo("NO ENVIADA") + " " + punto() + " " + amigable(error);
        }
        if (enBloque) {
            campo(etiqueta, valor);
        } else {
            out.println(hora() + "  " + etiqueta + " a " + para + ": " + valor);
        }
    }

    /** Traduce los errores técnicos más comunes a un mensaje entendible. */
    private static String amigable(Throwable t) {
        String m = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
        if (m.contains("Relaying denied")) {
            Matcher ip = IP.matcher(m);
            return "el servidor de correo no permite enviar desde esta PC"
                    + (ip.find() ? " (IP " + ip.group(1) + ")" : "") + "." + System.lineSeparator()
                    + cian(unicode ? "│" : "|") + "             " + gris("Pida al ingeniero de Tecnoweb que autorice la IP,"
                    + " o ejecute el sistema en el servidor.");
        }
        if (m.contains("Connection refused") || m.contains("connect timed out") || m.contains("UnknownHost")) {
            return "no se pudo conectar al servidor de correo (" + m + ")";
        }
        return m.length() > 200 ? m.substring(0, 200) + "..." : m;
    }

    /** Línea informativa suelta, con hora. */
    public static synchronized void info(String mensaje) {
        cerrarBloque();
        out.println(gris(hora()) + "  " + mensaje);
    }

    /** Aviso de que el sistema quedó esperando correos nuevos. */
    public static synchronized void esperando(int segundos) {
        cerrarBloque();
        out.println();
        out.println(gris(hora() + "  Esperando correos nuevos (se revisa cada " + segundos + " s; Ctrl+C para detener)..."));
    }

    // ------------------------------------------------------------- bitácoras

    /** Una línea por comando: fecha | remitente | rol | comando | resultado | milisegundos | detalle. */
    public static synchronized void acceso(String remitente, String rol, String comando, String resultado,
                                           long ms, String detalle) {
        String linea = String.join(" | ", ahora(), limpio(remitente), limpio(rol), limpio(comando),
                limpio(resultado), ms + " ms", limpio(detalle));
        escribir("access.log", linea);

        // Consola
        if (resultado.equals("ignorado")) {
            String motivo = detalle != null && detalle.startsWith("correo ya procesado") ? "correo ya procesado antes"
                    : detalle;
            if (enBloque) {
                campo("Resultado", amarillo("IGNORADO") + " " + punto() + " " + motivo);
            } else {
                info(amarillo("IGNORADO") + " correo de " + remitente + " " + punto() + " " + motivo);
            }
            return;
        }
        if (!enBloque) {
            return;
        }
        if (rol != null && !rol.equals("-")) {
            campo("Rol", ROLES.getOrDefault(rol, rol));
        }
        String estado = switch (resultado) {
            case "exito" -> verde("ÉXITO");
            case "denegado" -> rojo("DENEGADO");
            default -> rojo("ERROR");
        };
        campo("Comando", comando + " " + flecha() + " " + estado + (ms > 0 ? gris(" (" + ms + " ms)") : "")
                + (detalle == null || detalle.isBlank() ? "" : " " + punto() + " " + limpio(detalle)));
    }

    public static synchronized void error(String contexto, Throwable t) {
        errorArchivo(contexto, t);
        String texto = rojo("ERROR") + " " + contexto + (t == null ? "" : ": " + amigable(t));
        if (enBloque) {
            campo("Problema", texto);
        } else {
            out.println(gris(hora()) + "  " + texto);
        }
    }

    public static synchronized void error(String contexto) {
        error(contexto, null);
    }

    /** Solo escribe el error (con su traza) en logs/error.log, sin mostrarlo en la consola. */
    public static synchronized void errorArchivo(String contexto, Throwable t) {
        StringWriter sw = new StringWriter();
        if (t != null) {
            t.printStackTrace(new PrintWriter(sw));
        }
        escribir("error.log", ahora() + " | " + limpio(contexto) + (t == null ? "" : System.lineSeparator() + sw));
    }

    private static String limpio(String s) {
        if (s == null) {
            return "-";
        }
        String r = s.replaceAll("[\\r\\n\\t]+", " ").strip();
        return r.length() > 300 ? r.substring(0, 300) + "..." : r;
    }

    private static void escribir(String archivo, String linea) {
        try {
            Files.createDirectories(carpeta);
            Files.writeString(carpeta.resolve(archivo), linea + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("No se pudo escribir " + archivo + ": " + e.getMessage());
        }
    }
}
