// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.config;

import com.cs.core.dto.ScriptTemplateSaveRequest;
import com.cs.core.service.ScriptTemplateService;
import com.cs.persistence.util.JsonUtils;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The built-in script templates (round 3, D1): {@code script-templates.json} on the manager's classpath, upserted by
 * name at every start — a new release brings its templates without a migration, and a builtin row nobody can edit
 * is refreshed to the release's wording. The manager alone runs this (the table is the manager's to write).
 */
@Slf4j
@Component
public class ScriptTemplateConfiguration {

    static final String BUILTINS = "script-templates.json";

    @Resource
    private ScriptTemplateService scriptTemplateService;

    @EventListener(ApplicationReadyEvent.class)
    public void refreshBuiltins() throws Exception {
        ClassPathResource resource = new ClassPathResource(BUILTINS);
        if (!resource.exists()) {
            log.info("No {} on the classpath: no built-in script templates", BUILTINS);
            return;
        }
        try (InputStream in = resource.getInputStream()) {
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            List<ScriptTemplateSaveRequest> builtins = JsonUtils.toBeanList(json, ScriptTemplateSaveRequest.class);
            int written = scriptTemplateService.upsertBuiltins(builtins);
            log.info("Script templates: {} built-in upserted from {}", written, BUILTINS);
        }
    }
}
