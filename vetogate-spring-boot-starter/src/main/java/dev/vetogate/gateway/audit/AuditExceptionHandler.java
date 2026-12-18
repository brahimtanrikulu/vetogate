package dev.vetogate.gateway.audit;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Translates audit REST API exceptions into English RFC 7807 {@link ProblemDetail} responses. */
@RestControllerAdvice(assignableTypes = AuditController.class)
public class AuditExceptionHandler {

    @ExceptionHandler(InvalidAuditQueryException.class)
    public ProblemDetail handleInvalidQuery(InvalidAuditQueryException e) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid audit query parameter", e.getMessage());
    }

    @ExceptionHandler(AuditEmptyChainException.class)
    public ProblemDetail handleEmptyChain(AuditEmptyChainException e) {
        return problem(HttpStatus.NOT_FOUND, "Audit chain is empty", e.getMessage());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid parameter",
                "Invalid format for parameter: " + e.getName());
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setTitle(title);
        return body;
    }
}
