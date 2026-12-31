// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.mapper;

import com.cs.common.enums.OnOffEnum;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.junit.Assert.*;

/**
 * Statement text of the annotation-based mappers, which needs no database to check. The defects pinned here
 * were mistakes inside the SQL string itself and only ever surfaced when the statement ran.
 */
public class MapperSqlTextTest {

    private static String statusUpdateSql(Class<?> mapper) throws Exception {
        Method method = mapper.getMethod("updateStatus", Long.class, OnOffEnum.class);
        return String.join("\n", method.getAnnotation(Update.class).value());
    }

    private static String dailyTrendSql() throws Exception {
        Method method = AccessRecordMapper.class.getMethod("getDailyTrend", Integer.class);
        // one text for both dialect branches, whitespace-normalized so the assertion does not depend on
        // how the literal happens to be split
        return String.join("\n", method.getAnnotation(Select.class).value()).replaceAll("\\s+", " ");
    }

    private static int countOccurrences(String text, String part) {
        int count = 0;
        for (int idx = text.indexOf(part); idx >= 0; idx = text.indexOf(part, idx + part.length())) {
            count++;
        }
        return count;
    }

    @Test
    public void statusUpdatesSeparateTokensWithOrdinarySpacesOnly() throws Exception {
        for (Class<?> mapper : Arrays.asList(FirewallRulesMapper.class, UnifyAlarmMapper.class)) {
            String sql = statusUpdateSql(mapper);
            // A full-width space (U+3000) sat in front of the WHERE keyword. It is no whitespace to SQL,
            // so every status switch failed with a syntax error
            assertTrue(mapper.getName(), sql.codePoints().allMatch(c -> c == ' ' || !Character.isWhitespace(c)));
            assertTrue(mapper.getName(), sql.contains("#{status} where id = #{id}"));
        }
    }

    @Test
    public void dailyTrendIsOrderedByDateAscendingOnBothDialects() throws Exception {
        String sql = dailyTrendSql();
        // MySQL 8 no longer sorts a GROUP BY implicitly and a PostgreSQL hash aggregate answers in any
        // order, while the chart draws its x axis in exactly the order returned
        assertEquals(2, countOccurrences(sql, "GROUP BY of_date"));
        assertEquals("every GROUP BY of_date is followed by the ordering",
                2, countOccurrences(sql, "GROUP BY of_date ORDER BY of_date ASC"));
    }
}
