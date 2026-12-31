// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.Locale;

/**
 * Guards the {0} placeholder contract of message keys the permission system reports to users.
 * The companion trap this pins down: {@code I18nUtils.getMessage(key, stringArg)} binds to the
 * more specific {@code (key, defaultMessage, args)} overload, leaving {0} unfilled — callers
 * passing a formatted argument must pass an explicit {@code Object[]} (see PermissionService).
 */
public class I18nMessageFormatTest {

    @Test
    public void enUsPlaceholderFillsWithExplicitArgs() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("i18n/messages");
        source.setDefaultEncoding("UTF-8");
        String us = source.getMessage("auth.no.permission", new Object[]{"API_GROUP/C"}, Locale.US);
        Assert.assertEquals("No Permission to access: API_GROUP/C", us);
    }

    /**
     * Keys added with the round of fixes for the locked login, the access-log time filter, the response
     * format validation, the alarm test button, the self-service password length, the paging guard and
     * the client expiry: every one of them must exist in both the English and the Chinese bundle,
     * and the ones taking arguments must really fill them.
     */
    @Test
    public void newKeysResolveInBothLocalesWithTheirPlaceholdersFilled() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("i18n/messages");
        source.setDefaultEncoding("UTF-8");
        Locale[] locales = {Locale.US, Locale.SIMPLIFIED_CHINESE};

        String[] argless = {"client.expire.time.invalid", "api.page.out.of.range", "user.password.length.invalid"};
        for (String key : argless) {
            for (Locale locale : locales) {
                String message = source.getMessage(key, null, locale);
                Assert.assertNotNull(key + " must exist for " + locale, message);
                Assert.assertFalse(key + " must be translated for " + locale, key.equals(message));
            }
        }

        Assert.assertEquals("Alarm webhook answered HTTP 503",
                source.getMessage("alarm.test.failed", new Object[]{503}, Locale.US));
        Assert.assertEquals("Invalid time, expected yyyy-MM-dd HH:mm:ss: [2026-11-01]",
                source.getMessage("common.time.format.invalid", new Object[]{"2026-11-01"}, Locale.US));
        Assert.assertEquals("Invalid response format for TIMESTAMP: [abc]",
                source.getMessage("api.response.format.invalid", new Object[]{"TIMESTAMP", "abc"}, Locale.US));
        for (Locale locale : locales) {
            Assert.assertTrue(source.getMessage("alarm.test.failed", new Object[]{503}, locale).contains("503"));
            Assert.assertTrue(source.getMessage("common.time.format.invalid", new Object[]{"x"}, locale).contains("x"));
            String format = source.getMessage("api.response.format.invalid", new Object[]{"TIMESTAMP", "abc"}, locale);
            Assert.assertTrue(format, format.contains("TIMESTAMP") && format.contains("abc") && !format.contains("{1}"));
        }
    }

    /**
     * Keys of the framework-level client errors (unreadable body, missing or unconvertible
     * parameter) and the MCP client rename: present in both bundles, placeholders really filled,
     * and the rename text speaking of an MCP client rather than of a module.
     */
    @Test
    public void requestErrorAndMcpClientKeysResolveInBothLocales() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("i18n/messages");
        source.setDefaultEncoding("UTF-8");
        Locale zh = Locale.SIMPLIFIED_CHINESE;

        Assert.assertEquals("Request body is missing or is not valid JSON",
                source.getMessage("common.request.body.unreadable", null, Locale.US));
        Assert.assertEquals("Missing required request parameter: id",
                source.getMessage("common.request.param.missing", new Object[]{"id"}, Locale.US));
        Assert.assertEquals("Request parameter [id] has an invalid value, expected type [Long]",
                source.getMessage("common.request.param.type.mismatch", new Object[]{"id", "Long"}, Locale.US));
        Assert.assertEquals("MCP client name already exists",
                source.getMessage("mcp.client.name.exists", null, Locale.US));
        Assert.assertEquals("tool name already exists", source.getMessage("mcp.tool.name.exists", null, Locale.US));

        Assert.assertEquals("MCP 客户端名称已存在", source.getMessage("mcp.client.name.exists", null, zh));
        Assert.assertFalse("the client rename must not be blamed on a module",
                source.getMessage("mcp.client.name.exists", null, zh).contains("模块"));
        String missing = source.getMessage("common.request.param.missing", new Object[]{"id"}, zh);
        Assert.assertTrue(missing, missing.contains("id") && !missing.contains("{0}"));
        String mismatch = source.getMessage("common.request.param.type.mismatch", new Object[]{"id", "Long"}, zh);
        Assert.assertTrue(mismatch, mismatch.contains("id") && mismatch.contains("Long") && !mismatch.contains("{1}"));
        Assert.assertEquals("请求体缺失或不是合法的 JSON",
                source.getMessage("common.request.body.unreadable", null, zh));
    }

    @Test
    public void zhPlaceholderFillsWithExplicitArgs() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("i18n/messages");
        source.setDefaultEncoding("UTF-8");
        String zh = source.getMessage("auth.no.permission", new Object[]{"数据源/C"}, Locale.SIMPLIFIED_CHINESE);
        Assert.assertTrue(zh, zh.contains("数据源/C") && !zh.contains("{0}"));
    }
    // ------------------------------------------------------------------
    // The {0} fill-in through I18nUtils itself, with the real bundles behind it
    // ------------------------------------------------------------------

    /** What I18nUtils answers for {@code key} in {@code locale} for an explicit argument array. */
    private static String message(Locale locale, String key, Object[] args) {
        return BundleMessages.in(locale, () -> I18nUtils.getMessage(key, args));
    }

    /**
     * The trap this class is named for, at the entry point every caller uses. Java picks the most
     * specific overload that fits: a bare String is the {@code defaultMessage} of
     * {@code getMessage(key, defaultMessage, args)}, the argument list stays empty, and the caller is
     * shown "{0}" — the text of a denial, an alarm or an error with the one thing it had to say
     * missing. The call that was meant hands over an explicit array.
     */
    @Test
    public void aBareStringArgumentBindsToTheDefaultMessageAndLeavesThePlaceholderUnfilled() {
        BundleMessages.in(Locale.US, () -> {
            // wrong: one String argument, taken as the default message
            Assert.assertEquals("No Permission to access: {0}",
                    I18nUtils.getMessage("auth.no.permission", "API_GROUP/C"));
            // right: the argument inside an explicit array
            Assert.assertEquals("No Permission to access: API_GROUP/C",
                    I18nUtils.getMessage("auth.no.permission", new Object[]{"API_GROUP/C"}));

            // several bare Strings land the same way, shifted by one: the first is the default
            // message, the others are the arguments — {0} gets "abc", {1} nothing
            Assert.assertEquals("Invalid response format for abc: [{1}]",
                    I18nUtils.getMessage("api.response.format.invalid", "TIMESTAMP", "abc"));
            Assert.assertEquals("Invalid response format for TIMESTAMP: [abc]",
                    I18nUtils.getMessage("api.response.format.invalid", new Object[]{"TIMESTAMP", "abc"}));
            return null;
        });
    }

    /** Both placeholders, in the bundle of the caller's language — and the default bundle's for anyone else. */
    @Test
    public void argumentsFillEveryPlaceholderInTheBundleThatAnswers() {
        Object[] args = {"TIMESTAMP", "abc"};
        Assert.assertEquals("Invalid response format for TIMESTAMP: [abc]",
                message(Locale.US, "api.response.format.invalid", args));
        Assert.assertEquals("Invalid response format for TIMESTAMP: [abc]",
                message(Locale.ENGLISH, "api.response.format.invalid", args));
        Assert.assertEquals("响应格式配置无效 TIMESTAMP：[abc]",
                message(Locale.SIMPLIFIED_CHINESE, "api.response.format.invalid", args));
        // a locale without a bundle of its own falls back to the default bundle
        Assert.assertEquals("Invalid response format for TIMESTAMP: [abc]",
                message(Locale.JAPAN, "api.response.format.invalid", args));

        // the other two-argument key, and numbers
        Assert.assertEquals("Request parameter [id] has an invalid value, expected type [Long]",
                message(Locale.US, "common.request.param.type.mismatch", new Object[]{"id", "Long"}));
        // a number argument, and the same placeholder translated
        Assert.assertEquals("Alarm webhook answered HTTP 503",
                message(Locale.US, "alarm.test.failed", new Object[]{503}));
        Assert.assertEquals("告警 Webhook 返回 HTTP 503",
                message(Locale.SIMPLIFIED_CHINESE, "alarm.test.failed", new Object[]{503}));
    }

    /**
     * An unknown key is not an error on the request path: the key itself answers, so that the log
     * line and the answer still name it (its arguments are dropped with it). Given a default
     * message, that default answers instead.
     */
    @Test
    public void anUnknownKeyAnswersTheKeyItselfOrTheDefaultMessage() {
        BundleMessages.in(Locale.SIMPLIFIED_CHINESE, () -> {
            Assert.assertEquals("no.such.key", I18nUtils.getMessage("no.such.key", new Object[]{"x"}));
            Assert.assertEquals("no.such.key",
                    I18nUtils.getMessage("no.such.key", Locale.US, new Object[]{"x"}));
            Assert.assertEquals("fallback",
                    I18nUtils.getMessage("no.such.key", "fallback", new Object[]{"x"}));
            return null;
        });
    }

    /**
     * A null argument is not skipped: inside the argument array it is formatted as "null", and the
     * sentence still reads. A null argument list is something else — nothing is formatted at all
     * and the placeholders stay in the text.
     */
    @Test
    public void aNullArgumentIsFormattedAsNullWhileANullArgumentListLeavesThePlaceholders() {
        Assert.assertEquals("datasource[id=null] not exist!",
                message(Locale.US, "common.datasource.not.found", new Object[]{null}));
        Assert.assertEquals("No Permission to access: {0}",
                message(Locale.US, "auth.no.permission", null));
    }
}
