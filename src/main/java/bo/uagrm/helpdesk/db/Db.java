package bo.uagrm.helpdesk.db;

import bo.uagrm.helpdesk.config.Config;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

/** Abre conexiones JDBC a PostgreSQL con el esquema helpdesk_mail como search_path. */
public final class Db {

    private final String url;
    private final Properties props = new Properties();

    public Db(Config cfg) {
        this.url = "jdbc:postgresql://" + cfg.get("DB_HOST", "mail.tecnoweb.org.bo") + ":"
                + cfg.entero("DB_PORT", 5432) + "/" + cfg.get("DB_NAME", "db_grupo10sc");
        props.setProperty("user", cfg.get("DB_USER", "grupo10sc"));
        props.setProperty("password", cfg.get("DB_PASSWORD", ""));
        props.setProperty("sslmode", cfg.get("DB_SSLMODE", "disable"));
        props.setProperty("currentSchema", cfg.get("DB_SCHEMA", "helpdesk_mail"));
        props.setProperty("ApplicationName", "helpdesk-dedte-mail");
        props.setProperty("connectTimeout", "15");
        props.setProperty("socketTimeout", "120");
    }

    public Connection abrir() throws SQLException {
        Connection cn = DriverManager.getConnection(url, props);
        try (Statement st = cn.createStatement()) {
            st.execute("SET TIME ZONE 'America/La_Paz'");
        }
        return cn;
    }

    public String descripcion() {
        return url + " (usuario " + props.getProperty("user") + ", esquema " + props.getProperty("currentSchema") + ")";
    }
}
