package com.swiftdrop.webhook.exception;

import com.swiftdrop.contracts.logging.LogSanitizer;
import com.swiftdrop.contracts.dto.ApiErrorResponse;
import com.swiftdrop.contracts.security.ForbiddenException;
import com.swiftdrop.contracts.security.UnauthenticatedCallerException;
import com.swiftdrop.webhook.security.UnsafeWebhookUrlException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.stream.Collectors;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(WebhookEndpointNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleEndpointNotFound(WebhookEndpointNotFoundException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiErrorResponse.of(HttpStatus.NOT_FOUND.value(), "Webhook Endpoint Not Found", ex.getMessage(), request.getRequestURI()));
    }

    @ExceptionHandler(DlqRecordNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleDlqNotFound(DlqRecordNotFoundException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiErrorResponse.of(HttpStatus.NOT_FOUND.value(), "DLQ Record Not Found", ex.getMessage(), request.getRequestURI()));
    }

    /** Retired legacy replay: 410 with a fixed message that names the replacement. */
    @ExceptionHandler(LegacyReplayRetiredException.class)
    public ResponseEntity<ApiErrorResponse> handleLegacyReplayRetired(LegacyReplayRetiredException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.GONE)
                .body(ApiErrorResponse.of(HttpStatus.GONE.value(), "Gone", ex.getMessage(), request.getRequestURI()));
    }

    @ExceptionHandler(FailedDeliveryNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleFailedDeliveryNotFound(FailedDeliveryNotFoundException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiErrorResponse.of(HttpStatus.NOT_FOUND.value(), "Failed Delivery Not Found", ex.getMessage(), request.getRequestURI()));
    }

    @ExceptionHandler(DeliveryNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleDeliveryNotFound(DeliveryNotFoundException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiErrorResponse.of(HttpStatus.NOT_FOUND.value(), "Delivery Not Found", ex.getMessage(), request.getRequestURI()));
    }

    /**
     * A query or path value of the wrong type (an unknown status, a malformed UUID). Without this the catch-all below
     * would turn it into a 500. The message names the parameter, never the value sent.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiErrorResponse.of(HttpStatus.BAD_REQUEST.value(), "Bad Request",
                        "Invalid value for parameter '" + ex.getName() + "'", request.getRequestURI()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidationErrors(MethodArgumentNotValidException ex, HttpServletRequest request) {
        String errors = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiErrorResponse.of(HttpStatus.BAD_REQUEST.value(), "Validation Failed", errors, request.getRequestURI()));
    }

    /** Webhook target URL refused by the destination (SSRF) policy. The message is a fixed, safe sentence. */
    @ExceptionHandler(UnsafeWebhookUrlException.class)
    public ResponseEntity<ApiErrorResponse> handleUnsafeWebhookUrl(UnsafeWebhookUrlException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiErrorResponse.of(HttpStatus.BAD_REQUEST.value(), "Invalid Webhook URL", ex.getMessage(),
                        request.getRequestURI()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiErrorResponse> handleIllegalArgument(IllegalArgumentException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiErrorResponse.of(HttpStatus.BAD_REQUEST.value(), "Bad Request", ex.getMessage(), request.getRequestURI()));
    }

    /** Missing or malformed gateway identity headers. */
    @ExceptionHandler(UnauthenticatedCallerException.class)
    public ResponseEntity<ApiErrorResponse> handleUnauthenticated(UnauthenticatedCallerException ex, HttpServletRequest request) {
        log.warn("Rejected request without verified caller identity path={} reason={}", LogSanitizer.clean(request.getRequestURI()), LogSanitizer.clean(ex.getMessage()));
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ApiErrorResponse.of(HttpStatus.UNAUTHORIZED.value(), "Unauthorized",
                        "Authentication is required", request.getRequestURI()));
    }

    /** The caller's role, or its missing merchant identity, does not permit the operation. */
    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<ApiErrorResponse> handleForbidden(ForbiddenException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ApiErrorResponse.of(HttpStatus.FORBIDDEN.value(), "Forbidden",
                        "You are not permitted to perform this operation", request.getRequestURI()));
    }

    /** Raised, for example, when deleting an endpoint that delivery jobs still reference. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiErrorResponse> handleDataIntegrityViolation(DataIntegrityViolationException ex, HttpServletRequest request) {
        log.warn("Request conflicts with stored data path={} cause={}", LogSanitizer.clean(request.getRequestURI()), ex.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiErrorResponse.of(HttpStatus.CONFLICT.value(), "Conflict",
                        "The request conflicts with existing records. An endpoint with delivery history cannot be deleted; deactivate it instead.",
                        request.getRequestURI()));
    }

    /** Internal exception messages can contain SQL, hostnames or payload fragments, so they are logged, not returned. */
    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ApiErrorResponse> handleGeneric(RuntimeException ex, HttpServletRequest request) {
        log.error("Unhandled error path={}", LogSanitizer.clean(request.getRequestURI()), ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiErrorResponse.of(HttpStatus.INTERNAL_SERVER_ERROR.value(), "Internal Server Error",
                        "An unexpected error occurred", request.getRequestURI()));
    }
}
