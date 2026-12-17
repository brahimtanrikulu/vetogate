package dev.vetogate.gateway.budget;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Devre yönetim API'si hatalarını Türkçe açıklamalı {@link ProblemDetail} yanıtlarına çevirir. */
@RestControllerAdvice(assignableTypes = CircuitController.class)
public class CircuitExceptionHandler {

    @ExceptionHandler(InvalidCircuitIdException.class)
    public ProblemDetail handleInvalidId(InvalidCircuitIdException e) {
        return problem(HttpStatus.BAD_REQUEST, "Geçersiz devre kimliği", e.getMessage());
    }

    @ExceptionHandler(CircuitNotFoundException.class)
    public ProblemDetail handleNotFound(CircuitNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "Açık devre bulunamadı", e.getMessage());
    }

    @ExceptionHandler(BudgetUnavailableException.class)
    public ProblemDetail handleUnavailable(BudgetUnavailableException e) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "Bütçe servisi kullanılamıyor",
                "Redis bağlantısı kurulamadı; lütfen daha sonra tekrar deneyin");
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setTitle(title);
        return body;
    }
}
