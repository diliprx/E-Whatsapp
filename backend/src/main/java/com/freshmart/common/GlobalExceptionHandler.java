package com.freshmart.common;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.net.URI;

/** RFC 9457 problem responses. Never leaks stack traces, SQL, class names or entity internals. */
@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(status, detail);
        p.setType(URI.create("urn:freshmart:problem:" + code.toLowerCase()));
        p.setTitle(status.getReasonPhrase());
        p.setProperty("code", code);
        String rid = RequestIdFilter.current();
        if (rid != null) p.setProperty("requestId", rid);
        return p;
    }

    @ExceptionHandler(ApiException.class)
    ProblemDetail api(ApiException e) { return problem(e.status(), e.code(), e.getMessage()); }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalid(MethodArgumentNotValidException e) {
        // Field names only; never echo rejected values (may contain secrets).
        String fields = String.join(", ", e.getBindingResult().getFieldErrors().stream().map(f -> f.getField()).distinct().toList());
        return problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Invalid fields: " + fields);
    }

    @ExceptionHandler({ConstraintViolationException.class, HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    ProblemDetail badRequest(Exception e) { return problem(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "Malformed request"); }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ProblemDetail method(Exception e) { return problem(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "Method not allowed"); }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ProblemDetail media(Exception e) { return problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "Unsupported media type"); }

    @ExceptionHandler(NoResourceFoundException.class)
    ProblemDetail noResource(Exception e) { return problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found"); }

    /** Re-thrown on purpose: the Spring Security AccessDeniedHandler renders the 403 AND records the ACCESS_DENIED security event. */
    @ExceptionHandler(AccessDeniedException.class)
    void denied(AccessDeniedException e) { throw e; }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ProblemDetail integrity(DataIntegrityViolationException e) {
        log.warn("Data integrity violation (details withheld from client)");
        return problem(HttpStatus.CONFLICT, "CONFLICT", "The request conflicts with existing data");
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception e) {
        log.error("Unhandled exception", e);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Unexpected error");
    }
}
