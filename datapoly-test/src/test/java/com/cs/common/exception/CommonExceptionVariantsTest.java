// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.exception;

import com.cs.common.util.BundleMessages;
import com.cs.common.util.I18nUtils;
import org.junit.Test;

import java.util.Locale;

import static org.junit.Assert.*;

/**
 * Constructor coverage for the exception family: message/cause wiring must survive
 * (they are what the global handler reports), with the code attached verbatim.
 */
public class CommonExceptionVariantsTest {

    @Test
    public void testVarargsConstructorKeepsCodeAndResolvedMessage() {
        // without a Spring container the i18n lookup degrades to the key itself
        CommonException exception = new CommonException(ResponseErrorCode.ERROR_INVALID_ARGUMENT,
                "sql.template.invalid", "detail");
        assertSame(ResponseErrorCode.ERROR_INVALID_ARGUMENT, exception.getCode());
        assertEquals("sql.template.invalid", exception.getMessage());
    }

    @Test
    public void testCauseConstructorKeepsCodeAndCause() {
        IllegalStateException cause = new IllegalStateException("boom");
        CommonException exception = new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR, cause);
        assertSame(ResponseErrorCode.ERROR_INTERNAL_ERROR, exception.getCode());
        assertSame(cause, exception.getCause());
        assertEquals(cause.toString(), exception.getMessage());
    }

    @Test
    public void testPlainMessageConstructor() {
        CommonException exception = new CommonException(ResponseErrorCode.ERROR_INTERNAL_ERROR, "plain.msg");
        assertSame(ResponseErrorCode.ERROR_INTERNAL_ERROR, exception.getCode());
        assertEquals("plain.msg", exception.getMessage());
    }

    @Test
    public void testUnPermissionExceptionCarriesMessageAndCause() {
        IllegalStateException cause = new IllegalStateException("nope");
        assertEquals("forbidden", new UnPermissionException("forbidden").getMessage());
        UnPermissionException withCause = new UnPermissionException("forbidden", cause);
        assertEquals("forbidden", withCause.getMessage());
        assertSame(cause, withCause.getCause());
    }

    @Test
    public void testUnAuthorizedExceptionCarriesMessageAndCause() {
        IllegalStateException cause = new IllegalStateException("expired");
        assertEquals("unauthorized", new UnAuthorizedException("unauthorized").getMessage());
        UnAuthorizedException withCause = new UnAuthorizedException("unauthorized", cause);
        assertEquals("unauthorized", withCause.getMessage());
        assertSame(cause, withCause.getCause());
    }

    // ------------------------------------------------------------------
    // The (code, key, args) constructor with the real bundles behind I18nUtils
    // ------------------------------------------------------------------

    private static final ResponseErrorCode CODE = ResponseErrorCode.ERROR_RESOURCE_NOT_EXISTS;

    /** The exception built in {@code locale}, with the real bundles behind the lookup. */
    private static CommonException exception(Locale locale, String key, Object... args) {
        return BundleMessages.in(locale, () -> new CommonException(CODE, key, args));
    }

    /**
     * The (code, key, args) constructor is how a business error names a thing: its arguments fill the
     * placeholders of the bundled text, in the language of the caller's session. The same call has to
     * read correctly out of every bundle — a placeholder left unfilled here is shown to the user.
     */
    @Test
    public void argumentsFillThePlaceholdersOfTheResolvedMessageInEveryBundle() {
        CommonException en = exception(Locale.US, "api.response.format.invalid", "TIMESTAMP", "abc");
        assertSame(CODE, en.getCode());
        assertEquals("Invalid response format for TIMESTAMP: [abc]", en.getMessage());

        assertEquals("Invalid response format for TIMESTAMP: [abc]",
                exception(Locale.ENGLISH, "api.response.format.invalid", "TIMESTAMP", "abc").getMessage());
        assertEquals("响应格式配置无效 TIMESTAMP：[abc]",
                exception(Locale.SIMPLIFIED_CHINESE, "api.response.format.invalid", "TIMESTAMP", "abc").getMessage());
        // a session in a language without a bundle of its own reads the default bundle
        assertEquals("Invalid response format for TIMESTAMP: [abc]",
                exception(Locale.JAPAN, "api.response.format.invalid", "TIMESTAMP", "abc").getMessage());

        // one placeholder, and an argument that is not a String
        assertEquals("datasource[id=42] not exist!",
                exception(Locale.US, "common.datasource.not.found", 42L).getMessage());
        assertEquals("数据源[id=42]不存在!",
                exception(Locale.SIMPLIFIED_CHINESE, "common.datasource.not.found", 42L).getMessage());
    }

    /**
     * The constructor cannot fall into the overload trap of I18nUtils — a bare String binds to the
     * defaultMessage there and {0} never fills: it always hands an Object[] down. Shown next to the
     * bare I18nUtils call, which leaves the placeholder.
     */
    @Test
    public void theVarargsConstructorIsSafeAgainstTheBareStringOverloadTrap() {
        BundleMessages.in(Locale.US, () -> {
            assertEquals("No Permission to access: {0}",
                    I18nUtils.getMessage("auth.no.permission", "API_GROUP/C"));
            return null;
        });
        assertEquals("No Permission to access: API_GROUP/C",
                exception(Locale.US, "auth.no.permission", "API_GROUP/C").getMessage());
        assertEquals("无权访问: API_GROUP/C",
                exception(Locale.SIMPLIFIED_CHINESE, "auth.no.permission", "API_GROUP/C").getMessage());
    }

    /**
     * A null argument has two shapes. Inside the argument array it is formatted as "null" — the
     * message still reads. A bare null is not "one null argument": it is the whole argument list,
     * nothing is formatted and the placeholder stays in the text. A caller that hands over a value
     * which may be null has to put it into an explicit array.
     */
    @Test
    public void aNullArgumentIsFormattedAsNullButABareNullLeavesThePlaceholder() {
        assertEquals("datasource[id=null] not exist!",
                exception(Locale.US, "common.datasource.not.found", (Object) null).getMessage());
        assertEquals("datasource[id={0}] not exist!",
                exception(Locale.US, "common.datasource.not.found", null).getMessage());
    }

    /** An unknown key answers the key itself: a name to search for, not a lookup failure. */
    @Test
    public void anUnknownKeyAnswersTheKeyItself() {
        CommonException exception = exception(Locale.SIMPLIFIED_CHINESE, "no.such.key", "x");
        assertSame(CODE, exception.getCode());
        assertEquals("no.such.key", exception.getMessage());
    }

    /**
     * The two-argument constructor looks its text up as a key: one that exists is translated, any
     * other text is echoed as it is. The echo is what the request path relies on — callers hand
     * over text they translated themselves (the executor's invalid-argument list, the filter's
     * denials), and it has to arrive unchanged, placeholders filled and all.
     */
    @Test
    public void thePlainMessageConstructorTranslatesAKeyAndEchoesAnyOtherText() {
        CommonException keyed = BundleMessages.in(Locale.US,
                () -> new CommonException(CODE, "auth.admin.only"));
        assertSame(CODE, keyed.getCode());
        assertEquals("Only an administrator may perform this action", keyed.getMessage());

        CommonException echoed = BundleMessages.in(Locale.SIMPLIFIED_CHINESE,
                () -> new CommonException(CODE, "无权访问: API_GROUP/C"));
        assertEquals("无权访问: API_GROUP/C", echoed.getMessage());

        // not a key either: the braces are not touched, this constructor does not format
        CommonException raw = BundleMessages.in(Locale.US,
                () -> new CommonException(CODE, "No Permission to access: {0}"));
        assertEquals("No Permission to access: {0}", raw.getMessage());
    }
}
