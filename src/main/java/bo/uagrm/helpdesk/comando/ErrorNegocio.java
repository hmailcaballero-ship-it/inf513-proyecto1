package bo.uagrm.helpdesk.comando;

/** Error de validación o de regla de negocio: se responde "Error: detalle" y se revierte la transacción. */
public class ErrorNegocio extends RuntimeException {

    public ErrorNegocio(String mensaje) {
        super(mensaje);
    }
}
