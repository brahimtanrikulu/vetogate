package dev.vetogate.gateway.approval;

/** Görevler ayrılığı ihlali: isteği başlatan ajan ya da kullanıcı kendi talebini karara bağlayamaz (HTTP 403). */
public class SeparationOfDutiesException extends RuntimeException {

    public SeparationOfDutiesException(String message) {
        super(message);
    }
}
