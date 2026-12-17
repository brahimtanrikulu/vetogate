package dev.vetogate.gateway.budget;

/** Geçersiz biçimli devre kimliği verildiğinde fırlatılır (400). */
public class InvalidCircuitIdException extends RuntimeException {

    public InvalidCircuitIdException(String message) {
        super(message);
    }
}
