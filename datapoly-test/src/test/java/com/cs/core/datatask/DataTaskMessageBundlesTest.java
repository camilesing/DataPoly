// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

/**
 * Every message the data task code raises exists in all three bundles with the same placeholders.
 * A key missing from one of them surfaces only at runtime, in that language, as the raw key.
 */
public class DataTaskMessageBundlesTest {

    private static final String[] BUNDLES = {"messages", "messages_en_US", "messages_zh_CN"};

    /** Message key → the placeholders its arguments fill, in order. */
    private static final Map<String, List<String>> KEYS = new LinkedHashMap<>();

    static {
        KEYS.put("datatask.preview.query.only", Arrays.asList("{0}"));
        KEYS.put("datatask.preview.single.statement", Arrays.asList("{0}"));
        KEYS.put("datatask.preview.unbalanced", Arrays.asList("{0}"));
        KEYS.put("datatask.enum.provider.ambiguous", Arrays.asList("{0}", "{1}", "{2}"));
        KEYS.put("datatask.param.object.array.unsupported", Arrays.asList("{0}"));
    }

    @Test
    public void everyKeyResolvesInAllThreeBundlesWithTheSamePlaceholders() throws IOException {
        // every datatask.* key of the default bundle, not a hand-kept list: 27 of the 32 keys used to be
        // outside the check, and a key missing from a bundle surfaced only at runtime, in that language
        Properties defaults = load("messages");
        Set<String> keys = new TreeSet<>();
        for (String key : defaults.stringPropertyNames()) {
            if (key.startsWith("datatask.")) {
                keys.add(key);
            }
        }
        Assert.assertTrue("the manual table names keys that no longer exist", keys.containsAll(KEYS.keySet()));
        Assert.assertTrue("the default bundle carries the data task messages", keys.size() >= 32);
        for (String key : keys) {
            String english = null;
            // the order is the language's to choose; which arguments a text fills is not. The table names
            // it for the keys whose arguments matter; every other key takes it from the default bundle.
            List<String> expected = KEYS.containsKey(key) ? KEYS.get(key) : placeholders(defaults.getProperty(key));
            for (String bundle : BUNDLES) {
                String message = load(bundle).getProperty(key);
                Assert.assertNotNull(bundle + " lacks " + key, message);
                Assert.assertTrue(bundle + " has an empty text for " + key, !message.trim().isEmpty());
                Assert.assertEquals(bundle + " / " + key + " placeholders", new TreeSet<>(expected).toString(),
                        new TreeSet<>(placeholders(message)).toString());
                if (!bundle.endsWith("zh_CN")) {
                    if (null == english) {
                        english = message;
                    } else {
                        Assert.assertEquals("the default bundle and en_US spell " + key + " alike", english, message);
                    }
                }
            }
        }
    }

    @Test
    public void theChineseBundleCarriesATranslationNotTheEnglishText() throws IOException {
        Properties english = load("messages_en_US");
        Properties chinese = load("messages_zh_CN");
        for (String key : KEYS.keySet()) {
            String translated = chinese.getProperty(key);
            Assert.assertNotEquals("zh_CN merely repeats English for " + key, english.getProperty(key), translated);
            Assert.assertTrue("zh_CN of " + key + " must contain Chinese characters",
                    translated.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN));
        }
    }

    /** Placeholders that appear, each once. */
    private static List<String> placeholders(String message) {
        List<String> found = new ArrayList<>();
        for (int i = 0; i < message.length(); i++) {
            if ('{' == message.charAt(i) && i + 2 < message.length() && '}' == message.charAt(i + 2)) {
                String placeholder = message.substring(i, i + 3);
                if (!found.contains(placeholder)) {
                    found.add(placeholder);
                }
            }
        }
        return found;
    }

    private static Properties load(String bundle) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = DataTaskMessageBundlesTest.class.getResourceAsStream("/i18n/" + bundle + ".properties")) {
            Assert.assertNotNull("bundle on the classpath: " + bundle, in);
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return properties;
    }
}
