package dev.vetogate.gateway.budget;

/** İstenen devre kimliği açık devreler arasında bulunamadığında fırlatılır (404). */
public class CircuitNotFoundException extends RuntimeException {

    public CircuitNotFoundException(String id) {
        super("Açık devre bulunamadı: " + id);
    }
}
