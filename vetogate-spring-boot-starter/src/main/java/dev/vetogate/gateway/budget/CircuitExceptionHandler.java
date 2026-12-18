package dev.vetogate.gateway.budget;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Translates circuit management API errors into {@link ProblemDetail} responses. */
@RestControllerAdvice(assignableTypes = CircuitController.class)
public class CircuitExceptionHandler {

    @ExceptionHandler(InvalidCircuitIdException.class)
    public ProblemDetail handleInvalidId(InvalidCircuitIdException e) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid circuit ID", e.getMessage());
    }

    @ExceptionHandler(CircuitNotFoundException.class)
    public ProblemDetail handleNotFound(CircuitNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "Open circuit not found", e.getMessage());
    }

    @ExceptionHandler(BudgetUnavailableException.class)
    public ProblemDetail handleUnavailable(BudgetUnavailableException e) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "Budget service unavailable",
                "Could not connect to Redis; please try again later");
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setTitle(title);
        return body;
    }
}
