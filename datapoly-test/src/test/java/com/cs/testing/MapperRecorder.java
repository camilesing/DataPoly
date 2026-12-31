// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.testing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Queue;

/**
 * Hand-written fake of a MyBatis mapper interface: a proxy that records the arguments of every call
 * per method name and answers from per-method stub queues, each stub serving one call. A stub that is
 * a {@link RuntimeException} is thrown; a method without stubs (or with its queue exhausted) answers
 * its return type's default.
 */
public final class MapperRecorder {

    private final Map<String, List<Object[]>> calls = new LinkedHashMap<>();
    private final Map<String, Queue<Object>> stubs = new HashMap<>();

    /** The fake of {@code type}: every mapper method call on it goes through this recorder. */
    public <M> M create(Class<M> type) {
        return StubMappers.answering(type, (method, args) -> {
            calls.computeIfAbsent(method, k -> new ArrayList<>()).add(args);
            Queue<Object> queue = stubs.get(method);
            return null == queue ? null : queue.poll();
        });
    }

    /** Queues {@code results} as the answers of the next calls of {@code method}, one per call. */
    public void stub(String method, Object... results) {
        Queue<Object> queue = stubs.computeIfAbsent(method, k -> new LinkedList<>());
        for (Object result : results) {
            queue.add(result);
        }
    }

    /** How many times {@code method} was called. */
    public int count(String method) {
        return calls(method).size();
    }

    /** The arguments of the first call of {@code method}. */
    public Object[] argsOf(String method) {
        return calls(method).get(0);
    }

    /** The arguments of the most recent call of {@code method}. */
    public Object[] lastArgsOf(String method) {
        List<Object[]> invocations = calls(method);
        return invocations.get(invocations.size() - 1);
    }

    /** The arguments of every call of {@code method}, in call order; empty when it was never called. */
    public List<Object[]> calls(String method) {
        return calls.getOrDefault(method, Collections.emptyList());
    }
}
