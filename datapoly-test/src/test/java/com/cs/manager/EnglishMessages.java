// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager;

import com.cs.common.util.I18nUtils;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.lang.reflect.Field;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Runs a block with the real message bundles behind {@code I18nUtils}, in English, and puts back
 * whatever was cached afterwards. Without a container every lookup degrades to the key itself,
 * which is what the other tests rely on, so the swap is always undone.
 */
public final class EnglishMessages {

    private EnglishMessages() {
    }

    public static <T> T in(Supplier<T> block) {
        Field sourceField;
        try {
            sourceField = I18nUtils.class.getDeclaredField("messageSource");
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
        sourceField.setAccessible(true);
        Object previous;
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("i18n/messages");
        source.setDefaultEncoding("UTF-8");
        try {
            previous = sourceField.get(null);
            sourceField.set(null, source);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        LocaleContextHolder.setLocale(Locale.US);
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

    public static void run(Runnable block) {
        in(() -> {
            block.run();
            return null;
        });
    }
}
