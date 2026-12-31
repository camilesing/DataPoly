// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.manager.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Externally configurable gateway/manager service URLs, useful when an nginx or other reverse proxy sits in front.
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "datapoly.url")
public class DataPolyUrlConfiguration {

    private String gateway = "";
    private String manager = "";
}
