// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.datatask.DataTaskEnumFetchResult;
import com.cs.common.datatask.DataTaskEnumFetchRequest;
import com.cs.common.datatask.DataTaskEnumValueProvider;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import com.cs.manager.EnglishMessages;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Which provider serves one request. Two extensions claiming the same request used to be settled by
 * registration order without a word; it is an error now, the way the client-auth registry refuses an
 * ambiguous credential.
 */
public class DataTaskEnumValueProviderRegistryTest {

    private static class Stub implements DataTaskEnumValueProvider {
        private final String type;
        private final boolean supports;
        private final RuntimeException failure;
        int asked;

        Stub(String type, boolean supports) {
            this(type, supports, null);
        }

        Stub(String type, boolean supports, RuntimeException failure) {
            this.type = type;
            this.supports = supports;
            this.failure = failure;
        }

        @Override
        public String type() {
            return type;
        }

        @Override
        public boolean supports(DataTaskEnumFetchRequest request) {
            asked++;
            if (null != failure) {
                throw failure;
            }
            return supports;
        }

        @Override
        public DataTaskEnumFetchResult fetch(DataTaskEnumFetchRequest request) {
            return DataTaskEnumFetchResult.builder().values(Collections.emptyList()).build();
        }
    }

    private static DataTaskEnumFetchRequest request() {
        return DataTaskEnumFetchRequest.builder()
                .datasourceId(7L)
                .paramName("dt")
                .definitionSql("select dt from t")
                .build();
    }

    private static DataTaskEnumValueProviderRegistry registry(DataTaskEnumValueProvider... providers) {
        return new DataTaskEnumValueProviderRegistry(Arrays.asList(providers));
    }

    @Test
    public void exactlyOneSupportingProviderIsChosen() {
        Stub builtIn = new Stub(DataTaskEnumValueProvider.DEFAULT_TYPE, true);
        DataTaskEnumValueProviderRegistry registry = registry(builtIn, new Stub("remote", false),
                new Stub("metadata", true));

        Assert.assertEquals("metadata", registry.resolve(request()).type());
    }

    @Test
    public void noSupporterFallsBackToTheBuiltInProvider() {
        Stub builtIn = new Stub(DataTaskEnumValueProvider.DEFAULT_TYPE, true);
        DataTaskEnumValueProviderRegistry registry = registry(new Stub("remote", false), builtIn);

        Assert.assertSame(builtIn, registry.resolve(request()));
    }

    @Test
    public void twoSupportersAreRefusedWhateverTheRegistrationOrder() {
        for (List<Stub> order : Arrays.asList(
                Arrays.asList(new Stub("remote", true), new Stub("metadata", true)),
                Arrays.asList(new Stub("metadata", true), new Stub("remote", true)))) {
            DataTaskEnumValueProviderRegistry registry = registry(order.get(0), order.get(1),
                    new Stub(DataTaskEnumValueProvider.DEFAULT_TYPE, true));
            try {
                registry.resolve(request());
                Assert.fail("expected the ambiguity to be refused, order: " + order);
            } catch (CommonException e) {
                // a deployment problem, not an argument of the request: it is reported as one
                Assert.assertEquals(ResponseErrorCode.ERROR_INTERNAL_ERROR, e.getCode());
            }
        }
    }

    @Test
    public void theRefusalNamesEverySupporterAndTheRequest() {
        final Stub first = new Stub("remote", true);
        final Stub second = new Stub("metadata", true);
        DataTaskEnumValueProviderRegistry registry = registry(first, second);

        EnglishMessages.run(() -> {
            try {
                registry.resolve(request());
                Assert.fail("expected the ambiguity to be refused");
            } catch (CommonException e) {
                Assert.assertEquals("enum value providers are ambiguous: " + Stub.class.getName()
                                + ", " + Stub.class.getName() + " all claim parameter dt of datasource 7,"
                                + " keep exactly one",
                        e.getMessage());
            }
        });
    }

    @Test
    public void everySupporterIsNamedWhenThereAreMoreThanTwo() {
        Stub first = new Stub("a", true);
        Stub second = new Stub("b", true);
        Stub third = new Stub("c", true);

        EnglishMessages.run(() -> {
            try {
                registry(first, second, third).resolve(request());
                Assert.fail("expected the ambiguity to be refused");
            } catch (CommonException e) {
                String message = String.valueOf(e.getMessage());
                // the three stubs share one class: the list must carry the class once per supporter
                int named = 0;
                for (int at = message.indexOf(Stub.class.getName()); at >= 0;
                     at = message.indexOf(Stub.class.getName(), at + 1)) {
                    named++;
                }
                Assert.assertEquals("message: " + message, 3, named);
            }
        });
    }

    @Test
    public void aProviderFailingInSupportsIsSkippedNotFatal() {
        Stub broken = new Stub("broken", true, new IllegalStateException("provider down"));
        Stub healthy = new Stub("remote", true);
        DataTaskEnumValueProviderRegistry registry = registry(broken, healthy);

        Assert.assertSame("a provider that cannot answer does not make the request ambiguous",
                healthy, registry.resolve(request()));

        Stub builtIn = new Stub(DataTaskEnumValueProvider.DEFAULT_TYPE, true);
        Assert.assertSame("nor does it hide the fact that nobody else wants the request",
                builtIn, registry(broken, builtIn).resolve(request()));
    }

    @Test
    public void theBuiltInProviderIsNeverAskedToClaimAnything() {
        // its supports() answers false: the built-in provider must be the fallback regardless
        Stub builtIn = new Stub(DataTaskEnumValueProvider.DEFAULT_TYPE, false);
        Stub remote = new Stub("remote", true);

        Assert.assertEquals("remote", registry(builtIn, remote).resolve(request()).type());
        Assert.assertSame(builtIn, registry(builtIn, new Stub("other", false)).resolve(request()));
        Assert.assertEquals("the built-in provider is the fallback, it is never asked to claim", 0, builtIn.asked);
    }

    @Test
    public void aProviderWithoutATypeIsIgnored() {
        List<DataTaskEnumValueProvider> providers = new ArrayList<>();
        providers.add(new Stub(" ", true));
        Stub builtIn = new Stub(DataTaskEnumValueProvider.DEFAULT_TYPE, true);
        providers.add(builtIn);

        Assert.assertSame(builtIn, new DataTaskEnumValueProviderRegistry(providers).resolve(request()));
    }
}
