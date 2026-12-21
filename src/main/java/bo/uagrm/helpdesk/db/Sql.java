package bo.uagrm.helpdesk.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ayudante de consultas. TODAS las consultas del sistema pasan por aquí y usan
 * sentencias preparadas: los datos del correo nunca se concatenan al SQL.
 */
public final class Sql {

    private Sql() {
    }

    private static PreparedStatement preparar(Connection cn, String sql, Object[] p) throws SQLException {
        PreparedStatement ps = cn.prepareStatement(sql);
        for (int i = 0; i < p.length; i++) {
            if (p[i] == null) {
                ps.setNull(i + 1, Types.NULL);
            } else {
                ps.setObject(i + 1, p[i]);
            }
        }
        return ps;
    }

    public static List<Map<String, Object>> lista(Connection cn, String sql, Object... p) throws SQLException {
        try (PreparedStatement ps = preparar(cn, sql, p); ResultSet rs = ps.executeQuery()) {
            List<Map<String, Object>> filas = new ArrayList<>();
            ResultSetMetaData md = rs.getMetaData();
            while (rs.next()) {
                Map<String, Object> fila = new LinkedHashMap<>();
                for (int i = 1; i <= md.getColumnCount(); i++) {
                    fila.put(md.getColumnLabel(i), rs.getObject(i));
                }
                filas.add(fila);
            }
            return filas;
        }
    }

    /** Primera fila o null. */
    public static Map<String, Object> fila(Connection cn, String sql, Object... p) throws SQLException {
        List<Map<String, Object>> l = lista(cn, sql, p);
        return l.isEmpty() ? null : l.get(0);
    }

    /** Primera columna de la primera fila o null. */
    public static Object valor(Connection cn, String sql, Object... p) throws SQLException {
        try (PreparedStatement ps = preparar(cn, sql, p); ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getObject(1) : null;
        }
    }

    public static long numero(Connection cn, String sql, Object... p) throws SQLException {
        Object v = valor(cn, sql, p);
        return v == null ? 0 : ((Number) v).longValue();
    }

    public static int ejecutar(Connection cn, String sql, Object... p) throws SQLException {
        try (PreparedStatement ps = preparar(cn, sql, p)) {
            return ps.executeUpdate();
        }
    }

    /** INSERT ... RETURNING id. */
    public static long insertar(Connection cn, String sql, Object... p) throws SQLException {
        return numero(cn, sql, p);
    }

    public static String texto(Map<String, Object> fila, String col) {
        Object v = fila.get(col);
        return v == null ? null : v.toString();
    }

    public static long largo(Map<String, Object> fila, String col) {
        Object v = fila.get(col);
        return v == null ? 0 : ((Number) v).longValue();
    }

    public static Long largoONulo(Map<String, Object> fila, String col) {
        Object v = fila.get(col);
        return v == null ? null : ((Number) v).longValue();
    }

    public static boolean bool(Map<String, Object> fila, String col) {
        Object v = fila.get(col);
        return v != null && (Boolean) v;
    }
}
