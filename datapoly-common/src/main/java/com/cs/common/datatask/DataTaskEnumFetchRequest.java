// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.datatask;

import lombok.*;

import java.io.Serializable;

/**
 * Everything an enum-value provider needs to produce the candidate values of one export
 * parameter. Primitive fields only, so an external provider can answer without depending on
 * the host's persistence or datasource types — the built-in SQL provider looks the
 * datasource up by id itself, and a future remote-metadata provider may ignore the SQL
 * fields entirely.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DataTaskEnumFetchRequest implements Serializable {

    private Long datasourceId;

    private String datasourceName;

    /** {@code ProductTypeEnum} name, e.g. {@code MYSQL} or {@code ODPS}. */
    private String datasourceType;

    /** The export definition's SQL text (may carry MyBatis dynamic tags). */
    private String definitionSql;

    private String paramName;

    /** {@code ParamTypeEnum} name of the declared parameter. */
    private String paramType;

    /** Configured {@code distinct_sql_<param>} override; null means "use the provider default". */
    private String customSql;

    private int maxValues;

    private int timeoutSeconds;
}