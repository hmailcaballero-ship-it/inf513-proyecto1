package bo.uagrm.helpdesk.comando;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Analizador léxico y sintáctico del asunto del correo.
 *
 * <pre>
 * asunto     := invocacion ( ';' invocacion )*
 * invocacion := NOMBRE ( '[' ( parametro ( ',' parametro )* )? ']' )?
 * NOMBRE     := letra+                        (se convierte a mayúsculas)
 * parametro  := '"' ( caracter | '\"' | '\\' | '\n' )* '"'
 * </pre>
 *
 * Tolera espacios en cualquier posición, comillas tipográficas (“ ”) de
 * celulares, espacios no separables, UTF-8 y los prefijos Re:/Fwd:/RV:.
 */
public final class ParserComandos {

    public static final int MAX_COMANDOS = 5;
    public static final int MAX_PARAMETRO = 5000;

    public record Invocacion(String nombre, List<String> parametros, String texto) {
    }

    public static final class ErrorSintaxis extends Exception {
        public ErrorSintaxis(String mensaje) {
            super(mensaje);
        }
    }

    private final String s;
    private int i;

    private ParserComandos(String s) {
        this.s = s;
    }

    /** Quita prefijos de respuesta/reenvío y normaliza comillas y espacios. */
    public static String normalizar(String asunto) {
        if (asunto == null) {
            return "";
        }
        String t = asunto.replace('\u00A0', ' ').replace('\u2007', ' ').replace('\u202F', ' ')
                .replace('\u201C', '"').replace('\u201D', '"').replace('\u201E', '"').replace('\u00AB', '"')
                .replace('\u00BB', '"').replace('\u2033', '"').replace('\uFF02', '"')
                .replace('\uFF3B', '[').replace('\uFF3D', ']').replace('\uFF0C', ',').replace('\uFF1B', ';')
                .replaceAll("[\\r\\n\\t]+", " ").strip();
        String anterior;
        do {
            anterior = t;
            t = t.replaceFirst("(?i)^(re|rv|fw|fwd|reenviar|respuesta|aw|tr)\\s*:\\s*", "").strip();
        } while (!t.equals(anterior));
        // Asunto escrito entre comillas por completo: "HELP" → HELP
        if (t.length() > 2 && t.startsWith("\"") && t.endsWith("\"") && t.matches("\"[A-Za-z]+\"")) {
            t = t.substring(1, t.length() - 1);
        }
        return t;
    }

    /** ¿Parece un comando? (empieza con un nombre seguido de [ ; o fin). */
    public static boolean pareceComando(String asuntoNormalizado) {
        return asuntoNormalizado.matches("(?s)[A-Za-z]{2,20}\\s*(\\[.*|;.*)?");
    }

    public static List<Invocacion> analizar(String asunto) throws ErrorSintaxis {
        String texto = normalizar(asunto);
        if (texto.isEmpty()) {
            throw new ErrorSintaxis("El asunto está vacío. Escriba un comando en el asunto, por ejemplo: HELP");
        }
        return new ParserComandos(texto).invocaciones();
    }

    private List<Invocacion> invocaciones() throws ErrorSintaxis {
        List<Invocacion> r = new ArrayList<>();
        while (true) {
            espacios();
            if (fin()) {
                if (r.isEmpty()) {
                    throw new ErrorSintaxis("No se encontró ningún comando en el asunto.");
                }
                break;
            }
            int inicio = i;
            String nombre = nombre();
            List<String> params = new ArrayList<>();
            espacios();
            if (!fin() && actual() == '[') {
                i++;
                params = parametros(nombre);
            } else if (!fin() && (actual() == '(' || actual() == '{')) {
                throw new ErrorSintaxis("Los parámetros de " + nombre + " van entre corchetes [ ], no entre "
                        + actual() + ". Ejemplo: " + nombre + "[\"valor\"]");
            }
            r.add(new Invocacion(nombre, params, s.substring(inicio, i).strip()));
            if (r.size() > MAX_COMANDOS) {
                throw new ErrorSintaxis("Se permiten como máximo " + MAX_COMANDOS + " comandos por correo.");
            }
            espacios();
            if (fin()) {
                break;
            }
            if (actual() == ';') {
                i++;
                continue;
            }
            throw new ErrorSintaxis("Texto inesperado «" + resto() + "» después de " + nombre
                    + " (posición " + (i + 1) + "). Para enviar varios comandos sepárelos con punto y coma ;");
        }
        return r;
    }

    private String nombre() throws ErrorSintaxis {
        int inicio = i;
        while (!fin() && (Character.isLetter(actual()) && actual() < 128 || actual() == '_')) {
            i++;
        }
        if (i == inicio) {
            throw new ErrorSintaxis("Se esperaba el nombre de un comando en la posición " + (i + 1)
                    + " y se encontró «" + resto() + "». Envíe HELP para ver los comandos.");
        }
        return s.substring(inicio, i).toUpperCase(Locale.ROOT);
    }

    private List<String> parametros(String nombre) throws ErrorSintaxis {
        List<String> r = new ArrayList<>();
        espacios();
        if (!fin() && actual() == ']') {
            i++;
            return r;
        }
        while (true) {
            espacios();
            if (fin()) {
                throw new ErrorSintaxis("Falta cerrar el corchete ] de " + nombre + ".");
            }
            if (actual() != '"') {
                throw new ErrorSintaxis("Cada parámetro de " + nombre + " va entre comillas dobles (posición "
                        + (i + 1) + ", se encontró «" + resto() + "»). Ejemplo: " + nombre + "[\"valor1\",\"valor2\"]");
            }
            r.add(cadena(nombre, r.size() + 1));
            espacios();
            if (fin()) {
                throw new ErrorSintaxis("Falta cerrar el corchete ] de " + nombre + ".");
            }
            char c = actual();
            i++;
            if (c == ']') {
                return r;
            }
            if (c != ',') {
                throw new ErrorSintaxis("Después del parámetro " + r.size() + " de " + nombre
                        + " se esperaba una coma o ] y se encontró «" + c + "» (posición " + i + ").");
            }
        }
    }

    private String cadena(String nombre, int numero) throws ErrorSintaxis {
        i++; // comilla de apertura
        StringBuilder sb = new StringBuilder();
        while (true) {
            if (fin()) {
                throw new ErrorSintaxis("Falta cerrar las comillas del parámetro " + numero + " de " + nombre + ".");
            }
            char c = actual();
            i++;
            if (c == '"') {
                break;
            }
            if (c == '\\' && !fin()) {
                char e = actual();
                if (e == '"' || e == '\\') {
                    sb.append(e);
                    i++;
                    continue;
                }
                if (e == 'n') {
                    sb.append('\n');
                    i++;
                    continue;
                }
            }
            sb.append(c);
            if (sb.length() > MAX_PARAMETRO) {
                throw new ErrorSintaxis("El parámetro " + numero + " de " + nombre + " supera los "
                        + MAX_PARAMETRO + " caracteres.");
            }
        }
        return sb.toString();
    }

    private void espacios() {
        while (!fin() && Character.isWhitespace(actual())) {
            i++;
        }
    }

    private boolean fin() {
        return i >= s.length();
    }

    private char actual() {
        return s.charAt(i);
    }

    private String resto() {
        String r = s.substring(i);
        return r.length() > 25 ? r.substring(0, 25) + "…" : r;
    }
}
