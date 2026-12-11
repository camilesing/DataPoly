// Use of this source code is governed by a BSD-style license
package com.cs.common.util;

import cn.hutool.extra.spring.SpringUtil;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.MessageSource;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class I18nUtilsTest {

    /** SpringUtil's bean factory and the cached resolver are JVM-wide: what a test found here goes back afterwards. */
    private Object previousBeanFactory;
    private Object previousMessageSource;

    @Before
    public void isolateGlobals() throws Exception {
        previousBeanFactory = springUtilBeanFactory();
        previousMessageSource = cachedMessageSource();
        // every test starts from "no container", whatever another class may have left behind
        setSpringUtilBeanFactory(null);
        setCachedMessageSource(null);
    }

    @After
    public void restoreGlobals() throws Exception {
        // back to what it was — nulling here used to wipe the factory a test's own finally had
        // just restored, i.e. whatever another test class had installed
        setSpringUtilBeanFactory(previousBeanFactory);
        setCachedMessageSource(previousMessageSource);
    }

    private static Field staticField(Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Object springUtilBeanFactory() throws Exception {
        return staticField(SpringUtil.class, "beanFactory").get(null);
    }

    private static void setSpringUtilBeanFactory(Object value) throws Exception {
        staticField(SpringUtil.class, "beanFactory").set(null, value);
    }

    private static Object cachedMessageSource() throws Exception {
        return staticField(I18nUtils.class, "messageSource").get(null);
    }

    private static void setCachedMessageSource(Object value) throws Exception {
        staticField(I18nUtils.class, "messageSource").set(null, value);
    }

    /**
     * Without a Spring container the resolver stays null, the lookup path fails and
     * every getMessage variant must degrade gracefully to its fallback.
     */
    @Test
    public void testMessagesFallBackWithoutSpringContext() {
        assertEquals("some.missing.key", I18nUtils.getMessage("some.missing.key"));
        assertEquals("default msg", I18nUtils.getMessage("some.missing.key", "default msg"));
        assertEquals("some.missing.key", I18nUtils.getMessage("some.missing.key", Locale.ENGLISH));
    }

    /**
     * With a MessageSource resolvable through SpringUtil the lookups go through it, and the
     * resolver is cached after the first successful lookup: the bean is asked for exactly once.
     */
    @Test
    public void testMessagesResolveThroughSpringMessageSourceAndCacheIt() throws Exception {
        AtomicInteger beanLookups = new AtomicInteger();
        MessageSource source = (MessageSource) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{MessageSource.class},
                (proxy, method, args) -> {
                    if ("getMessage".equals(method.getName()) && null != args && args.length > 0) {
                        return "translated:" + args[0];
                    }
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    if ("toString".equals(method.getName())) {
                        return "stubMessageSource";
                    }
                    return null;
                });
        Object beanFactory = Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ConfigurableListableBeanFactory.class},
                (proxy, method, args) -> {
                    if ("getBean".equals(method.getName()) && null != args && 1 == args.length
                            && args[0] instanceof Class) {
                        beanLookups.incrementAndGet();
                        return source;
                    }
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    if ("toString".equals(method.getName())) {
                        return "stubBeanFactory";
                    }
                    return null;
                });
        setSpringUtilBeanFactory(beanFactory);

        // the first call resolves the bean, every later one must serve from the cached field
        assertEquals("translated:known.key", I18nUtils.getMessage("known.key"));
        assertEquals("the first lookup asks the bean factory", 1, beanLookups.get());
        assertEquals("translated:known.key", I18nUtils.getMessage("known.key"));
        assertEquals("translated:known.key", I18nUtils.getMessage("known.key", "ignored default"));
        assertEquals("translated:known.key", I18nUtils.getMessage("known.key", Locale.ENGLISH, "arg"));
        assertEquals("the resolver is cached: one bean lookup however many lookups follow",
                1, beanLookups.get());
        assertSame("the cached resolver is the bean that was resolved", source, cachedMessageSource());
    }
}
