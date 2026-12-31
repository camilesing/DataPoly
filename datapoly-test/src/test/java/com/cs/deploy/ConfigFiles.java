// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.deploy;

import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.FileSystemResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Access to the repository files the deployment contracts are written down in. Maven runs the suite with
 * the module directory (datapoly-test) as working directory, so the paths are relative to it; a checkout
 * reached any other way is located through the class path, and anything else fails with a clear message.
 */
public final class ConfigFiles {

    private static final String YAML_APPLICATION = "src/main/resources/application.yaml";

    private ConfigFiles() {
    }

    public static Path repoFile(String moduleRelativePath) {
        return locate(moduleRelativePath, Files::isRegularFile, "repository file");
    }

    /** A directory of the repository, located the way {@link #repoFile} locates a file. */
    public static Path repoDirectory(String moduleRelativePath) {
        return locate(moduleRelativePath, Files::isDirectory, "repository directory");
    }

    private static Path locate(String moduleRelativePath, Predicate<Path> exists, String what) {
        Path direct = Paths.get(".").toAbsolutePath().normalize().resolve(moduleRelativePath);
        if (exists.test(direct)) {
            return direct;
        }
        // the suite was started from somewhere else: walk up from the test class location
        Path candidate = classPathRoot();
        while (candidate != null) {
            Path resolved = candidate.resolve(moduleRelativePath);
            if (exists.test(resolved)) {
                return resolved;
            }
            candidate = candidate.getParent();
        }
        throw new AssertionError(what + " not found from " + Paths.get(".").toAbsolutePath().normalize()
                + ": " + moduleRelativePath);
    }

    private static Path classPathRoot() {
        try {
            return Paths.get(ConfigFiles.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (Exception e) {
            return null;
        }
    }

    public static String read(String moduleRelativePath) throws IOException {
        return new String(Files.readAllBytes(repoFile(moduleRelativePath)), StandardCharsets.UTF_8);
    }

    /** The YAML document flattened the way Spring Boot loads it, placeholders left as written. */
    public static Map<String, Object> yaml(String moduleRelativePath) throws IOException {
        Map<String, Object> flattened = new LinkedHashMap<>();
        for (PropertySource<?> source : new YamlPropertySourceLoader()
                .load("repo-file", new FileSystemResource(repoFile(moduleRelativePath)))) {
            if (source.getSource() instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    Object value = entry.getValue();
                    // scalar values arrive as OriginTrackedCharSequence: keep them comparable with String
                    flattened.put(String.valueOf(entry.getKey()),
                            value instanceof CharSequence ? value.toString() : value);
                }
            }
        }
        return flattened;
    }

    public static PropertySource<?> yamlPropertySource(String moduleRelativePath) throws IOException {
        return new YamlPropertySourceLoader()
                .load("repo-file", new FileSystemResource(repoFile(moduleRelativePath))).get(0);
    }

    /** The application.yaml of one of the three services. */
    public static String applicationYaml(String service) {
        return service + "/" + YAML_APPLICATION;
    }

    /** No environment variable set at all. */
    public static Map<String, Object> noEnv() {
        return new HashMap<>();
    }

    public static Map<String, Object> env(Object... keyValues) {
        Map<String, Object> variables = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            variables.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return variables;
    }

    /** An environment made of the variables and the YAML document only — nothing from the machine running the test. */
    public static ConfigurableEnvironment isolatedEnvironment(PropertySource<?> yaml, Map<String, Object> variables) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource("variables", variables));
        environment.getPropertySources().addLast(yaml);
        return environment;
    }

    /**
     * The YAML with every placeholder resolved the way Spring resolves it against the given variables.
     * Keys whose placeholders need a variable the caller did not provide keep their raw value: they are
     * not the ones under test.
     */
    public static Map<String, Object> resolvedYaml(String moduleRelativePath, Map<String, Object> variables) throws IOException {
        PropertySource<?> yaml = yamlPropertySource(moduleRelativePath);
        ConfigurableEnvironment environment = isolatedEnvironment(yaml, variables);
        Map<String, Object> resolved = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) yaml.getSource()).entrySet()) {
            String key = String.valueOf(entry.getKey());
            String raw = String.valueOf(entry.getValue());
            try {
                resolved.put(key, environment.resolvePlaceholders(raw));
            } catch (Exception e) {
                resolved.put(key, entry.getValue());
            }
        }
        return resolved;
    }
}
