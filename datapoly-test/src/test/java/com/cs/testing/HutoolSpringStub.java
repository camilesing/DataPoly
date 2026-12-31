// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing;

import cn.hutool.extra.spring.SpringUtil;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.env.Environment;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The one way tests without a Spring container populate hutool's {@code SpringUtil}: its registry is a
 * static field, so production code calling {@code SpringUtil.getBean(...)} finds its collaborators
 * through whatever a test puts there. The stub is a bean factory that serves the given beans by type;
 * the {@link Registration} it is installed through puts the previous registry value back on
 * {@code close()}, so a test class no longer wipes the factory another one installed, and no longer
 * passes only because some earlier class happened to leave one behind.
 */
public final class HutoolSpringStub {

    private HutoolSpringStub() {
    }

    /**
     * An {@link Environment} whose {@code getProperty} answers from {@code properties}, read live so a
     * test may change the map midway: an absent key gives {@code null}, or the default handed to the
     * two-argument lookup. Every other method answers like an empty container.
     */
    public static Environment environment(Map<String, String> properties) {
        return (Environment) Proxy.newProxyInstance(HutoolSpringStub.class.getClassLoader(),
                new Class<?>[]{Environment.class}, (proxy, method, args) -> {
                    if ("getProperty".equals(method.getName()) && null != args && args.length >= 1) {
                        String value = properties.get(String.valueOf(args[0]));
                        if (null != value) {
                            return value;
                        }
                        return args.length > 1 ? args[1] : null;
                    }
                    return objectMethod(proxy, method, args, "stubEnvironment");
                });
    }

    /**
     * Installs a bean factory serving {@code beans}: {@code getBean(Class)} returns the first bean the
     * requested type is an instance of (null when none is), {@code getBeansOfType} the matching ones.
     * Closing the registration puts the previous registry value back.
     */
    public static Registration install(Object... beans) {
        AtomicInteger lookups = new AtomicInteger();
        return new Registration(putRegistry(beanFactory(beans, lookups)), lookups);
    }

    /** Installs "no container": {@code SpringUtil} behaves as if nothing had ever been registered. */
    public static Registration installNone() {
        return installBeanFactory(null);
    }

    /**
     * Puts a hand-built bean factory (a proxy with logic of its own) into the registry; the registration
     * puts the previous value back on close, the same way {@link #install} does.
     */
    public static Registration installBeanFactory(Object beanFactory) {
        return new Registration(putRegistry(beanFactory), new AtomicInteger());
    }

    private static AutoCloseable putRegistry(Object beanFactory) {
        return ReflectionTestSupport.setStatic(SpringUtil.class, "beanFactory", beanFactory);
    }

    /** What an installation hands back: how many lookups a stub answered, and the way to undo it. */
    public static final class Registration implements AutoCloseable {
        private final AutoCloseable restore;
        private final AtomicInteger lookups;

        Registration(AutoCloseable restore, AtomicInteger lookups) {
            this.restore = restore;
            this.lookups = lookups;
        }

        /**
         * How many {@code getBean} calls a stub installed through {@link #install} has answered so far;
         * a hand-built factory installed through {@link #installBeanFactory} is not counted.
         */
        public int lookups() {
            return lookups.get();
        }

        /** Puts the registry value that was there before the installation back. */
        @Override
        public void close() {
            try {
                restore.close();
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException("failed restoring the SpringUtil registry", e);
            }
        }
    }

    private static Object beanFactory(Object[] beans, AtomicInteger lookups) {
        return Proxy.newProxyInstance(HutoolSpringStub.class.getClassLoader(),
                new Class<?>[]{ConfigurableListableBeanFactory.class}, (proxy, method, args) -> {
                    String name = method.getName();
                    if ("getBean".equals(name) && null != args && 1 == args.length && args[0] instanceof Class) {
                        lookups.incrementAndGet();
                        for (Object bean : beans) {
                            if (((Class<?>) args[0]).isInstance(bean)) {
                                return bean;
                            }
                        }
                        return null;
                    }
                    if ("getBeansOfType".equals(name) && null != args && args.length >= 1 && args[0] instanceof Class) {
                        Map<String, Object> found = new LinkedHashMap<>();
                        for (Object bean : beans) {
                            if (((Class<?>) args[0]).isInstance(bean)) {
                                found.put(bean.getClass().getName(), bean);
                            }
                        }
                        return found;
                    }
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(name)) {
                        return proxy == args[0];
                    }
                    if ("toString".equals(name)) {
                        return "stubBeanFactory";
                    }
                    // a primitive return type cannot carry null: answer the type's default like an empty container would
                    Class<?> returnType = method.getReturnType();
                    if (returnType == boolean.class) {
                        return false;
                    }
                    if (returnType == int.class) {
                        return 0;
                    }
                    return null;
                });
    }

    private static Object objectMethod(Object proxy, java.lang.reflect.Method method, Object[] args, String name) {
        switch (method.getName()) {
            case "hashCode":
                return System.identityHashCode(proxy);
            case "equals":
                return proxy == args[0];
            case "toString":
                return name;
            default:
                return null;
        }
    }
}
