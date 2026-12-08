package app.livelight.shared;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Every REST error has the same shape: a code, and sometimes a detail. */
@RestControllerAdvice
class ApiErrors {

    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    record ApiError(RejectionCode code, String detail) {
    }

    @ExceptionHandler
    ResponseEntity<ApiError> rejected(Rejection e) {
        return respond(e.code.httpStatus, e.code, e.detail);
    }

    @ExceptionHandler
    ResponseEntity<ApiError> invalid(MethodArgumentNotValidException e) {
        var field = e.getBindingResult().getFieldError();
        return respond(400, RejectionCode.INVALID, field == null ? null : field.getField() + " " + field.getDefaultMessage());
    }

    @ExceptionHandler
    ResponseEntity<ApiError> unreadable(HttpMessageNotReadableException e) {
        return respond(400, RejectionCode.INVALID, "The request body is not valid JSON for this address");
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ApiError> database(RuntimeException e) {
        log.error("Database failure", e);
        return respond(503, RejectionCode.SERVICE_UNAVAILABLE, null);
    }

    @ExceptionHandler
    ResponseEntity<ApiError> other(Exception e) {
        // Spring's own errors (wrong method, unknown path, bad parameter) know their status.
        if (e instanceof ErrorResponse known) {
            int status = known.getStatusCode().value();
            return respond(status, status == 404 ? RejectionCode.NOT_FOUND : RejectionCode.INVALID, null);
        }
        log.error("Unexpected failure", e);
        return respond(500, RejectionCode.SERVER_ERROR, null);
    }

    private static ResponseEntity<ApiError> respond(int status, RejectionCode code, String detail) {
        var response = ResponseEntity.status(status);
        // Limits are counted by the minute.
        if (status == 429) response.header("Retry-After", "60");
        return response.body(new ApiError(code, detail));
    }
}
