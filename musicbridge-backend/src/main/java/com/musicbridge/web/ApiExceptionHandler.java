package com.musicbridge.web;

import com.musicbridge.download.DownloadApiException;
import com.musicbridge.error.ErrorCatalog;
import com.musicbridge.error.UserError;
import com.musicbridge.lyricsdraft.LyricsDraftApiException;
import com.musicbridge.provider.error.ProviderException;
import com.musicbridge.provider.manager.ProviderBudgetExhaustedException;
import com.musicbridge.recognition.RecognitionApiException;
import com.musicbridge.security.AccessForbiddenException;
import com.musicbridge.security.ResourceNotFoundException;
import com.musicbridge.security.UnauthenticatedException;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import java.util.stream.Collectors;

/**
 * 把 Provider 归一化错误码映射为 HTTP 状态，避免业务层重复拼装响应。
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ProviderException.class)
    public ResponseEntity<ApiError> handleProviderException(ProviderException exception) {
        HttpStatus status = switch (exception.errorCode()) {
            case CONFIG_ERROR -> HttpStatus.INTERNAL_SERVER_ERROR;
            case AUTH_INVALID -> HttpStatus.BAD_GATEWAY;
            case PERMISSION_DENIED -> HttpStatus.FORBIDDEN;
            case QUOTA_EXCEEDED, RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS;
            case TEMPORARY_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case UNSUPPORTED_INPUT -> HttpStatus.BAD_REQUEST;
            case NO_MATCH -> HttpStatus.NOT_FOUND;
            case UPSTREAM_ERROR -> HttpStatus.BAD_GATEWAY;
        };
        return ResponseEntity.status(status)
                .body(ApiError.from(UserError.fromCode(exception.errorCode().name(), exception.getMessage(),
                        exception.providerId(), errorDetails(exception)), exception.providerId()));
    }

    /** M7 AI 歌词草稿异常：保留业务状态码与错误码，并补齐统一错误元数据 */
    @ExceptionHandler(LyricsDraftApiException.class)
    public ResponseEntity<ApiError> handleLyricsDraftApi(LyricsDraftApiException exception) {
        com.musicbridge.error.ErrorCatalog.Definition definition =
                com.musicbridge.error.ErrorCatalog.lookup(exception.code());
        UserError error = new UserError(exception.code(), exception.getMessage(),
                definition.known() ? definition.retryable() : false,
                exception.details(), definition.known() ? definition.source() : "ai-lyrics",
                java.time.Instant.now().toString());
        return ResponseEntity.status(exception.status()).body(ApiError.from(error, null));
    }

    /** M6 下载任务业务异常：保留任务冲突/禁止状态码与业务错误码 */
    @ExceptionHandler(DownloadApiException.class)
    public ResponseEntity<ApiError> handleDownloadApi(DownloadApiException exception) {
        return ResponseEntity.status(exception.status())
                .body(new ApiError(exception.code(), exception.getMessage(), null));
    }

    @ExceptionHandler(ProviderBudgetExhaustedException.class)
    public ResponseEntity<ApiError> handleBudgetExhausted(ProviderBudgetExhaustedException exception) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(new ApiError("BUDGET_EXHAUSTED", exception.getMessage(), null));
    }

    @ExceptionHandler(UnauthenticatedException.class)
    public ResponseEntity<ApiError> handleUnauthenticated(UnauthenticatedException exception) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ApiError("UNAUTHENTICATED", exception.getMessage(), null));
    }

    @ExceptionHandler(AccessForbiddenException.class)
    public ResponseEntity<ApiError> handleForbidden(AccessForbiddenException exception) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ApiError("FORBIDDEN", exception.getMessage(), null));
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiError> handleNotFound(ResourceNotFoundException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("NOT_FOUND", exception.getMessage(), null));
    }

    @ExceptionHandler(PayloadTooLargeException.class)
    public ResponseEntity<ApiError> handlePayloadTooLarge(PayloadTooLargeException exception) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(new ApiError("PAYLOAD_TOO_LARGE", exception.getMessage(), null));
    }

    /** 容器层 multipart 限制触发时的兜底映射，与业务层实际字节校验保持同一状态码 */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiError> handleMaxUploadSize(MaxUploadSizeExceededException exception) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(ApiError.from(UserError.fromCode("PAYLOAD_TOO_LARGE", "文件超过 25 MB 上限"), null));
    }

    @ExceptionHandler(UnsupportedMediaTypeException.class)
    public ResponseEntity<ApiError> handleUnsupportedMediaType(UnsupportedMediaTypeException exception) {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(new ApiError("UNSUPPORTED_MEDIA_TYPE", exception.getMessage(), null));
    }

    /** multipart 缺少 part 或结构无法解析 */
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ApiError> handleMissingPart(MissingServletRequestPartException exception) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("INVALID_REQUEST", "缺少必要的请求部分: " + exception.getRequestPartName(), null));
    }

    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ApiError> handleMultipart(MultipartException exception) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("INVALID_REQUEST", "multipart 请求无法解析", null));
    }

    /** Bean Validation：请求体字段校验失败，统一返回 400 + 字段级说明 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleInvalidBody(MethodArgumentNotValidException exception) {
        String details = exception.getBindingResult().getFieldErrors().stream()
                .map(this::describe)
                .collect(Collectors.joining("; "));
        return invalid(details);
    }

    /** Bean Validation：路径参数/查询参数校验失败 */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiError> handleInvalidParameter(ConstraintViolationException exception) {
        String details = exception.getConstraintViolations().stream()
                .map(violation -> violation.getPropertyPath() + ": " + violation.getMessage())
                .collect(Collectors.joining("; "));
        return invalid(details);
    }

    @ExceptionHandler(InvalidRequestException.class)
    public ResponseEntity<ApiError> handleInvalidRequest(InvalidRequestException exception) {
        return invalid(exception.getMessage());
    }

    /** 查询参数/路径参数类型不匹配（例如 page=abc）统一按输入不合法处理 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> handleTypeMismatch(MethodArgumentTypeMismatchException exception) {
        return invalid("参数类型不合法: " + exception.getName());
    }

    /** 识曲同步阶段业务异常：状态码与错误码在异常中已归一化（503/429/400） */
    @ExceptionHandler(RecognitionApiException.class)
    public ResponseEntity<ApiError> handleRecognitionApi(RecognitionApiException exception) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(exception.status());
        if (exception.retryAfter()) {
            builder.header(HttpHeaders.RETRY_AFTER, "2");
        }
        return builder.body(new ApiError(exception.code(), exception.getMessage(), null));
    }

    /** 请求体不是合法 JSON、字段类型不匹配等解析失败 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleUnreadableBody(HttpMessageNotReadableException exception) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("INVALID_REQUEST", "请求体无法解析", null));
    }

    private String describe(FieldError error) {
        return error.getField() + ": " + error.getDefaultMessage();
    }

    private ResponseEntity<ApiError> invalid(String message) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("VALIDATION_FAILED", message, null));
    }

    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public ResponseEntity<ApiError> handleResponseStatus(
            org.springframework.web.server.ResponseStatusException exception) {
        int value = exception.getStatusCode().value();
        HttpStatus status = HttpStatus.resolve(value);
        if (status == null) {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        String code = switch (status) {
            case FORBIDDEN -> "FORBIDDEN";
            case NOT_FOUND -> "NOT_FOUND";
            case UNAUTHORIZED -> "UNAUTHENTICATED";
            case BAD_REQUEST -> "INVALID_REQUEST";
            case TOO_MANY_REQUESTS -> "RATE_LIMITED";
            default -> status.is5xxServerError() ? "INTERNAL_ERROR" : "REQUEST_FAILED";
        };
        String message = exception.getReason() == null || exception.getReason().isBlank()
                ? "请求处理失败，请稍后重试" : exception.getReason();
        return ResponseEntity.status(status).body(new ApiError(code, message, null));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ApiError> handleDatabase(DataAccessException exception) {
        log.error("数据库访问失败 type={}", exception.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiError.from(UserError.fromCode("DATABASE_UNAVAILABLE",
                        "本地数据库暂时不可用，请稍后重试"), null));
    }

    /** 未分类异常：只返回安全通用错误，不暴露堆栈、路径、密钥或原始异常文本 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(Exception exception) {
        log.error("未分类服务异常 type={}", exception.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiError.from(UserError.fromCode("INTERNAL_ERROR",
                        "服务内部错误，请稍后重试"), null));
    }

    private static java.util.Map<String, Object> errorDetails(ProviderException exception) {
        java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
        if (exception.providerErrorCode() != null) {
            details.put("providerErrorCode", exception.providerErrorCode());
        }
        if (exception.httpStatus() != null) {
            details.put("httpStatus", exception.httpStatus());
        }
        if (exception.retryAfter() != null) {
            details.put("retryAfterSeconds", exception.retryAfter().toSeconds());
        }
        return details;
    }
}
