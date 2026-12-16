// Use of this source code is governed by a BSD-style license
package com.cs.manager.exception;

import com.cs.common.dto.ResultEntity;
import com.cs.common.exception.CommonException;
import com.cs.common.consts.PermissionAction;
import com.cs.common.consts.PermissionModule;
import com.cs.common.consts.UserRole;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.core.datatask.DataTaskTestSupport;
import com.cs.manager.EnglishMessages;
import com.cs.manager.WarnLogCapture;
import com.cs.manager.service.PermissionService;
import com.cs.persistence.dao.UserPermissionDao;
import com.cs.persistence.entity.UserPermissionEntity;
import com.cs.template.XmlSqlTemplate;
import com.fasterxml.jackson.core.JsonParseException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotBlank;
import org.apache.ibatis.builder.BuilderException;
import org.junit.*;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.validation.method.MethodValidationResult;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * How an unparseable SQL template reaches its caller. Both editors' 入参解析/调试 buttons and the save
 * path of both features parse through {@code XmlSqlTemplate}, and a failure fell through to the generic
 * internal error — a 500 whose body said nothing about what to fix. It is caller input, so it answers as
 * an invalid argument, and the reason (which names the offending element for a dynamic tag) is in the body.
 */
public class ExceptionControllerTest {

    private ExceptionController controller;

    @Before
    public void setUp() throws Exception {
        controller = new ExceptionController();
        Field field = ExceptionController.class.getDeclaredField("httpStatusMappingEnabled");
        field.setAccessible(true);
        field.set(controller, true);
    }

    @Test
    public void unparseableTemplateIsAnInvalidArgumentNamingTheOffendingElement() {
        ResponseEntity<ResultEntity> response =
                controller.sqlTemplateParseException(parseFailure("select 1 <if test='a != null'>x</iff>"));

        Assert.assertEquals(HttpStatus.valueOf(ResponseErrorCode.ERROR_INVALID_ARGUMENT.getHttpStatus()),
                response.getStatusCode());
        ResultEntity body = response.getBody();
        Assert.assertNotNull(body);
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_INVALID_ARGUMENT.getCode()), body.getCode());
        Assert.assertTrue(describe(body), body.getMessage().contains("</iff>"));
    }

    @Test
    public void aWronglyCasedTagIsReportedWithItsFix() {
        ResponseEntity<ResultEntity> response =
                controller.sqlTemplateParseException(parseFailure("select 1 <IF test='a != null'>x</IF>"));

        ResultEntity body = response.getBody();
        Assert.assertNotNull(body);
        Assert.assertTrue(describe(body), body.getMessage().contains("<IF>"));
        Assert.assertTrue(describe(body), body.getMessage().contains("<if>"));
    }

    @Test
    public void plainSqlParsesWithoutReachingTheHandler() {
        // the counterpart of the cases above: operators and '&' are ordinary SQL text
        XmlSqlTemplate template = new XmlSqlTemplate(
                "select id from t_order where dt >= #{dt} and amount <= #{amount} and name like 'A&B%'");

        Assert.assertTrue(template.getParameterNames().containsKey("dt"));
        Assert.assertTrue(template.getParameterNames().containsKey("amount"));
    }

    @Test
    public void unexpectedFailuresStillAnswerAsInternalErrors() {
        ResponseEntity<ResultEntity> response = controller.errorHandler(new IllegalStateException("boom"));

        Assert.assertEquals(HttpStatus.valueOf(ResponseErrorCode.ERROR_INTERNAL_ERROR.getHttpStatus()),
                response.getStatusCode());
        ResultEntity body = response.getBody();
        Assert.assertNotNull(body);
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_INTERNAL_ERROR.getCode()), body.getCode());
    }

    @Test
    public void commonExceptionKeepsItsOwnCodeAndHttpStatus() {
        ResponseErrorCode code = ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS;
        CommonException exception = new CommonException(code, "id=42");

        ResponseEntity<ResultEntity> response = controller.errorHandler(exception);

        Assert.assertEquals(HttpStatus.valueOf(code.getHttpStatus()), response.getStatusCode());
        ResultEntity body = response.getBody();
        Assert.assertNotNull(body);
        Assert.assertEquals(Integer.valueOf(code.getCode()), body.getCode());
        Assert.assertTrue(body.getMessage().endsWith(exception.getMessage()));
    }

    @Test
    public void bodyValidationErrorsNameTheFieldAndDefaultMessage() throws Exception {
        BeanPropertyBindingResult bindingResult = new BeanPropertyBindingResult(new Object(), "request");
        bindingResult.addError(new FieldError("request", "name", "不能为空"));
        bindingResult.addError(new FieldError("request", "endpoint", "必须是 http(s) 地址"));
        MethodArgumentNotValidException exception = new MethodArgumentNotValidException(
                methodParameter(), bindingResult);

        ResponseEntity<ResultEntity> response = controller.argumentValidException(exception);

        Assert.assertEquals(HttpStatus.valueOf(ResponseErrorCode.ERROR_INVALID_ARGUMENT.getHttpStatus()),
                response.getStatusCode());
        ResultEntity body = response.getBody();
        Assert.assertNotNull(body);
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_INVALID_ARGUMENT.getCode()), body.getCode());
        Assert.assertTrue(describe(body), body.getMessage().contains("name: 不能为空"));
        Assert.assertTrue(describe(body), body.getMessage().contains("endpoint: 必须是 http(s) 地址"));
        Assert.assertTrue(describe(body), body.getMessage().contains("; "));
    }

    @Test
    public void parameterValidationErrorsAreInvalidArgumentsNotInternalErrors() {
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        Set<ConstraintViolation<SampleRequest>> violations = validator.validate(new SampleRequest());
        Assert.assertFalse("sample must actually violate", violations.isEmpty());

        ResponseEntity<ResultEntity> response =
                controller.constraintViolationException(new ConstraintViolationException(violations));

        Assert.assertEquals(HttpStatus.valueOf(ResponseErrorCode.ERROR_INVALID_ARGUMENT.getHttpStatus()),
                response.getStatusCode());
        ResultEntity body = response.getBody();
        Assert.assertNotNull(body);
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_INVALID_ARGUMENT.getCode()), body.getCode());
        Assert.assertTrue(describe(body), body.getMessage().contains("name: name不能为空"));
    }

    @Test
    public void unmappedPathIsA404StyleAnswerNotA500() {
        ResponseEntity<ResultEntity> response = controller.noHandlerFoundException(
                new NoHandlerFoundException("GET", "/api/nope", null));

        Assert.assertEquals(HttpStatus.valueOf(ResponseErrorCode.ERROR_PATH_NOT_EXISTS.getHttpStatus()),
                response.getStatusCode());
        ResultEntity body = response.getBody();
        Assert.assertNotNull(body);
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_PATH_NOT_EXISTS.getCode()), body.getCode());
        Assert.assertTrue(describe(body), body.getMessage().contains("GET /api/nope not exists"));
    }

    /**
     * An Error — the script engine rethrows a StackOverflowError unchanged — must not escape to the
     * container's error page: it is answered in the common envelope, its stack trace goes to the log and
     * nothing of it into the body.
     */
    @Test
    public void anErrorIsAnsweredAsAnInternalErrorWithItsStackTraceLogged() {
        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(ExceptionController.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            Throwable[] failures = {new AssertionError("assertion failed"), new StackOverflowError("runaway recursion")};
            for (Throwable failure : failures) {
                ResponseEntity<ResultEntity> response = controller.errorHandler(failure);

                Assert.assertEquals(HttpStatus.valueOf(ResponseErrorCode.ERROR_INTERNAL_ERROR.getHttpStatus()),
                        response.getStatusCode());
                ResultEntity body = response.getBody();
                Assert.assertNotNull(body);
                Assert.assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_INTERNAL_ERROR.getCode()), body.getCode());
                Assert.assertFalse(describe(body), body.getMessage().contains(failure.getMessage()));
            }
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        List<String> traced = new ArrayList<>();
        for (ch.qos.logback.classic.spi.ILoggingEvent event : appender.list) {
            if (null != event.getThrowableProxy()) {
                traced.add(event.getThrowableProxy().getClassName());
            }
        }
        Assert.assertEquals("one log line with the stack trace of each Error",
                java.util.Arrays.asList(AssertionError.class.getName(), StackOverflowError.class.getName()), traced);
    }

    // ------------------------------------------------------------------
    // Requests the framework refuses before the handler runs
    // ------------------------------------------------------------------

    /** A 405 carries the allowed methods in the Allow header; the status, code and text are in ExceptionControllerMatrixTest. */
    @Test
    public void unsupportedMethodNamesTheAllowedMethodsInTheAllowHeader() {
        ResponseEntity<ResultEntity> response = controller.requestMethodNotSupportedException(
                new HttpRequestMethodNotSupportedException("DELETE", List.of("GET", "POST")));

        Assert.assertEquals(java.util.Set.of(HttpMethod.GET, HttpMethod.POST), response.getHeaders().getAllow());
    }

    /** A 405 whose alternatives are unknown carries no Allow header rather than an empty one. */
    @Test
    public void unsupportedMethodWithoutKnownAlternativesCarriesNoAllowHeader() {
        ResponseEntity<ResultEntity> response = controller.requestMethodNotSupportedException(
                new HttpRequestMethodNotSupportedException("DELETE"));

        Assert.assertEquals(HttpStatus.METHOD_NOT_ALLOWED, response.getStatusCode());
        Assert.assertTrue(response.getHeaders().getAllow().isEmpty());
    }

    @Test
    public void httpStatusMappingCanBeDisabledForLegacyFrontends() throws Exception {
        Field flag = ExceptionController.class.getDeclaredField("httpStatusMappingEnabled");
        flag.setAccessible(true);
        flag.set(controller, false);

        ResponseEntity<ResultEntity> response = controller.errorHandler(new IllegalStateException("boom"));
        Assert.assertEquals(HttpStatus.OK, response.getStatusCode());
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_INTERNAL_ERROR.getCode()),
                response.getBody().getCode());
    }

    // ------------------------------------------------------------------
    // Framework-level client errors: the request never reached the handler body
    // ------------------------------------------------------------------

    /**
     * What a broken {@code POST /user/login} body produces (it is anonymous, so it must not print
     * a stack trace per request either). The parser's own message quotes the body; the answer carries
     * a generic text, and the one log line carries neither the body nor a throwable.
     */
    @Test
    public void unreadableBodyIsAnInvalidArgumentThatKeepsTheParserDetailInside() throws Exception {
        WarnLogCapture captured = WarnLogCapture.attach(ExceptionController.class);
        try {
            ResponseEntity<ResultEntity> response = EnglishMessages.in(() -> controller.httpMessageNotReadableException(
                    new HttpMessageNotReadableException("JSON parse error: Unrecognized token 's3cret'",
                            new JsonParseException(null, "Unrecognized token 's3cret'"))));

            assertInvalidArgument(response);
            Assert.assertTrue(describe(response.getBody()),
                    response.getBody().getMessage().endsWith("Request body is missing or is not valid JSON"));
            Assert.assertEquals("exactly one brief line, no stack trace", 1, captured.messages().size());
            Assert.assertTrue(captured.messages().get(0), !captured.messages().get(0).contains("s3cret"));
            Assert.assertTrue("no throwable may be attached", captured.withThrowable().isEmpty());
        } finally {
            captured.detach();
        }
    }

    @Test
    public void unmappedStaticResourceIsA404StyleAnswerNotA500() {
        ResponseEntity<ResultEntity> response = controller.noResourceFoundException(
                new NoResourceFoundException(HttpMethod.GET, "static/nope.js"));

        Assert.assertEquals(HttpStatus.valueOf(ResponseErrorCode.ERROR_PATH_NOT_EXISTS.getHttpStatus()),
                response.getStatusCode());
        ResultEntity body = response.getBody();
        Assert.assertNotNull(body);
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_PATH_NOT_EXISTS.getCode()), body.getCode());
        Assert.assertTrue(describe(body), body.getMessage().contains("GET static/nope.js not exists"));
    }

    // ------------------------------------------------------------------
    // Method-level denials: @RequirePermission / @RequireAdmin
    // ------------------------------------------------------------------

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
    private static AuthorizationDeniedException adminOnlyDenial() {
        SecurityContextHolder.getContext().setAuthentication(user("alice"));
        try {
            new PermissionService().checkAdminCurrent();
            throw new AssertionError("a USER must not pass an admin-only endpoint");
        } catch (AuthorizationDeniedException e) {
            return e;
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static void assertForbidden(ResponseEntity<ResultEntity> response) {
        Assert.assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        ResultEntity body = response.getBody();
        Assert.assertNotNull(body);
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_ACCESS_FORBIDDEN.getCode()), body.getCode());
    }

    /**
     * A missing permission is refused by an advisor around the controller method, so it reaches the
     * advice as Spring Security's AuthorizationDeniedException (an AccessDeniedException). The advice
     * also owns a catch-all for Throwable that answers 500: which handler Spring picks for the denial
     * is the whole difference between a 403 and a 500 for the caller. The answer itself is a row of
     * ExceptionControllerMatrixTest.
     */
    @Test
    public void aPermissionMatrixDenialReachesTheDedicatedHandler() {
        // the judge localizes the detail when it throws: the bundles have to be behind I18nUtils then
        AuthorizationDeniedException denial = EnglishMessages.in(
                () -> matrixDenial(PermissionModule.DATASOURCE, PermissionAction.C, "R"));

        Method chosen = new ExceptionHandlerMethodResolver(ExceptionController.class).resolveMethodByThrowable(denial);

        Assert.assertNotNull(chosen);
        Assert.assertEquals("the dedicated handler, not errorHandler(Throwable)", "accessDeniedException",
                chosen.getName());
    }

    /** {@code @RequireAdmin} is the same path: the dedicated handler, not the catch-all. */
    @Test
    public void anAdminOnlyDenialReachesTheDedicatedHandler() {
        AuthorizationDeniedException denial = EnglishMessages.in(ExceptionControllerTest::adminOnlyDenial);

        Assert.assertEquals("accessDeniedException", new ExceptionHandlerMethodResolver(ExceptionController.class)
                .resolveMethodByThrowable(denial).getName());
    }

    /**
     * Spring Security's own AccessDeniedException, the parent class of the method-security one, takes
     * the same handler — whatever raised it.
     */
    @Test
    public void aPlainAccessDeniedExceptionReachesTheDedicatedHandler() {
        AccessDeniedException denial = new AccessDeniedException("Access is denied");

        Assert.assertEquals("accessDeniedException", new ExceptionHandlerMethodResolver(ExceptionController.class)
                .resolveMethodByThrowable(denial).getName());
    }

    /**
     * The selection is by the type of what was thrown, outermost first: the catch-all keeps an
     * unrelated failure, as it should. (A denial wrapped inside another exception is answered by
     * the type of the wrapper, i.e. as an internal error — which is why the tests above build it
     * the way the advisor throws it, unwrapped.)
     */
    @Test
    public void theCatchAllStillAnswersEverythingThatIsNotADenial() {
        ExceptionHandlerMethodResolver resolver = new ExceptionHandlerMethodResolver(ExceptionController.class);

        Assert.assertEquals("errorHandler",
                resolver.resolveMethodByThrowable(new IllegalStateException("boom")).getName());
        Assert.assertEquals("errorHandler",
                resolver.resolveMethodByThrowable(new RuntimeException("wrapped",
                        new AuthorizationDeniedException("nested"))).getName());
    }

    /** What MVC raises when the body parameter of the export handler violates a constraint. */
    private static HandlerMethodValidationException validationFailure(ObjectError... errors) throws Exception {
        Method handler = SampleRequest.class.getDeclaredMethod("exportAssignments", List.class, String.class, String.class);
        return new HandlerMethodValidationException(MethodValidationResult.create(new SampleRequest(), handler,
                Collections.singletonList(new ParameterValidationResult(new MethodParameter(handler, 0), null,
                        List.of(errors)))));
    }

    private static void assertInvalidArgument(ResponseEntity<ResultEntity> response) {
        Assert.assertEquals(HttpStatus.valueOf(ResponseErrorCode.ERROR_INVALID_ARGUMENT.getHttpStatus()),
                response.getStatusCode());
        ResultEntity body = response.getBody();
        Assert.assertNotNull(body);
        Assert.assertEquals(Integer.valueOf(ResponseErrorCode.ERROR_INVALID_ARGUMENT.getCode()), body.getCode());
    }

    /** Status mapping off: every one of these still answers HTTP 200 with its own business code in the body. */
    private static void assertBodyCode(int expectedCode, ResponseEntity<ResultEntity> response) {
        Assert.assertEquals(HttpStatus.OK, response.getStatusCode());
        Assert.assertNotNull(response.getBody());
        Assert.assertEquals(Integer.valueOf(expectedCode), response.getBody().getCode());
    }

    private static MethodParameter methodParameter() {
        try {
            // a realistic handler signature: (String name) argument
            Method method = SampleRequest.class.getDeclaredMethod("sampleHandler", String.class);
            return new MethodParameter(method, 0);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unused")
    private static class SampleRequest {
        @NotBlank(message = "name不能为空")
        private final String name = null;

        void sampleHandler(String name) {
        }

        /** The export signature of ApiAssignmentController, where @NotEmpty sits on the body. */
        void exportAssignments(List<Long> ids, String note, String label) {
        }
    }

    private static BuilderException parseFailure(String sql) {
        try {
            new XmlSqlTemplate(sql);
        } catch (BuilderException e) {
            return e;
        }
        throw new AssertionError("expected the template to fail: " + sql);
    }

    private static String describe(ResultEntity body) {
        return "message was: " + body.getMessage();
    }
}