package bo.uagrm.helpdesk.mail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Tipos de datos de los correos que entran y salen del sistema. */
public final class Correos {

    private Correos() {
    }

    /** Archivo adjunto (de un correo recibido o para enviar). */
    public record Adjunto(String nombre, String tipo, byte[] datos) {
    }

    /** Correo leído del buzón, ya decodificado. */
    public static final class Entrante {
        public String remitente;          // dirección en minúsculas
        public String nombreRemitente;
        public String asunto = "";
        public String cuerpo = "";        // texto plano
        public String messageId;
        public String autenticacion = ""; // cabeceras Authentication-Results
        public boolean automatico;        // respuesta automática, rebote o lista de correo
        public final List<Adjunto> adjuntos = new ArrayList<>();
    }

    /** Correo que el sistema envía (respuesta o notificación). */
    public static final class Saliente {
        public final String para;
        public final String asunto;
        public final String html;
        public final List<Adjunto> adjuntos = new ArrayList<>();
        public String enRespuestaA;       // Message-ID del correo original

        public Saliente(String para, String asunto, String html) {
            this.para = para;
            this.asunto = asunto;
            this.html = html;
        }
    }

    /** Envía correos: por SMTP real o, en el simulador, a archivos. */
    public interface Enviador {
        void enviar(Saliente correo) throws IOException;
    }
}
