package bo.uagrm.helpdesk.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Configuración leída del archivo .env (clave=valor). Una variable de entorno
 * del sistema con el mismo nombre tiene prioridad sobre el archivo.
 */
public final class Config {

    private final Map<String, String> valores = new HashMap<>();

    private Config() {
    }

    public static Config cargar(Path archivo) throws IOException {
        Config c = new Config();
        if (Files.exists(archivo)) {
            List<String> lineas = Files.readAllLines(archivo, StandardCharsets.UTF_8);
            for (String linea : lineas) {
                String l = linea.strip();
                if (l.startsWith("\uFEFF")) {
                    l = l.substring(1);
                }
                if (l.isEmpty() || l.startsWith("#")) {
                    continue;
                }
                int igual = l.indexOf('=');
                if (igual <= 0) {
                    continue;
                }
                String clave = l.substring(0, igual).strip();
                String valor = l.substring(igual + 1).strip();
                if (valor.length() >= 2 && (valor.startsWith("\"") && valor.endsWith("\"")
                        || valor.startsWith("'") && valor.endsWith("'"))) {
                    valor = valor.substring(1, valor.length() - 1);
                }
                c.valores.put(clave, valor);
            }
        }
        return c;
    }

    public String get(String clave, String porDefecto) {
        String env = System.getenv(clave);
        if (env != null && !env.isBlank()) {
            return env.strip();
        }
        String v = valores.get(clave);
        return v == null || v.isBlank() ? porDefecto : v;
    }

    public String requerido(String clave) {
        String v = get(clave, null);
        if (v == null) {
            throw new IllegalStateException("Falta la variable " + clave + " en el archivo .env");
        }
        return v;
    }

    public int entero(String clave, int porDefecto) {
        String v = get(clave, null);
        if (v == null) {
            return porDefecto;
        }
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            throw new IllegalStateException("La variable " + clave + " debe ser un número entero: " + v);
        }
    }

    public boolean bool(String clave, boolean porDefecto) {
        String v = get(clave, null);
        if (v == null) {
            return porDefecto;
        }
        return v.equalsIgnoreCase("true") || v.equals("1") || v.equalsIgnoreCase("si");
    }

    /** Correo del propio sistema (remitente de las respuestas). */
    public String correoSistema() {
        return get("MAIL_FROM", "grupo10sc@tecnoweb.org.bo").toLowerCase();
    }
}
