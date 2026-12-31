package dev.fridman.siteaccess.web.error;

import dev.fridman.siteaccess.domain.BusinessRuleException;
import dev.fridman.siteaccess.domain.ConflictException;
import dev.fridman.siteaccess.domain.NotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail validation(MethodArgumentNotValidException exception, HttpServletRequest request) {
        ProblemDetail problem = ApiErrors.of(
                HttpStatus.BAD_REQUEST, "Validation failed", "Request validation failed", request.getRequestURI());
        List<Map<String, String>> fields = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> Map.of(
                        "field", error.getField(),
                        "message", error.getDefaultMessage() == null ? "invalid" : error.getDefaultMessage()))
                .toList();
        problem.setProperty("fieldErrors", fields);
        return problem;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail unreadable(HttpMessageNotReadableException exception, HttpServletRequest request) {
        return ApiErrors.of(
                HttpStatus.BAD_REQUEST,
                "Malformed request",
                "Request body is not valid JSON or contains an unknown value",
                request.getRequestURI());
    }

    @ExceptionHandler(BusinessRuleException.class)
    ProblemDetail business(BusinessRuleException exception, HttpServletRequest request) {
        ProblemDetail problem = ApiErrors.of(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "Business rule violation",
                exception.getMessage(),
                request.getRequestURI());
        problem.setProperty("blockers", exception.getBlockers().stream()
                .map(violation -> Map.of("code", violation.code(), "message", violation.message()))
                .toList());
        return problem;
    }

    @ExceptionHandler(NotFoundException.class)
    ProblemDetail missing(NotFoundException exception, HttpServletRequest request) {
        return ApiErrors.of(HttpStatus.NOT_FOUND, "Not found", exception.getMessage(), request.getRequestURI());
    }

    @ExceptionHandler(ConflictException.class)
    ProblemDetail conflict(ConflictException exception, HttpServletRequest request) {
        return ApiErrors.of(HttpStatus.CONFLICT, "Conflict", exception.getMessage(), request.getRequestURI());
    }

    @ExceptionHandler({OptimisticLockingFailureException.class, ObjectOptimisticLockingFailureException.class})
    ProblemDetail optimisticLock(OptimisticLockingFailureException exception, HttpServletRequest request) {
        return ApiErrors.of(
                HttpStatus.CONFLICT,
                "Conflict",
                "The permit was changed by a concurrent update",
                request.getRequestURI());
    }

    @ExceptionHandler(AccessDeniedException.class)
    ProblemDetail denied(AccessDeniedException exception, HttpServletRequest request) {
        String detail = exception.getMessage() == null || exception.getMessage().isBlank()
                ? "You do not have access to this operation"
                : exception.getMessage();
        return ApiErrors.of(HttpStatus.FORBIDDEN, "Forbidden", detail, request.getRequestURI());
    }

    @ExceptionHandler(LoginLockedException.class)
    ResponseEntity<ProblemDetail> locked(LoginLockedException exception, HttpServletRequest request) {
        ProblemDetail problem = ApiErrors.of(
                HttpStatus.TOO_MANY_REQUESTS,
                "Too many requests",
                "Login is temporarily locked",
                request.getRequestURI());
        problem.setProperty("code", "LOGIN_LOCKED");
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(exception.retryAfterSeconds()))
                .body(problem);
    }

    @ExceptionHandler(AuthenticationException.class)
    ProblemDetail unauthenticated(AuthenticationException exception, HttpServletRequest request) {
        return ApiErrors.of(
                HttpStatus.UNAUTHORIZED, "Unauthorized", "Invalid username or password", request.getRequestURI());
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ProblemDetail integrity(DataIntegrityViolationException exception, HttpServletRequest request) {
        log.warn("Data integrity violation on {}", request.getRequestURI());
        return ApiErrors.of(
                HttpStatus.CONFLICT,
                "Conflict",
                "The request conflicts with an existing record",
                request.getRequestURI());
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception exception, HttpServletRequest request) {
        log.error("Unhandled error on {}", request.getRequestURI(), exception);
        return ApiErrors.of(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Internal error",
                "The request could not be completed",
                request.getRequestURI());
    }
}
