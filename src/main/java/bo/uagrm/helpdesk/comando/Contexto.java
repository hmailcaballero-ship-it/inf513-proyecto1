package bo.uagrm.helpdesk.comando;

import bo.uagrm.helpdesk.config.Config;
import bo.uagrm.helpdesk.db.Sql;
import bo.uagrm.helpdesk.mail.Correos;
import bo.uagrm.helpdesk.util.Html;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Todo lo que un comando necesita: la conexión (dentro de la transacción), el
 * correo recibido, quién lo envía y su rol. Los correos que el comando quiera
 * enviar se encolan y se envían solo si la transacción se confirma.
 */
public final class Contexto {

    /** Datos de la cuenta del remitente. */
    public record Usuario(long id, String nombre, String correo, String rol, Integer perfilId, String perfil,
                          String perfilNombre, String identificador, boolean activo, boolean verificado) {
    }

    public final Connection cn;
    public final Config cfg;
    public final Correos.Entrante correo;
    public final Usuario yo;          // null si el remitente no tiene cuenta
    public final String rol;          // publico, usuario, soporte_n1, soporte_n2, director
    public final String cuerpo;       // texto del correo (sin la línea del comando, si vino en el cuerpo)
    private final AtomicBoolean adjuntosUsados;
    public final List<Correos.Saliente> pendientes = new ArrayList<>();
    public final List<Path> archivosCreados = new ArrayList<>();

    public Contexto(Connection cn, Config cfg, Correos.Entrante correo, Usuario yo, String rol, String cuerpo,
                    AtomicBoolean adjuntosUsados) {
        this.cn = cn;
        this.cfg = cfg;
        this.correo = correo;
        this.yo = yo;
        this.rol = rol;
        this.cuerpo = cuerpo == null ? "" : cuerpo;
        this.adjuntosUsados = adjuntosUsados;
    }

    public long yoId() {
        if (yo == null) {
            throw new ErrorNegocio("Este comando requiere una cuenta verificada.");
        }
        return yo.id();
    }

    public boolean es(String r) {
        return rol.equals(r);
    }

    public boolean esSoporte() {
        return rol.equals("soporte_n1") || rol.equals("soporte_n2");
    }

    public boolean esPersonal() {
        return esSoporte() || rol.equals("director");
    }

    public Path dirAdjuntos() {
        return Path.of(cfg.get("ADJUNTOS_DIR", "adjuntos")).toAbsolutePath().normalize();
    }

    /** Toma los adjuntos del correo una sola vez (para el primer comando que los use). */
    public List<Correos.Adjunto> tomarAdjuntos() {
        if (correo.adjuntos.isEmpty() || adjuntosUsados.getAndSet(true)) {
            return List.of();
        }
        return correo.adjuntos;
    }

    /** Devuelve el parámetro o, si vino vacío, el texto del correo. */
    public String textoOCuerpo(Params p, int i, String nombre, int min, int max) {
        String v = p.opcional(i);
        if (v == null) {
            v = cuerpo.strip();
            if (v.isEmpty()) {
                throw new ErrorNegocio("Falta " + nombre + ": escríbalo como parámetro " + (i + 1)
                        + " o en el texto del correo.");
            }
            if (v.length() > max) {
                v = v.substring(0, max);
            }
        }
        int n = v.codePointCount(0, v.length());
        if (n < min) {
            throw new ErrorNegocio("El dato " + nombre + " debe tener al menos " + min + " caracteres.");
        }
        if (n > max) {
            throw new ErrorNegocio("El dato " + nombre + " no puede superar los " + max + " caracteres.");
        }
        return v;
    }

    /** Encola un correo (se envía después del COMMIT). */
    public void enviarCorreo(String para, String asunto, String contenidoHtml) {
        pendientes.add(new Correos.Saliente(para, asunto, Html.documento(asunto, contenidoHtml)));
    }

    /**
     * Registra una notificación para el usuario y le envía un correo. No notifica
     * a quien ejecuta el comando (él ya recibe la respuesta).
     */
    public void notificar(long usuarioId, Long ticketId, String tipo, String texto) throws SQLException {
        if (yo != null && yo.id() == usuarioId) {
            return;
        }
        Sql.ejecutar(cn, "INSERT INTO notificaciones (usuario_id, ticket_id, tipo, contenido) VALUES (?, ?, ?, ?)",
                usuarioId, ticketId, tipo, texto);
        Map<String, Object> u = Sql.fila(cn, "SELECT correo, nombre, activo FROM usuarios WHERE id = ?", usuarioId);
        if (u == null || !Sql.bool(u, "activo")) {
            return;
        }
        String codigo = ticketId == null ? null
                : (String) Sql.valor(cn, "SELECT codigo FROM tickets WHERE id = ?", ticketId);
        String asunto = "HelpDesk DEDTE - " + (codigo == null ? "Notificación" : codigo + ": notificación");
        String html = Html.p("Hola " + u.get("nombre") + ",") + Html.p(texto)
                + (codigo == null ? "" : Html.pHtml("Para ver el detalle envíe un correo con el asunto "
                + Html.codigo("VERTIC[\"" + codigo + "\"]") + "."));
        enviarCorreo((String) u.get("correo"), asunto, html);
    }
}
