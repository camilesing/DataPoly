// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec;

import com.cs.common.dto.ResultEntity;
import com.cs.common.enums.ExecuteEngineEnum;
import com.cs.common.enums.NamingStrategyEnum;
import com.cs.core.exec.engine.ApiExecutorEngine;
import com.cs.core.exec.module.ScriptResponseOverride;
import com.cs.persistence.entity.ApiContextEntity;
import org.apache.commons.lang3.StringUtils;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * The post script of a SQL / GraphQL API (F4): the one place its semantics live. The online path
 * ({@link ApiExecuteService}) and the debug path both hand a prepared script engine to {@link #run}, so a
 * post script answers the same way in the drawer as it does through the gateway.
 *
 * <p>The engine's answer is bound as {@code result}: a script variable beside the request parameters, not a
 * request parameter, so {@code req} never sees it and a request parameter of that name stays what the request
 * sent. The body's non-null answer replaces the result, null (a last statement without a value included) keeps
 * it: forgetting the return never turns the result into null. The body's {@code resp} decisions apply on top of
 * the engine's: an exit replaces the answer with the script's own code, message and data; a raw body or a
 * redirect carries the answer beside it (the caller keeps such an answer out of the response cache); headers and
 * status are layered onto the engine's override. A failure of the body propagates the way the script engine's
 * failures do.
 */
public final class PostScriptRunner {

    private PostScriptRunner() {
    }

    /** What the post script answered: the entity the caller hands on, and the response decisions that go with it. */
    public static final class Outcome {
        private final ResultEntity<Object> entity;
        private final ScriptResponseOverride override;

        Outcome(ResultEntity<Object> entity, ScriptResponseOverride override) {
            this.entity = entity;
            this.override = override;
        }

        public ResultEntity<Object> getEntity() {
            return entity;
        }

        public ScriptResponseOverride getOverride() {
            return override;
        }
    }

    /** Whether such an API has a post script to run: the SQL and GraphQL engines only (the SCRIPT engine's answer is its script's own), and a blank one is none. */
    public static boolean applies(ExecuteEngineEnum engine, String postScript) {
        return ExecuteEngineEnum.SCRIPT != engine && StringUtils.isNotBlank(postScript);
    }

    /**
     * Runs the body on the prepared script engine (the timeout, API ref, request context, debug hook and function
     * registry are the caller's to set) against the engine's answer.
     *
     * @param override the engine's own response decisions, null when it made none (the SQL and GraphQL engines never do)
     */
    public static Outcome run(ApiExecutorEngine scriptEngine, String postScript, Map<String, Object> paramValues,
                              NamingStrategyEnum namingStrategy, boolean dollarSubstitutionAllowed,
                              Object answer, ScriptResponseOverride override) {
        if (null == override) {
            override = new ScriptResponseOverride();
        }
        scriptEngine.setBindingExtras(Collections.singletonMap("result", answer));
        List<Object> results = scriptEngine.execute(Collections.singletonList(new ApiContextEntity(postScript)),
                paramValues, namingStrategy, dollarSubstitutionAllowed);
        ScriptResponseOverride post = scriptEngine.getResponseOverride();
        if (null != post && post.isExit()) {
            return new Outcome(ResultEntity.of(post.getExitCode(), post.getExitMessage(), post.getExitData()), post);
        }
        Object transformed = results.size() > 1 ? results : (results.isEmpty() ? null : results.get(0));
        if (null != transformed) {
            answer = transformed;
        }
        if (null != post && post.isRaw()) {
            return new Outcome(ResultEntity.success(answer), post);
        }
        if (null != post) {
            // headers and status on top of the engine's answer; a status the post script set counts as the
            // script's own decision for the access record
            if (null != post.getStatus()) {
                override.status(post.getStatus());
            }
            for (Map.Entry<String, String> header : post.getHeaders().entrySet()) {
                override.header(header.getKey(), header.getValue());
            }
        }
        return new Outcome(ResultEntity.success(answer), override);
    }
}
