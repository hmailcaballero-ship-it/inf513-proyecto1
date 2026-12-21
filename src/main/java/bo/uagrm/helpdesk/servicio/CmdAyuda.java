package bo.uagrm.helpdesk.servicio;

import bo.uagrm.helpdesk.comando.Contexto;
import bo.uagrm.helpdesk.comando.ErrorNegocio;
import bo.uagrm.helpdesk.comando.Params;
import bo.uagrm.helpdesk.comando.Resultado;
import bo.uagrm.helpdesk.db.Sql;
import bo.uagrm.helpdesk.util.Html;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** HELP: lista los comandos que el remitente puede usar según su rol (tomados de la base de datos). */
public final class CmdAyuda {

    static final Map<String, String> CASOS = new LinkedHashMap<>();

    static {
        CASOS.put("GEN", "General");
        CASOS.put("CU1", "CU1 - Gestión de Usuarios");
        CASOS.put("CU2", "CU2 - Gestión de Dashboards por Perfil");
        CASOS.put("CU3", "CU3 - Gestión de Ticket de Soporte, Categorizar con Adjuntos y Generar Código Único");
        CASOS.put("CU4", "CU4 - Clasificar, Enrutar, Asignar y Establecer Prioridad de Tickets");
        CASOS.put("CU5", "CU5 - Intercambiar Mensajes, Administrar Estados y Notificar Cambios de Ticket");
        CASOS.put("CU6", "CU6 - Consultar, Filtrar y Explorar Histórico de Tickets");
        CASOS.put("CU7", "CU7 - Consultar Base de Conocimiento (FAQ) para Auto-resolución");
        CASOS.put("CU8", "CU8 - Reportes y Estadísticas");
    }

    private CmdAyuda() {
    }

    public static void registrar(Map<String, Resultado.Accion> m) {
        m.put("HELP", CmdAyuda::ayuda);
    }

    private static Resultado ayuda(Contexto ctx, Params p) throws Exception {
        String rolNombre = (String) Sql.valor(ctx.cn, "SELECT nombre FROM roles WHERE codigo = ?", ctx.rol);
        String uno = p.opcional(0);
        if (uno != null) {
            Map<String, Object> c = Sql.fila(ctx.cn, """
                    SELECT c.*, string_agg(r.nombre, ', ' ORDER BY r.nombre) AS roles
                      FROM comandos c LEFT JOIN rol_comando rc ON rc.comando = c.codigo LEFT JOIN roles r ON r.codigo = rc.rol
                     WHERE c.codigo = upper(?) GROUP BY c.codigo""", uno.strip());
            if (c == null) {
                throw new ErrorNegocio("No existe el comando «" + uno + "». Envíe HELP para ver la lista.");
            }
            return Resultado.exito("Ayuda de " + c.get("codigo"), Html.ficha("Comando", c.get("codigo"),
                    "Caso de uso", CASOS.get((String) c.get("caso_uso")), "Sintaxis", c.get("sintaxis"),
                    "Descripción", c.get("descripcion"), "Ejemplo (asunto del correo)", c.get("ejemplo"),
                    "Parámetros", c.get("min_params").equals(c.get("max_params")) ? c.get("min_params")
                            : "de " + c.get("min_params") + " a " + c.get("max_params"),
                    "Roles que pueden usarlo", c.get("roles")));
        }

        List<Map<String, Object>> comandos = Sql.lista(ctx.cn, """
                SELECT c.codigo, c.caso_uso, c.sintaxis, c.descripcion, c.ejemplo FROM comandos c
                  JOIN rol_comando rc ON rc.comando = c.codigo WHERE rc.rol = ? ORDER BY c.orden""", ctx.rol);
        StringBuilder sb = new StringBuilder();
        if (ctx.es("publico")) {
            sb.append(Html.p("Bienvenido(a) al HelpDesk del DEDTE por correo electrónico. Para solicitar soporte"
                    + " primero cree su cuenta con REGISTRAR; recibirá un código de 6 dígitos para verificarla."));
            if (ctx.yo != null && !ctx.yo.activo()) {
                sb.append(Html.p("Su cuenta está desactivada. Comuníquese con el Director del DEDTE."));
            } else if (ctx.yo != null && !ctx.yo.verificado()) {
                sb.append(Html.p("Ya inició su registro: envíe VERIFICAR[\"codigo\"] o REENVIAR."));
            }
        } else {
            sb.append(Html.p("Hola " + ctx.yo.nombre() + ". Su rol es " + rolNombre + "."));
        }
        sb.append(Html.pHtml("<b>Formato:</b> escriba el comando en el <b>asunto</b> del correo. Los parámetros van entre "
                + "corchetes, cada uno entre comillas dobles y separados por comas: "
                + Html.codigo("COMANDO[\"valor1\",\"valor2\"]") + ". Para usar comillas dentro de un valor escriba "
                + Html.codigo("\\\"") + ". Puede enviar hasta 5 comandos separados por punto y coma ;. "
                + "Los textos largos (descripción, mensaje) pueden ir en el cuerpo del correo dejando el parámetro vacío \"\"."));

        Map<String, List<Object[]>> grupos = new LinkedHashMap<>();
        for (Map<String, Object> c : comandos) {
            grupos.computeIfAbsent((String) c.get("caso_uso"), k -> new ArrayList<>())
                    .add(new Object[]{c.get("sintaxis"), c.get("descripcion"), c.get("ejemplo")});
        }
        for (Map.Entry<String, String> caso : CASOS.entrySet()) {
            List<Object[]> filas = grupos.get(caso.getKey());
            if (filas != null) {
                sb.append(Html.h(caso.getValue())).append(Html.tablaValores(
                        new String[]{"Sintaxis", "Descripción", "Ejemplo"}, filas));
            }
        }
        sb.append(Html.nota("Detalle de un comando: HELP[\"COMANDO\"]."));
        return Resultado.exito(comandos.size() + " comandos disponibles para " + rolNombre, sb.toString());
    }
}
