// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cs.persistence.entity.ApiContextEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface ApiContextMapper extends BaseMapper<ApiContextEntity> {

    /**
     * Every context whose text matches the LIKE pattern (the caller escapes %, _ and ! with the ! escape
     * character this statement names, and wraps it in %), with the engine filter when one is given. The escape is
     * ! rather than a backslash: MySQL reads a backslash in a literal as the start of an escape sequence and
     * PostgreSQL does not, so the one character both databases take the same way is chosen. The text comes back whole: the matching line and its snippet are cut in
     * Java, where the line breaks are known and no dialect's string functions are needed.
     */
    @Select("<script>"
            + "SELECT c.id, c.api_id, c.sql_text FROM DATAPOLY_API_CONTEXT c "
            + "JOIN DATAPOLY_API_ASSIGNMENT a ON a.id = c.api_id "
            + "WHERE c.sql_text LIKE #{pattern} ESCAPE '!' "
            + "<if test='engine != null and engine.length() > 0'>"
            + " AND a.engine = #{engine}"
            + "</if>"
            + " ORDER BY c.api_id, c.id"
            + "</script>")
    List<ApiContextEntity> searchByContent(@Param("pattern") String pattern, @Param("engine") String engine);
}
