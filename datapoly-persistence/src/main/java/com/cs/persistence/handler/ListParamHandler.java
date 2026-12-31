// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.handler;

import com.cs.common.dto.ItemParam;
import com.cs.persistence.util.JsonUtils;
import org.apache.ibatis.type.*;

import java.sql.*;
import java.util.*;

public class ListParamHandler extends BaseTypeHandler<List<ItemParam>> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, List<ItemParam> list, JdbcType jdbcType)
            throws SQLException {
        ps.setString(i, list2string(list));
    }

    @Override
    public List<ItemParam> getNullableResult(ResultSet rs, String columnName)
            throws SQLException {
        String r = rs.getString(columnName);
        if (rs.wasNull()) {
            return null;
        }
        return string2list(r);
    }

    @Override
    public List<ItemParam> getNullableResult(ResultSet rs, int columnIndex)
            throws SQLException {
        String r = rs.getString(columnIndex);
        if (rs.wasNull()) {
            return null;
        }
        return string2list(r);
    }

    @Override
    public List<ItemParam> getNullableResult(CallableStatement cs, int columnIndex)
            throws SQLException {
        String r = cs.getString(columnIndex);
        if (cs.wasNull()) {
            return null;
        }
        return string2list(r);
    }

    private String list2string(List<ItemParam> list) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        return JsonUtils.toJsonString(list);
    }

    private List<ItemParam> string2list(String str) {
        if (str == null || str.isEmpty()) {
            return new ArrayList<>();
        }
        List<ItemParam> list = JsonUtils.toBeanList(str, ItemParam.class);
        // the text "null" (a JSON null written by an older version or by hand) deserializes to null: it
        // names no elements, so it reads as the empty list, like the SQL NULL beside it
        return null == list ? new ArrayList<>() : list;
    }
}
