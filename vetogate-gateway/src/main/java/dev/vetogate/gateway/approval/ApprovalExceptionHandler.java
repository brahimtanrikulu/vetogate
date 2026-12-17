package dev.vetogate.gateway.approval;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Translates approval API errors into {@link ProblemDetail} responses. */
@RestControllerAdvice(assignableTypes = ApprovalController.class)
public class ApprovalExceptionHandler {

    @ExceptionHandler(ApprovalNotFoundException.class)
    public ProblemDetail handleNotFound(ApprovalNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "Approval not found", e.getMessage());
    }

    @ExceptionHandler(SeparationOfDutiesException.class)
    public ProblemDetail handleSeparationOfDuties(SeparationOfDutiesException e) {
        return problem(HttpStatus.FORBIDDEN, "Separation of duties violation", e.getMessage());
    }

    @ExceptionHandler(ApprovalConflictException.class)
    public ProblemDetail handleConflict(ApprovalConflictException e) {
        return problem(HttpStatus.CONFLICT, "Approval state conflict", e.getMessage());
    }

    @ExceptionHandler(InvalidApprovalRequestException.class)
    public ProblemDetail handleBadRequest(InvalidApprovalRequestException e) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", e.getMessage());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid parameter",
                "Invalid parameter format: " + e.getName());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableBody(HttpMessageNotReadableException e) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request body",
                "Request body is not a valid JSON object");
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail detailBody = ProblemDetail.forStatusAndDetail(status, detail);
        detailBody.setTitle(title);
        return detailBody;
    }
}
