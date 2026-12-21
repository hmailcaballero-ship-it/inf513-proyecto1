package bo.uagrm.helpdesk;

import bo.uagrm.helpdesk.config.Config;
import bo.uagrm.helpdesk.db.Db;
import bo.uagrm.helpdesk.db.Sql;
import bo.uagrm.helpdesk.mail.Correos;
import bo.uagrm.helpdesk.mail.EnviadorSimulado;
import bo.uagrm.helpdesk.mail.MimeParser;
import bo.uagrm.helpdesk.mail.Pop3Client;
import bo.uagrm.helpdesk.mail.SmtpClient;
import bo.uagrm.helpdesk.util.Log;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * HelpDesk DEDTE vía correo electrónico - INF513 Proyecto 1, Grupo 10SC.
 *
 * <pre>
 * java -jar helpdesk-mail.jar escuchar          lee el buzón POP3 cada N segundos (demonio)
 * java -jar helpdesk-mail.jar una-vez           procesa el buzón una vez y termina (para cron)
 * java -jar helpdesk-mail.jar simular correo "ASUNTO" ["cuerpo"] [--adjunto archivo]...
 * java -jar helpdesk-mail.jar probar            prueba la conexión a PostgreSQL, POP3 y SMTP
 * </pre>
 */
public final class Main {

    private static final int MAX_CORREOS_POR_CICLO = 50;
    private static int recibidos = 0;

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        Config cfg = Config.cargar(Path.of(System.getProperty("helpdesk.env", ".env")));
        Log.prepararConsola(cfg.get("COLORES", "true"));
        Log.iniciar(Path.of(cfg.get("LOGS_DIR", "logs")));
        String modo = args.length == 0 ? "escuchar" : args[0].toLowerCase(Locale.ROOT);
        Db db = new Db(cfg);
        try {
            switch (modo) {
                case "escuchar" -> escuchar(cfg, db, false);
                case "una-vez" -> escuchar(cfg, db, true);
                case "simular" -> simular(cfg, db, args);
                case "probar" -> probar(cfg, db);
                case "plazos" -> Vigilante.revisarPlazos(db, cfg, new SmtpClient(cfg));
                default -> {
                    System.out.println("Modos: escuchar | una-vez | simular | probar | plazos");
                    System.exit(2);
                }
            }
        } catch (Exception e) {
            Log.error("Error fatal en modo " + modo, e);
            System.exit(1);
        }
    }

    // ----------------------------------------------------------------- demonio

    private static void escuchar(Config cfg, Db db, boolean unaVez) throws Exception {
        verificarBase(db);
        Correos.Enviador smtp = new SmtpClient(cfg);
        Procesador procesador = new Procesador(db, cfg, smtp);
        int intervalo = Math.max(3, cfg.entero("INTERVALO_SEGUNDOS", 10));
        long cadaPlazos = Math.max(1, cfg.entero("REVISAR_PLAZOS_MINUTOS", 15)) * 60_000L;
        long ultimaRevision = 0;
        Log.banner("HelpDesk DEDTE vía correo  -  " + (unaVez ? "revisión única del buzón" : "servicio iniciado"),
                "Buzón        : " + cfg.correoSistema(),
                "Base de datos: " + db.descripcion(),
                unaVez ? "Modo         : procesa los correos pendientes y termina"
                        : "Revisión     : cada " + intervalo + " s  (Ctrl+C para detener)");
        boolean avisarEspera = true;
        while (true) {
            try {
                int n = ciclo(cfg, procesador);
                if (n > 0) {
                    Log.info("Correos procesados en esta revisión: " + n);
                    avisarEspera = true;
                }
                if (avisarEspera && !unaVez) {
                    Log.esperando(intervalo);
                    avisarEspera = false;
                }
            } catch (IOException e) {
                Log.error("Buzón POP3 no disponible", e);
            } catch (SQLException e) {
                Log.error("Base de datos no disponible; los correos quedan en el buzón para el siguiente ciclo", e);
            }
            if (System.currentTimeMillis() - ultimaRevision >= cadaPlazos) {
                Vigilante.revisarPlazos(db, cfg, smtp);
                ultimaRevision = System.currentTimeMillis();
            }
            if (unaVez) {
                return;
            }
            Thread.sleep(intervalo * 1000L);
        }
    }

    /** Un ciclo: lee los correos, procesa cada uno y lo borra del buzón solo si se procesó. */
    private static int ciclo(Config cfg, Procesador procesador) throws IOException, SQLException {
        int procesados = 0;
        try (Pop3Client pop = new Pop3Client(cfg.get("POP3_HOST", "mail.tecnoweb.org.bo"),
                cfg.entero("POP3_PORT", 110), 30000)) {
            pop.login(cfg.get("POP3_USER", "grupo10sc"), cfg.get("POP3_PASSWORD", ""));
            List<Integer> mensajes = pop.listar();
            try {
                for (int numero : mensajes) {
                    if (procesados >= MAX_CORREOS_POR_CICLO) {
                        break;
                    }
                    byte[] crudo = pop.leer(numero);
                    Correos.Entrante correo;
                    try {
                        correo = MimeParser.analizar(crudo);
                    } catch (RuntimeException e) {
                        Log.error("Correo " + numero + " ilegible; se descarta", e);
                        pop.borrar(numero);
                        continue;
                    }
                    Log.correo(++recibidos, correo.remitente, correo.asunto);
                    try {
                        procesador.procesar(correo);   // si la base falla, lanza SQLException y el correo NO se borra
                    } finally {
                        Log.cerrarBloque();
                    }
                    pop.borrar(numero);
                    procesados++;
                }
            } finally {
                pop.salir();   // QUIT confirma los DELE
            }
        }
        return procesados;
    }

    private static void verificarBase(Db db) throws SQLException {
        try (Connection cn = db.abrir()) {
            long n = Sql.numero(cn, "SELECT count(*) FROM comandos");
            if (n == 0) {
                throw new SQLException("La tabla comandos está vacía: ejecute base_de_datos/helpdesk_mail.sql");
            }
        } catch (SQLException e) {
            throw new SQLException("No se pudo usar la base de datos " + db.descripcion() + ": " + e.getMessage()
                    + ". ¿Ejecutó base_de_datos/helpdesk_mail.sql?", e);
        }
    }

    // --------------------------------------------------------------- simulador

    private static void simular(Config cfg, Db db, String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("Uso: simular correo@remitente [\"ASUNTO\" [\"cuerpo\"]] [--adjunto archivo]...");
            System.out.println("Sin ASUNTO, el simulador lo pide por teclado (recomendado: cmd y PowerShell quitan las comillas).");
            System.exit(2);
        }
        verificarBase(db);
        Correos.Entrante c = new Correos.Entrante();
        c.remitente = args[1].strip().toLowerCase(Locale.ROOT);
        c.nombreRemitente = "";
        c.asunto = null;
        c.messageId = "<simulado-" + UUID.randomUUID() + "@simulador>";
        for (int i = 2; i < args.length; i++) {
            if (args[i].equals("--adjunto") && i + 1 < args.length) {
                Path p = Path.of(args[++i]);
                String tipo = Files.probeContentType(p);
                c.adjuntos.add(new Correos.Adjunto(p.getFileName().toString(),
                        tipo == null ? "application/octet-stream" : tipo, Files.readAllBytes(p)));
            } else if (c.asunto == null) {
                c.asunto = args[i];
            } else {
                c.cuerpo = args[i].replace("\\n", "\n");
            }
        }
        if (c.asunto == null) {
            // Modo interactivo: primera línea = asunto; las siguientes = cuerpo, hasta una línea con "." o el fin.
            // En una consola se usa System.console() (lee Unicode: tildes y ñ); con entrada redirigida, UTF-8.
            java.io.Console consola = System.console();
            java.io.BufferedReader in = consola != null ? null
                    : new java.io.BufferedReader(new java.io.InputStreamReader(System.in, StandardCharsets.UTF_8));
            String asunto = consola != null ? consola.readLine("Asunto: ") : in.readLine();
            c.asunto = asunto == null ? "" : asunto.replace("\uFEFF", "");
            System.out.println("Cuerpo del correo (opcional; termine con una línea que tenga solo un punto):");
            StringBuilder cuerpo = new StringBuilder();
            String linea;
            while ((linea = consola != null ? consola.readLine() : in.readLine()) != null && !linea.equals(".")) {
                cuerpo.append(linea).append('\n');
            }
            c.cuerpo = cuerpo.toString().strip();
        }
        Path salida = Path.of(cfg.get("SIMULADOR_DIR", "salida"));
        EnviadorSimulado env = new EnviadorSimulado(salida, cfg.correoSistema(), cfg.get("MAIL_FROM_NAME", "HelpDesk DEDTE"));
        Procesador procesador = new Procesador(db, cfg, env);
        Log.modoSimulado(true);
        Log.correo(1, c.remitente, c.asunto);
        Correos.Saliente r;
        try {
            r = procesador.procesar(c);
        } finally {
            Log.cerrarBloque();
        }
        if (r == null) {
            System.out.println("El correo fue ignorado (ver logs/access.log).");
            return;
        }
        Path ultima = salida.resolve("ultima_respuesta.html");
        // La respuesta al remitente es siempre el último correo generado (las notificaciones salen antes).
        Files.copy(env.generados.get(env.generados.size() - 1), ultima, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        System.out.println("Respuesta: " + r.asunto);
        System.out.println("Archivo:   " + ultima.toAbsolutePath());
        if (env.generados.size() > 1) {
            System.out.println("Además se generaron " + (env.generados.size() - 1) + " correo(s) de notificación en "
                    + salida.toAbsolutePath());
        }
    }

    // ------------------------------------------------------------------ prueba

    private static void probar(Config cfg, Db db) {
        System.out.println("== Prueba de conexiones ==");
        try (Connection cn = db.abrir()) {
            System.out.println("[OK] PostgreSQL " + db.descripcion() + " — comandos: "
                    + Sql.numero(cn, "SELECT count(*) FROM comandos") + ", usuarios: "
                    + Sql.numero(cn, "SELECT count(*) FROM usuarios"));
        } catch (SQLException e) {
            System.out.println("[ERROR] PostgreSQL: " + e.getMessage());
        }
        try (Pop3Client pop = new Pop3Client(cfg.get("POP3_HOST", "mail.tecnoweb.org.bo"), cfg.entero("POP3_PORT", 110), 15000)) {
            pop.login(cfg.get("POP3_USER", "grupo10sc"), cfg.get("POP3_PASSWORD", ""));
            System.out.println("[OK] POP3 — correos en el buzón: " + pop.listar().size());
            pop.salir();
        } catch (IOException e) {
            System.out.println("[ERROR] POP3: " + e.getMessage());
        }
        String host = cfg.get("SMTP_HOST", "mail.tecnoweb.org.bo");
        int puerto = cfg.entero("SMTP_PORT", 25);
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, puerto), 15000);
            System.out.println("[OK] SMTP " + host + ":" + puerto + " acepta conexiones (el envío real se prueba con un correo HELP).");
        } catch (IOException e) {
            System.out.println("[ERROR] SMTP " + host + ":" + puerto + ": " + e.getMessage());
        }
    }
}
