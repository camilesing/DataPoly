// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.executor.controller;

import com.cs.common.consts.Constants;
import com.cs.core.servlet.ApiSwaggerService;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.collect.Lists;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.models.OpenAPI;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;

// No @CrossOrigin here: an annotated controller takes the union of its own (default "*") origins
// and the global mapping of ExecutorCrossConfig, which would answer any Origin on /apidoc/**
// with Access-Control-Allow-Credentials: true. The global mapping (/**) already covers it.
@Tag(name = "Swagger接口文档")
@RestController
@RequestMapping(value = Constants.API_DOC_PATH_PREFIX)
public class ApiSwaggerController {

    /** 与原 springfox JsonSerializer 行为对齐：序列化时排除 null 字段 */
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper()
            .setSerializationInclusion(JsonInclude.Include.NON_NULL);

    /**
     * Relative on purpose: the knife4j UI strips a leading "/" off the url and requests it relative
     * to its own directory, so it resolves to {@code /apidoc/knife4j/swagger.json} under any context
     * path. Prefixing the context path here produced
     * {@code /apidoc/knife4j/<context-path>/swagger.json} (a 404) whenever one was configured.
     */
    private static final String SWAGGER_JSON_URL = "/swagger.json";

    @Resource
    private ApiSwaggerService apiSwaggerService;

    @GetMapping(value = {"/swagger.json", "/knife4j/swagger.json"}, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> getSwaggerJson(HttpServletRequest request) {
        OpenAPI oas = apiSwaggerService.getSwaggerJson(request);
        try {
            return new ResponseEntity<>(JSON_MAPPER.writeValueAsString(oas), HttpStatus.OK);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize OpenAPI document", e);
        }
    }

    @GetMapping(value = {"/knife4j/swagger-resources"}, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<List<Map<String, Object>>> getSwaggerResource() {
        String swaggerUrl = SWAGGER_JSON_URL;
        Map<String, Object> resources = new HashMap<>();
        resources.put("name", "DataPoly在线接口文档");
        resources.put("url", swaggerUrl);
        resources.put("swaggerVersion", "3.0");
        resources.put("location", swaggerUrl);
        return new ResponseEntity<>(Lists.newArrayList(resources), HttpStatus.OK);
    }

}
