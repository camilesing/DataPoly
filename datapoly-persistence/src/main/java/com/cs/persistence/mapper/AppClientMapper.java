// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cs.persistence.entity.AppClientEntity;
import org.apache.ibatis.annotations.*;

import java.util.List;

public interface AppClientMapper extends BaseMapper<AppClientEntity> {

    @Select("<script>"
            + " SELECT * FROM DATAPOLY_APP_CLIENT "
            + " WHERE id in(SELECT client_id FROM DATAPOLY_CLIENT_GROUP WHERE group_id = #{groupId} )"
            + "<if test='searchText != null and searchText.length()>0 '>"
            + " AND name like #{searchText,jdbcType=VARCHAR} "
            + "</if>"
            + " ORDER BY create_time desc, id desc "
            + "</script>")
    List<AppClientEntity> searchAppClient(@Param("searchText") String searchText, @Param("groupId") Long groupId);
}
