// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.datatask;

import com.cs.common.enums.DataTypeFormatEnum;
import org.junit.Assert;
import org.junit.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;

public class DataTaskOutputPlanTest {

    @Test
    public void identityKeepsAllColumnsAndAppliesAliasOnly() {
        Map<String, String> alias = new LinkedHashMap<>();
        alias.put("b", "乙");

        DataTaskOutputPlan plan = DataTaskOutputPlan.resolve(
                Arrays.asList("a", "b"), alias, Collections.emptyList(), false, Collections.emptyMap());

        Assert.assertEquals(Arrays.asList("a", "乙"), plan.getOutputColumns());
        Assert.assertArrayEquals(new Object[]{1, 2}, plan.project(new Object[]{1, 2}));
    }

    @Test
    public void explicitOrderSubsetsReordersAndIgnoresUnknownOrDuplicateEntries() {
        DataTaskOutputPlan plan = DataTaskOutputPlan.resolve(
                Arrays.asList("a", "b"), Collections.emptyMap(),
                Arrays.asList("b", "nope", "a", "b"), false, Collections.emptyMap());

        Assert.assertEquals(Arrays.asList("b", "a"), plan.getOutputColumns());
        // raw_b slot first: positional projection follows the reordered mapping
        Assert.assertArrayEquals(new Object[]{"y", "x"}, plan.project(new Object[]{"x", "y"}));
    }

    @Test
    public void missingAliasFallsBackToConvertedLabel() {
        DataTaskOutputPlan plan = DataTaskOutputPlan.resolve(
                Collections.singletonList("col_x"), null, null, false, null);

        Assert.assertEquals(Collections.singletonList("col_x"), plan.getOutputColumns());
        Assert.assertArrayEquals(new Object[]{null}, plan.project(new Object[0]));
    }

    @Test
    public void stringifyFormatsTimestampCellsByPattern() {
        Map<DataTypeFormatEnum, String> formats = new LinkedHashMap<>();
        formats.put(DataTypeFormatEnum.TIMESTAMP, "yyyy*MM*dd HH|mm|ss");
        Timestamp ts = new Timestamp(1260000000000L);

        DataTaskOutputPlan plan = DataTaskOutputPlan.resolve(
                Collections.singletonList("t"), Collections.emptyMap(), Collections.emptyList(), true, formats);

        Object[] out = plan.project(new Object[]{ts});
        Assert.assertEquals(new SimpleDateFormat("yyyy*MM*dd HH|mm|ss").format(ts), out[0]);
        // non-temporal values pass through untouched
        Assert.assertEquals("plain", plan.project(new Object[]{"plain"})[0]);
    }

    @Test
    public void stringifyScalesBigDecimalsWithHalfUp() {
        Map<DataTypeFormatEnum, String> formats = new LinkedHashMap<>();
        formats.put(DataTypeFormatEnum.BIG_DECIMAL, "2");

        DataTaskOutputPlan plan = DataTaskOutputPlan.resolve(
                Collections.singletonList("v"), Collections.emptyMap(), Collections.emptyList(), true, formats);

        Assert.assertEquals("1.24", plan.project(new Object[]{new BigDecimal("1.235")})[0]);
        Assert.assertEquals("2.00", plan.project(new Object[]{new BigDecimal(2)})[0]);
    }

    @Test
    public void stringifyHandlesJavaTimeTypesAndSkippedWhenToggleOff() {
        Map<DataTypeFormatEnum, String> formats = new LinkedHashMap<>();
        formats.put(DataTypeFormatEnum.LOCAL_DATE_TIME, "yyyy/MM/dd");
        LocalDateTime now = LocalDateTime.of(2026, 8, 27, 10, 30);

        DataTaskOutputPlan on = DataTaskOutputPlan.resolve(
                Collections.singletonList("d"), Collections.emptyMap(), Collections.emptyList(), true, formats);
        Assert.assertEquals("2026/08/27", on.project(new Object[]{now})[0]);

        DataTaskOutputPlan off = DataTaskOutputPlan.resolve(
                Collections.singletonList("d"), Collections.emptyMap(), Collections.emptyList(), false, formats);
        Assert.assertSame(now, off.project(new Object[]{now})[0]);
    }

    /**
     * Instant carries no wall-clock fields of its own, so the pattern must be applied in the same
     * zone the java.util.Date branch uses; formatting it bare used to fall back to String.valueOf
     * and emit an ISO-8601 UTC string.
     */
    @Test
    public void stringifyFormatsInstantInTheSystemZone() {
        Map<DataTypeFormatEnum, String> formats = new LinkedHashMap<>();
        formats.put(DataTypeFormatEnum.INSTANT, "yyyy*MM*dd HH|mm|ss");
        Instant instant = Instant.parse("2026-11-10T07:02:05Z");

        DataTaskOutputPlan plan = DataTaskOutputPlan.resolve(
                Collections.singletonList("t"), Collections.emptyMap(), Collections.emptyList(), true, formats);

        Object out = plan.project(new Object[]{instant})[0];
        Assert.assertEquals(new SimpleDateFormat("yyyy*MM*dd HH|mm|ss").format(new Date(instant.toEpochMilli())),
                out);
    }

    @Test
    public void resolveEdgesNullOrderEntryNullFormatsAndSystemKey() {
        // a null order entry is ignored like an unknown one
        DataTaskOutputPlan nullEntry = DataTaskOutputPlan.resolve(
                Arrays.asList("a", "b"), Collections.emptyMap(),
                Arrays.asList("a", null, "b"), false, Collections.emptyMap());
        Assert.assertEquals(Arrays.asList("a", "b"), nullEntry.getOutputColumns());

        // stringify on but formats null: no rules, cells pass through untouched
        DataTaskOutputPlan noFormats = DataTaskOutputPlan.resolve(
                Collections.singletonList("t"), null, null, true, null);
        Timestamp ts = new Timestamp(1260000000000L);
        Assert.assertSame(ts, noFormats.project(new Object[]{ts})[0]);

        // USE_SYSTEM_RESPONSE_FORMAT never becomes a rule; blank pattern falls back to the
        // enum default, and a rule whose class does not match the value is skipped
        Map<DataTypeFormatEnum, String> formats = new LinkedHashMap<>();
        formats.put(DataTypeFormatEnum.USE_SYSTEM_RESPONSE_FORMAT, "ignored");
        formats.put(DataTypeFormatEnum.DATE, "");
        formats.put(DataTypeFormatEnum.TIMESTAMP, "HH:mm:ss");
        DataTaskOutputPlan plan = DataTaskOutputPlan.resolve(
                Collections.singletonList("v"), null, null, true, formats);
        // Timestamp is not a java.sql.Date: the DATE rule is passed over, TIMESTAMP applies
        Assert.assertEquals("HH:mm:ss", new SimpleDateFormat("HH:mm:ss").format(ts),
                plan.project(new Object[]{ts})[0]);

        // blank pattern on the matching rule uses the enum default pattern
        Map<DataTypeFormatEnum, String> blank = new LinkedHashMap<>();
        blank.put(DataTypeFormatEnum.DATE, "   ");
        DataTaskOutputPlan defaulted = DataTaskOutputPlan.resolve(
                Collections.singletonList("d"), null, null, true, blank);
        java.sql.Date date = java.sql.Date.valueOf("2026-11-16");
        Assert.assertEquals("2026-11-16", defaulted.project(new Object[]{date})[0]);
    }

    @Test
    public void stringifyLeavesNullCellsNull() {
        Map<DataTypeFormatEnum, String> formats = new LinkedHashMap<>();
        formats.put(DataTypeFormatEnum.TIMESTAMP, "yyyy-MM-dd");
        DataTaskOutputPlan plan = DataTaskOutputPlan.resolve(
                Collections.singletonList("t"), null, null, true, formats);
        Assert.assertNull(plan.project(new Object[]{null})[0]);
    }

    @Test
    public void selectProjectsParallelPerColumnListsInTheShapedOrder() {
        DataTaskOutputPlan plan = DataTaskOutputPlan.resolve(
                Arrays.asList("a", "b", "c"), Collections.emptyMap(),
                Arrays.asList("c", "a"), false, Collections.emptyMap());

        Assert.assertEquals(Arrays.asList("META_C", "META_A"),
                plan.select(Arrays.asList("META_A", "META_B", "META_C")));
        // missing entries fall in as nulls, never throwing
        Assert.assertEquals(Arrays.asList(null, "META_B"),
                plan.select(Collections.singletonList("META_B")));
        Assert.assertTrue(plan.select(null).isEmpty());
    }
}
