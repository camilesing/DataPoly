// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.lang.reflect.Field;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Runs a block with the real message bundles behind {@code I18nUtils}, in a given locale, and puts
 * back whatever was cached afterwards (the swap {@code EnglishMessages} does, for any locale).
 * Without a container every lookup degrades to the key itself, which is what the other tests rely
 * on, so the swap is always undone.
 *
 * <p>The JVM's default locale is taken out of the lookup on purpose: with it in play, a locale that
 * has no bundle of its own answers in whatever language the machine running the tests speaks.
 */
public final class BundleMessages {

    private BundleMessages() {
    }

    public static <T> T in(Locale locale, Supplier<T> block) {
        Field sourceField;
        try {
            sourceField = I18nUtils.class.getDeclaredField("messageSource");
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
        sourceField.setAccessible(true);
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("i18n/messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        Object previous;
        try {
            previous = sourceField.get(null);
            sourceField.set(null, source);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        LocaleContextHolder.setLocale(locale);
        try {
            return block.get();
        } finally {
            try {
                sourceField.set(null, previous);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
            LocaleContextHolder.resetLocaleContext();
        }
    }
}
