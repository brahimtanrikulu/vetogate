package dev.vetogate.gateway.approval;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Onay API'si hatalarını Türkçe açıklamalı {@link ProblemDetail} yanıtlarına çevirir. */
@RestControllerAdvice(assignableTypes = ApprovalController.class)
public class ApprovalExceptionHandler {

    @ExceptionHandler(ApprovalNotFoundException.class)
    public ProblemDetail handleNotFound(ApprovalNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "Onay kaydı bulunamadı", e.getMessage());
    }

    @ExceptionHandler(SeparationOfDutiesException.class)
    public ProblemDetail handleSeparationOfDuties(SeparationOfDutiesException e) {
        return problem(HttpStatus.FORBIDDEN, "Görevler ayrılığı ihlali", e.getMessage());
    }

    @ExceptionHandler(ApprovalConflictException.class)
    public ProblemDetail handleConflict(ApprovalConflictException e) {
        return problem(HttpStatus.CONFLICT, "Onay durumu uyuşmuyor", e.getMessage());
    }

    @ExceptionHandler(InvalidApprovalRequestException.class)
    public ProblemDetail handleBadRequest(InvalidApprovalRequestException e) {
        return problem(HttpStatus.BAD_REQUEST, "Geçersiz istek", e.getMessage());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return problem(HttpStatus.BAD_REQUEST, "Geçersiz parametre",
                "Geçersiz parametre biçimi: " + e.getName());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableBody(HttpMessageNotReadableException e) {
        return problem(HttpStatus.BAD_REQUEST, "Geçersiz istek gövdesi",
                "İstek gövdesi geçerli bir JSON nesnesi değil");
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail detailBody = ProblemDetail.forStatusAndDetail(status, detail);
        detailBody.setTitle(title);
        return detailBody;
    }
}
