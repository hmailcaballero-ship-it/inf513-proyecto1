package bo.uagrm.helpdesk.mail;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Cliente POP3 (RFC 1939) sobre socket, puerto 110. */
public final class Pop3Client implements Closeable {

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;

    public Pop3Client(String host, int puerto, int timeoutMs) throws IOException {
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, puerto), timeoutMs);
        socket.setSoTimeout(timeoutMs);
        in = new BufferedInputStream(socket.getInputStream());
        out = socket.getOutputStream();
        respuesta("conexión");
    }

    public void login(String usuario, String clave) throws IOException {
        comando("USER " + usuario, "USER");
        comando("PASS " + clave, "PASS (usuario o contraseña del buzón incorrectos)");
    }

    /** Números de los mensajes en el buzón. */
    public List<Integer> listar() throws IOException {
        comando("LIST", "LIST");
        List<Integer> r = new ArrayList<>();
        for (byte[] l : multilinea()) {
            String s = new String(l, StandardCharsets.US_ASCII).strip();
            if (!s.isEmpty()) {
                r.add(Integer.parseInt(s.split("\\s+")[0]));
            }
        }
        return r;
    }

    public byte[] leer(int numero) throws IOException {
        comando("RETR " + numero, "RETR");
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (byte[] l : multilinea()) {
            b.write(l);
            b.write('\r');
            b.write('\n');
        }
        return b.toByteArray();
    }

    public void borrar(int numero) throws IOException {
        comando("DELE " + numero, "DELE");
    }

    public void salir() throws IOException {
        comando("QUIT", "QUIT");
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }

    // ----------------------------------------------------------------- protocolo

    private String comando(String linea, String nombre) throws IOException {
        out.write((linea + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
        return respuesta(nombre);
    }

    private String respuesta(String nombre) throws IOException {
        byte[] l = linea();
        if (l == null) {
            throw new IOException("POP3: el servidor cerró la conexión en " + nombre);
        }
        String s = new String(l, StandardCharsets.UTF_8);
        if (!s.startsWith("+OK")) {
            throw new IOException("POP3 " + nombre + ": " + s);
        }
        return s;
    }

    /** Lee las líneas de una respuesta multilínea hasta "." y quita el relleno de puntos. */
    private List<byte[]> multilinea() throws IOException {
        List<byte[]> r = new ArrayList<>();
        while (true) {
            byte[] l = linea();
            if (l == null) {
                throw new IOException("POP3: respuesta multilínea incompleta");
            }
            if (l.length == 1 && l[0] == '.') {
                return r;
            }
            if (l.length > 1 && l[0] == '.' && l[1] == '.') {
                byte[] c = new byte[l.length - 1];
                System.arraycopy(l, 1, c, 0, c.length);
                l = c;
            }
            r.add(l);
        }
    }

    private byte[] linea() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                byte[] r = b.toByteArray();
                int n = r.length;
                if (n > 0 && r[n - 1] == '\r') {
                    byte[] s = new byte[n - 1];
                    System.arraycopy(r, 0, s, 0, n - 1);
                    return s;
                }
                return r;
            }
            b.write(c);
        }
        return b.size() == 0 ? null : b.toByteArray();
    }
}
