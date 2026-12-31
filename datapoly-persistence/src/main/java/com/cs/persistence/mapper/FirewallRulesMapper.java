// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cs.common.enums.OnOffEnum;
import com.cs.persistence.entity.FirewallRulesEntity;
import org.apache.ibatis.annotations.*;

public interface FirewallRulesMapper extends BaseMapper<FirewallRulesEntity> {

    @Update("update DATAPOLY_FIREWALL_RULES set status = #{status} where id = #{id}")
    void updateStatus(@Param("id") Long id, @Param("status") OnOffEnum status);

}
