// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.exception;

import com.cs.common.dto.ResultEntity;
import com.cs.common.exception.*;
import com.cs.common.util.I18nUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.ibatis.builder.BuilderException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.bind.annotation.*;

import jakarta.validation.ConstraintViolationException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@ControllerAdvice
public class ExceptionController {

    /**
     * Whether to map error codes to real HTTP status codes; when disabled all errors return HTTP 200 (legacy built-in frontend compatibility)
     */
    @Value("${datapoly.manager.http-status-mapping.enabled:true}")
    private boolean httpStatusMappingEnabled;

    @ExceptionHandler(value = {MethodArgumentNotValidException.class})
    public ResponseEntity<ResultEntity> argumentValidException(MethodArgumentNotValidException e) {
        log.error("Invalid arguments error:", e);

        String errorMessage = e.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .collect(Collectors.joining("; "));

        return respond(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                ResultEntity.failed(ResponseErrorCode.ERROR_INVALID_ARGUMENT, errorMessage));
    }

    /**
     * Method-level validation (@Validated on controllers): parameter constraint violations
     * are client errors, not 500s.
     */
    @ExceptionHandler(value = {ConstraintViolationException.class})
    public ResponseEntity<ResultEntity> constraintViolationException(ConstraintViolationException e) {
        String errorMessage = e.getConstraintViolations().stream()
                .map(violation -> violation.getPropertyPath() + ": " + violation.getMessage())
                .collect(Collectors.joining("; "));

        return respond(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                ResultEntity.failed(ResponseErrorCode.ERROR_INVALID_ARGUMENT, errorMessage));
    }

    /**
     * Boot 3 起 Spring MVC 对未映射路径恒抛 NoHandlerFoundException（原
     * spring.mvc.throw-exception-if-no-handler-found=false 已弃用失效），在此等价恢复
     * 旧 404 语义，避免未匹配路径落入 500 内部错误。
     */
    @ExceptionHandler(value = {NoHandlerFoundException.class})
    public ResponseEntity<ResultEntity> noHandlerFoundException(NoHandlerFoundException e) {
        return respond(ResponseErrorCode.ERROR_PATH_NOT_EXISTS,
                ResultEntity.failed(ResponseErrorCode.ERROR_PATH_NOT_EXISTS,
                        e.getHttpMethod() + " " + e.getRequestURL() + " not exists"));
    }

    /**
     * Method-security denials ({@code @RequirePermission} / {@code @RequireAdmin}) reach the
     * advice as AccessDeniedException; answering with the generic handler would turn a missing
     * permission into a 500. The exception message is already the i18n'd permission detail.
     */
    @ExceptionHandler(value = {AccessDeniedException.class})
    public ResponseEntity<ResultEntity> accessDeniedException(AccessDeniedException e) {
        return respond(ResponseErrorCode.ERROR_ACCESS_FORBIDDEN,
                ResultEntity.failed(ResponseErrorCode.ERROR_ACCESS_FORBIDDEN, e.getMessage()));
    }

    /**
     * A template that does not parse is the caller's input, not a server fault: the editors' parse and
     * debug buttons, and the save path of both features, all reach it through the same parser
     * ({@code XmlSqlTemplate}). Answering the generic internal error left nothing to act on — the
     * message names the offending element when it is a dynamic tag.
     */
    @ExceptionHandler(value = {BuilderException.class})
    public ResponseEntity<ResultEntity> sqlTemplateParseException(BuilderException e) {
        String reason = StringUtils.defaultString(e.getMessage());
        log.warn("Invalid SQL template: {}", reason);
        // the reason doubles as the fallback text, so the message stays actionable even without the bundle
        String message = I18nUtils.getMessage("sql.template.invalid", reason, reason);

        return respond(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                ResultEntity.failed(ResponseErrorCode.ERROR_INVALID_ARGUMENT, message));
    }

    /**
     * A body that does not parse is the caller's mistake: the request never reached the handler, so
     * it must not fall through to the generic handler as a 500 with a stack trace (an anonymous
     * {@code POST /user/login} with broken JSON could print one per request). The parser's own
     * message quotes the body, so neither the answer nor the log carries it.
     */
    @ExceptionHandler(value = {HttpMessageNotReadableException.class})
    public ResponseEntity<ResultEntity> httpMessageNotReadableException(HttpMessageNotReadableException e) {
        log.warn("Unreadable request body: {}",
                NestedExceptionUtils.getMostSpecificCause(e).getClass().getSimpleName());
        return respond(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                ResultEntity.failed(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        I18nUtils.getMessage("common.request.body.unreadable")));
    }

    @ExceptionHandler(value = {MissingServletRequestParameterException.class})
    public ResponseEntity<ResultEntity> missingRequestParameterException(MissingServletRequestParameterException e) {
        log.warn("Missing request parameter: {}", e.getParameterName());
        return respond(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                ResultEntity.failed(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        I18nUtils.getMessage("common.request.param.missing",
                                new Object[]{e.getParameterName()})));
    }

    /**
     * A path variable or request parameter that does not convert to the handler's type
     * (an id such as {@code abc}). The offending value is not echoed, the parameter name is.
     */
    @ExceptionHandler(value = {MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ResultEntity> methodArgumentTypeMismatchException(MethodArgumentTypeMismatchException e) {
        Class<?> requiredType = e.getRequiredType();
        String expected = null == requiredType ? "Object" : requiredType.getSimpleName();
        log.warn("Request parameter [{}] does not convert to {}", e.getName(), expected);
        return respond(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                ResultEntity.failed(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        I18nUtils.getMessage("common.request.param.type.mismatch",
                                new Object[]{e.getName(), expected})));
    }

    /**
     * Built-in method validation (Spring 6.1+ runs it inside MVC, before the bean is invoked): every violated
     * constraint is listed, the answer is an invalid argument rather than a 500. It is raised for a handler
     * WITHOUT class-level {@code @Validated}: for a {@code @Validated} class
     * {@code HandlerMethod.MethodValidationInitializer#checkArguments} skips the built-in validation, because
     * there the constraints are enforced by the method-validation proxy and arrive as
     * {@link ConstraintViolationException} — so {@link #constraintViolationException} and this handler cover
     * two different kinds of controller, neither shadows the other.
     */
    @ExceptionHandler(value = {HandlerMethodValidationException.class})
    public ResponseEntity<ResultEntity> handlerMethodValidationException(HandlerMethodValidationException e) {
        List<String> errors = new ArrayList<>();
        for (MessageSourceResolvable error : e.getAllErrors()) {
            String detail = error.getDefaultMessage();
            if (StringUtils.isBlank(detail)) {
                continue;
            }
            // object-level errors (a whole @RequestBody) carry no field name
            if (error instanceof FieldError && StringUtils.isNotBlank(((FieldError) error).getField())) {
                detail = ((FieldError) error).getField() + ": " + detail;
            }
            errors.add(detail);
        }
        log.warn("Invalid request arguments on handler [{}]: {} validation error(s)",
                e.getMethod().getName(), errors.size());

        // without any usable detail the code's own text is the whole message (not said twice)
        ResultEntity body = errors.isEmpty()
                ? ResultEntity.failed(ResponseErrorCode.ERROR_INVALID_ARGUMENT)
                : ResultEntity.failed(ResponseErrorCode.ERROR_INVALID_ARGUMENT, String.join("; ", errors));
        return respond(ResponseErrorCode.ERROR_INVALID_ARGUMENT, body);
    }

    /**
     * An unmapped path under a static-resource mapping (Boot 3 answers {@link NoResourceFoundException}
     * there, the same way unmapped handler paths answer {@link NoHandlerFoundException}): a 404
     * in the same shape, not an internal error.
     */
    @ExceptionHandler(value = {NoResourceFoundException.class})
    public ResponseEntity<ResultEntity> noResourceFoundException(NoResourceFoundException e) {
        return respond(ResponseErrorCode.ERROR_PATH_NOT_EXISTS,
                ResultEntity.failed(ResponseErrorCode.ERROR_PATH_NOT_EXISTS,
                        e.getHttpMethod() + " " + e.getResourcePath() + " not exists"));
    }

    /** The import endpoint without its {@code file} part: an incomplete request, not a server fault. */
    @ExceptionHandler(value = {MissingServletRequestPartException.class})
    public ResponseEntity<ResultEntity> missingRequestPartException(MissingServletRequestPartException e) {
        log.warn("Missing request part: {}", e.getRequestPartName());
        return respond(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                ResultEntity.failed(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        I18nUtils.getMessage("common.request.part.missing",
                                new Object[]{e.getRequestPartName()})));
    }

    /**
     * A method the path does not answer (a GET on a POST-only endpoint). There is no error code for a 405,
     * so the body is the generic invalid-argument one and only the HTTP status says "method not allowed" —
     * with the {@code Allow} header RFC 9110 requires a 405 to carry.
     */
    @ExceptionHandler(value = {HttpRequestMethodNotSupportedException.class})
    public ResponseEntity<ResultEntity> requestMethodNotSupportedException(HttpRequestMethodNotSupportedException e) {
        log.warn("Request method [{}] is not supported on this path", e.getMethod());
        ResponseEntity<ResultEntity> response = respond(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                HttpStatus.METHOD_NOT_ALLOWED,
                ResultEntity.failed(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        I18nUtils.getMessage("common.request.method.not.supported",
                                new Object[]{e.getMethod()})));
        Set<HttpMethod> allowed = e.getSupportedHttpMethods();
        if (null == allowed || allowed.isEmpty()) {
            return response;
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setAllow(allowed);
        return new ResponseEntity<>(response.getBody(), headers, response.getStatusCode());
    }

    /**
     * A content type the endpoint does not read (a plain-text body on a JSON endpoint): the same shape as
     * the 405 above, with the status 415.
     */
    @ExceptionHandler(value = {HttpMediaTypeNotSupportedException.class})
    public ResponseEntity<ResultEntity> httpMediaTypeNotSupportedException(HttpMediaTypeNotSupportedException e) {
        log.warn("Request content type [{}] is not supported on this path", e.getContentType());
        return respond(ResponseErrorCode.ERROR_INVALID_ARGUMENT, HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                ResultEntity.failed(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        I18nUtils.getMessage("common.request.media_type.not.supported",
                                new Object[]{String.valueOf(e.getContentType())})));
    }

    /**
     * Last resort. {@code Throwable} rather than {@code Exception} on purpose: the script engine rethrows an
     * {@code Error} (a StackOverflowError of a runaway recursion) unchanged, and with only {@code Exception}
     * caught here such a failure fell through to the container's error page — no longer a
     * {@link ResultEntity} — and skipped the common handling below. Every more specific handler above still
     * wins: Spring picks the handler whose exception type is closest to the one that was thrown.
     */
    @ExceptionHandler(Throwable.class)
    public ResponseEntity<ResultEntity> errorHandler(Throwable e) {
        if (e instanceof CommonException) {
            CommonException ex = (CommonException) e;
            return respond(ex.getCode(), ResultEntity.failed(ex.getCode(), ex.getMessage()));
        }

        log.error("Error:", e);
        // Raw exception details go to logs only; the response body carries a generic message (H1)
        return respond(ResponseErrorCode.ERROR_INTERNAL_ERROR,
                ResultEntity.failed(ResponseErrorCode.ERROR_INTERNAL_ERROR,
                        I18nUtils.getMessage("exception.ERROR_INTERNAL_ERROR")));
    }

    private ResponseEntity<ResultEntity> respond(ResponseErrorCode code, ResultEntity entity) {
        return ResponseEntity.status(httpStatusMappingEnabled ? code.getHttpStatus() : 200).body(entity);
    }

    /**
     * For a failure whose HTTP status has no {@link ResponseErrorCode} of its own (405, 415): the body is the
     * given code's, the status is the given one — or, for the legacy built-in frontend, the same 200 as every
     * other error.
     */
    private ResponseEntity<ResultEntity> respond(ResponseErrorCode code, HttpStatus status, ResultEntity entity) {
        return ResponseEntity.status(httpStatusMappingEnabled ? status : HttpStatus.OK).body(entity);
    }
}
