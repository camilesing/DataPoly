// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.persistence.config;

import org.apache.ibatis.mapping.*;
import org.springframework.context.annotation.*;

import java.util.Properties;

@Configuration
public class MybatisDatabaseConfiguration {

    @Bean
    public DatabaseIdProvider getDatabaseIdProvider() {
        DatabaseIdProvider databaseIdProvider = new VendorDatabaseIdProvider();
        Properties props = new Properties();
        props.setProperty("PostgreSQL", "postgresql");
        props.setProperty("MySQL", "mysql");
        databaseIdProvider.setProperties(props);
        return databaseIdProvider;
    }
}
