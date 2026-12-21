package bo.uagrm.helpdesk.comando;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Validación estricta de tipos de los parámetros de un comando (lado servidor). */
public final class Params {

    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("uuuu-MM-dd")
            .withResolverStyle(ResolverStyle.STRICT);
    public static final String PATRON_CORREO = "^[a-z0-9._%+'-]+@[a-z0-9-]+(\\.[a-z0-9-]+)*\\.[a-z]{2,}$";

    private final String comando;
    private final List<String> p;

    public Params(String comando, List<String> parametros) {
        this.comando = comando;
        this.p = parametros;
    }

    public int cantidad() {
        return p.size();
    }

    /** Valor recortado, o null si no se envió o está vacío. */
    public String opcional(int i) {
        if (i >= p.size()) {
            return null;
        }
        String v = p.get(i).strip();
        return v.isEmpty() ? null : v;
    }

    private ErrorNegocio error(int i, String nombre, String detalle) {
        return new ErrorNegocio("Parámetro " + (i + 1) + " (" + nombre + ") de " + comando + ": " + detalle);
    }

    public String texto(int i, String nombre, int min, int max) {
        String v = opcional(i);
        if (v == null) {
            throw error(i, nombre, "es obligatorio.");
        }
        return largo(i, nombre, v, min, max);
    }

    public String textoOpcional(int i, String nombre, int min, int max) {
        String v = opcional(i);
        return v == null ? null : largo(i, nombre, v, min, max);
    }

    private String largo(int i, String nombre, String v, int min, int max) {
        int n = v.codePointCount(0, v.length());
        if (n < min) {
            throw error(i, nombre, "debe tener al menos " + min + " caracteres.");
        }
        if (n > max) {
            throw error(i, nombre, "no puede superar los " + max + " caracteres.");
        }
        return v;
    }

    public long entero(int i, String nombre, long min, long max) {
        String v = opcional(i);
        if (v == null) {
            throw error(i, nombre, "es obligatorio.");
        }
        if (!v.matches("\\d{1,12}")) {
            throw error(i, nombre, "debe ser un número entero positivo (se recibió «" + v + "»).");
        }
        long n = Long.parseLong(v);
        if (n < min || n > max) {
            throw error(i, nombre, "debe estar entre " + min + " y " + max + ".");
        }
        return n;
    }

    public LocalDate fecha(int i, String nombre) {
        String v = opcional(i);
        if (v == null) {
            return null;
        }
        try {
            return LocalDate.parse(v, FECHA);
        } catch (DateTimeParseException e) {
            throw error(i, nombre, "debe ser una fecha válida con formato AAAA-MM-DD (se recibió «" + v + "»).");
        }
    }

    public String correo(int i, String nombre) {
        String v = opcional(i);
        if (v == null) {
            throw error(i, nombre, "es obligatorio.");
        }
        v = v.toLowerCase(Locale.ROOT);
        if (v.length() > 254 || !v.matches(PATRON_CORREO)) {
            throw error(i, nombre, "no es un correo electrónico válido («" + v + "»).");
        }
        return v;
    }

    /** Una de las opciones permitidas (sin distinguir mayúsculas). Null si es opcional y vino vacío. */
    public String opcion(int i, String nombre, boolean obligatorio, String... permitidas) {
        String v = opcional(i);
        if (v == null) {
            if (obligatorio) {
                throw error(i, nombre, "es obligatorio. Valores permitidos: " + String.join(", ", permitidas) + ".");
            }
            return null;
        }
        String l = v.toLowerCase(Locale.ROOT);
        for (String op : permitidas) {
            if (op.equalsIgnoreCase(l)) {
                return op;
            }
        }
        throw error(i, nombre, "valor no permitido «" + v + "». Use: " + String.join(", ", Arrays.asList(permitidas)) + ".");
    }

    /** si/no → Boolean; vacío → null. */
    public Boolean siNo(int i, String nombre) {
        String v = opcion(i, nombre, false, "si", "no", "sí");
        return v == null ? null : !v.equals("no");
    }

    /** Código de ticket: acepta DEDTE-000001, dedte-1 o solo el número. */
    public String codigoTicket(int i) {
        String v = opcional(i);
        if (v == null) {
            throw error(i, "código del ticket", "es obligatorio. Ejemplo: DEDTE-000001");
        }
        String u = v.toUpperCase(Locale.ROOT).replace(" ", "");
        String numero;
        if (u.matches("DEDTE-?\\d{1,9}")) {
            numero = u.replaceAll("\\D", "");
        } else if (u.matches("\\d{1,9}")) {
            numero = u;
        } else {
            throw error(i, "código del ticket", "formato inválido «" + v + "». Ejemplo: DEDTE-000001");
        }
        long n = Long.parseLong(numero);
        return "DEDTE-" + (n < 1000000 ? String.format("%06d", n) : String.valueOf(n));
    }
}
