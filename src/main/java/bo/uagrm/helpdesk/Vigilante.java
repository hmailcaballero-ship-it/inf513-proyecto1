package bo.uagrm.helpdesk;

import bo.uagrm.helpdesk.comando.Contexto;
import bo.uagrm.helpdesk.config.Config;
import bo.uagrm.helpdesk.db.Db;
import bo.uagrm.helpdesk.db.Sql;
import bo.uagrm.helpdesk.mail.Correos;
import bo.uagrm.helpdesk.util.Log;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tarea periódica: avisa por correo al técnico responsable y al Director
 * cuando un ticket supera el plazo técnico de su nivel (24 h N1 / 48 h N2,
 * sin contar las pausas). Avisa una sola vez por ticket y nivel.
 */
public final class Vigilante {

    private Vigilante() {
    }

    public static int revisarPlazos(Db db, Config cfg, Correos.Enviador enviador) {
        int avisos = 0;
        try (Connection cn = db.abrir()) {
            List<Map<String, Object>> vencidos = Sql.lista(cn, """
                    SELECT v.id, v.codigo, v.horas_consumidas, v.horas_limite, t.responsable_id, t.nivel_actual, t.asunto
                      FROM v_tickets_plazo v JOIN tickets t ON t.id = v.id
                     WHERE v.vencido AND NOT v.pausado
                       AND NOT EXISTS (SELECT 1 FROM notificaciones n
                                        WHERE n.ticket_id = v.id AND n.tipo = 'plazo_vencido_n' || coalesce(t.nivel_actual, 1))""");
            for (Map<String, Object> t : vencidos) {
                cn.setAutoCommit(false);
                Correos.Entrante sistema = new Correos.Entrante();
                sistema.remitente = cfg.correoSistema();
                Contexto ctx = new Contexto(cn, cfg, sistema, null, "director", "", new AtomicBoolean(true));
                try {
                    String tipo = "plazo_vencido_n" + (t.get("nivel_actual") == null ? 1 : t.get("nivel_actual"));
                    String texto = "El ticket " + t.get("codigo") + " («" + t.get("asunto") + "») superó el plazo técnico: "
                            + t.get("horas_consumidas") + " h de " + t.get("horas_limite") + " h.";
                    if (t.get("responsable_id") != null) {
                        ctx.notificar(Sql.largo(t, "responsable_id"),Sql.largo(t, "id"), tipo, texto);
                    }
                    for (Map<String, Object> d : Sql.lista(cn,
                            "SELECT id FROM usuarios WHERE rol = 'director' AND activo AND verificado_en IS NOT NULL")) {
                        ctx.notificar(Sql.largo(d, "id"), Sql.largo(t, "id"), tipo, texto);
                    }
                    cn.commit();
                    for (Correos.Saliente s : ctx.pendientes) {
                        try {
                            enviador.enviar(s);
                        } catch (IOException e) {
                            Log.error("No se pudo enviar el aviso de plazo a " + s.para, e);
                        }
                    }
                    avisos++;
                } catch (SQLException e) {
                    cn.rollback();
                    Log.error("Aviso de plazo del ticket " + t.get("codigo"), e);
                } finally {
                    cn.setAutoCommit(true);
                }
            }
        } catch (SQLException e) {
            Log.error("Revisión de plazos", e);
        }
        if (avisos > 0) {
            Log.info("Avisos de plazo vencido enviados: " + avisos);
        }
        return avisos;
    }
}
