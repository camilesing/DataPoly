// Use of this source code is governed by a BSD-style license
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
}
