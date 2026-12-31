// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.exception;

import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.common.consts.UserRole;
import com.cs.common.dto.ResultEntity;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.manager.EnglishMessages;
import com.cs.manager.service.PermissionService;
import com.cs.persistence.dao.UserPermissionDao;
import com.cs.persistence.entity.UserPermissionEntity;
import jakarta.validation.constraints.NotBlank;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.validation.method.MethodValidationResult;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

/**
 * Every request the framework refuses before the handler body runs, and every method-level denial,
 * with the status, the business code and the English text it answers — once with the status mapping on
 * and once with it off for the legacy frontend. Each row is a real exception of the kind MVC or the
 * advisor raises; the texts are what the frontend shows.
 */
@RunWith(Parameterized.class)
public class ExceptionControllerMatrixTest {

    @Parameterized.Parameters(name = "{0}")
    public static Object[][] refusals() throws Exception {
        return new Object[][]{
                row("a missing request part", c -> c.missingRequestPartException(new MissingServletRequestPartException("file")),
                        HttpStatus.BAD_REQUEST, ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "invalid arguments,Missing required request part: file"),
                row("an unsupported method", c -> c.requestMethodNotSupportedException(
                        new HttpRequestMethodNotSupportedException("DELETE", List.of("GET", "POST"))),
                        HttpStatus.METHOD_NOT_ALLOWED, ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "invalid arguments,Request method [DELETE] is not supported"),
                row("an unsupported media type", c -> c.httpMediaTypeNotSupportedException(
                        new HttpMediaTypeNotSupportedException(MediaType.TEXT_PLAIN, List.of(MediaType.APPLICATION_JSON))),
                        HttpStatus.UNSUPPORTED_MEDIA_TYPE, ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "invalid arguments,Request media type [text/plain] is not supported"),
                row("a missing request parameter", c -> c.missingRequestParameterException(
                        missingParameter("name", "String")),
                        null, ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "invalid arguments,Missing required request parameter: name"),
                row("an unconvertible request parameter", c -> c.methodArgumentTypeMismatchException(
                        new MethodArgumentTypeMismatchException("abc", Long.class, "id", methodParameter(),
                                new NumberFormatException("For input string: \"abc\""))),
                        null, ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        "invalid arguments,Request parameter [id] has an invalid value, expected type [Long]"),
                row("built-in method validation listing every violation", c -> c.handlerMethodValidationException(
                        methodValidation(List.of(
                                new ParameterValidationResult(new MethodParameter(EXPORT_HANDLER, 0), null,
                                        List.of(new FieldError("ids", "", "must not be empty"))),
                                new ParameterValidationResult(new MethodParameter(EXPORT_HANDLER, 1), null,
                                        List.of(new ObjectError("note", "size must be between 3 and 64"))),
                                new ParameterValidationResult(new MethodParameter(EXPORT_HANDLER, 2), null,
                                        List.of(new FieldError("request", "label", "must not be blank")))))),
                        null, ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                        // object-level errors have no field to name; a field error is reported as "field: message"
                        "invalid arguments,must not be empty; size must be between 3 and 64; label: must not be blank"),
                row("method validation without a usable message", c -> c.handlerMethodValidationException(
                        methodValidation(Collections.singletonList(
                                new ParameterValidationResult(new MethodParameter(EXPORT_HANDLER, 0), null,
                                        Collections.singletonList(new ObjectError("ids", (String) null)))))),
                        null, ResponseErrorCode.ERROR_INVALID_ARGUMENT, "invalid arguments"),
                row("a permission-matrix denial", c -> c.accessDeniedException(
                        matrixDenial(PermissionModule.DATASOURCE, PermissionAction.C, "R")),
                        HttpStatus.FORBIDDEN, ResponseErrorCode.ERROR_ACCESS_FORBIDDEN,
                        // the detail is already localized by the judge, with {0} filled in; the code's text leads
                        "access forbidden,No Permission to access: DATASOURCE/C"),
                row("an admin-only denial", ExceptionControllerMatrixTest::adminOnlyDenialAnswered,
                        HttpStatus.FORBIDDEN, ResponseErrorCode.ERROR_ACCESS_FORBIDDEN,
                        "access forbidden,Only an administrator may perform this action"),
                row("Spring Security's own AccessDeniedException", c -> c.accessDeniedException(
                        new AccessDeniedException("Access is denied")),
                        HttpStatus.FORBIDDEN, ResponseErrorCode.ERROR_ACCESS_FORBIDDEN,
                        "access forbidden,Access is denied"),
        };
    }

    /** One refusal: what to call on the controller, and what it answers. */
    private static Object[] row(String name, Function<ExceptionController, ResponseEntity<ResultEntity>> refusal,
                                 HttpStatus status, ResponseErrorCode code, String message) {
        return new Object[]{name, refusal, status, code, message};
    }

    private static final Method EXPORT_HANDLER = exportHandler();

    private static Method exportHandler() {
        try {
            // the export signature of ApiAssignmentController, where @NotEmpty sits on the body
            return SampleRequest.class.getDeclaredMethod("exportAssignments", List.class, String.class, String.class);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    private final String name;
    private final Function<ExceptionController, ResponseEntity<ResultEntity>> refusal;
    /** Null: the status that goes with the code. */
    private final HttpStatus status;
    private final ResponseErrorCode code;
    private final String message;

    public ExceptionControllerMatrixTest(String name,
                                         Function<ExceptionController, ResponseEntity<ResultEntity>> refusal,
                                         HttpStatus status, ResponseErrorCode code, String message) {
        this.name = name;
        this.refusal = refusal;
        this.status = status;
        this.code = code;
        this.message = message;
    }

    private ExceptionController controller;

    @org.junit.Before
    public void setUp() {
        controller = new ExceptionController();
        DataTaskTestSupport.setField(controller, "httpStatusMappingEnabled", true);
    }

    @Test
    public void answersWithItsStatusCodeAndText() {
        ResponseEntity<ResultEntity> response = EnglishMessages.in(() -> refusal.apply(controller));

        Assert.assertEquals(name, null == status ? HttpStatus.valueOf(code.getHttpStatus()) : status,
                response.getStatusCode());
        Assert.assertNotNull(response.getBody());
        Assert.assertEquals(name, Integer.valueOf(code.getCode()), response.getBody().getCode());
        Assert.assertEquals(name, message, response.getBody().getMessage());
    }

    @Test
    public void answersHttp200WithTheCodeWhenStatusMappingIsDisabled() {
        DataTaskTestSupport.setField(controller, "httpStatusMappingEnabled", false);

        ResponseEntity<ResultEntity> response = EnglishMessages.in(() -> refusal.apply(controller));

        Assert.assertEquals(name, HttpStatus.OK, response.getStatusCode());
        Assert.assertNotNull(response.getBody());
        Assert.assertEquals(name, Integer.valueOf(code.getCode()), response.getBody().getCode());
    }

    /* ---------------------------------- the exceptions as MVC and the advisor raise them ---------------------------------- */

    private static org.springframework.web.bind.MissingServletRequestParameterException missingParameter(
            String name, String type) {
        return new org.springframework.web.bind.MissingServletRequestParameterException(name, type);
    }

    private static HandlerMethodValidationException methodValidation(List<ParameterValidationResult> results) {
        return new HandlerMethodValidationException(
                MethodValidationResult.create(new SampleRequest(), EXPORT_HANDLER, results));
    }

    private static MethodParameter methodParameter() {
        try {
            // a realistic handler signature: (String name) argument
            return new MethodParameter(SampleRequest.class.getDeclaredMethod("sampleHandler", String.class), 0);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A signed-in USER; the thread-bound SecurityContext is cleared by the callers. */
    private static UsernamePasswordAuthenticationToken user(String name) {
        return new UsernamePasswordAuthenticationToken(name, "n/a",
                Collections.singletonList(new SimpleGrantedAuthority(UserRole.USER.authority())));
    }

    /**
     * What the {@code @RequirePermission} advisor lets out of a controller method, built by the real
     * judge: {@code alice} holds exactly {@code grantedActions} on {@code module} and asks for
     * {@code action}. (The row lookup is the only thing faked; the decision and its text are real.)
     */
    private static AuthorizationDeniedException matrixDenial(PermissionModule module, PermissionAction action,
                                                             String grantedActions) {
        PermissionService permissionService = new PermissionService();
        DataTaskTestSupport.setField(permissionService, "userPermissionDao", new UserPermissionDao() {
            @Override
            public UserPermissionEntity findByUsernameAndModule(String username, String moduleName) {
                return UserPermissionEntity.builder()
                        .username(username).module(moduleName).actions(grantedActions).build();
            }
        });
        SecurityContextHolder.getContext().setAuthentication(user("alice"));
        try {
            permissionService.checkCurrent(module, action);
            throw new AssertionError("alice holds only " + grantedActions + " on " + module
                    + ": " + action + " must be denied");
        } catch (AuthorizationDeniedException e) {
            return e;
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    /** What the {@code @RequireAdmin} advisor lets out for a USER: denied whatever the matrix says. */
    private static ResponseEntity<ResultEntity> adminOnlyDenialAnswered(ExceptionController controller) {
        SecurityContextHolder.getContext().setAuthentication(user("alice"));
        try {
            new PermissionService().checkAdminCurrent();
            throw new AssertionError("a USER must not pass an admin-only endpoint");
        } catch (AuthorizationDeniedException e) {
            return controller.accessDeniedException(e);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @SuppressWarnings("unused")
    private static class SampleRequest {
        @NotBlank(message = "name不能为空")
        private final String name = null;

        void sampleHandler(String name) {
        }

        void exportAssignments(List<Long> ids, String note, String label) {
        }
    }
}
