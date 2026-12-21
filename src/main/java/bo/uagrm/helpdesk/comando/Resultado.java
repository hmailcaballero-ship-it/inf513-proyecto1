package bo.uagrm.helpdesk.comando;

import bo.uagrm.helpdesk.mail.Correos;

import java.util.ArrayList;
import java.util.List;

/** Respuesta de un comando: "Éxito" con datos o "Error: detalle". */
public final class Resultado {

    public final boolean exito;
    public final String titulo;
    public final String html;
    public final List<Correos.Adjunto> adjuntos = new ArrayList<>();

    private Resultado(boolean exito, String titulo, String html) {
        this.exito = exito;
        this.titulo = titulo;
        this.html = html;
    }

    public static Resultado exito(String titulo, String html) {
        return new Resultado(true, titulo, html);
    }

    /** Error que NO revierte lo hecho (por ejemplo, contar un intento fallido de código). */
    public static Resultado error(String detalle) {
        return new Resultado(false, detalle, "");
    }

    /** Comando ejecutable por correo. */
    @FunctionalInterface
    public interface Accion {
        Resultado ejecutar(Contexto ctx, Params p) throws Exception;
    }
}
