// Use of this source code is governed by a BSD-style license
package com.cs.common.datatask;

import lombok.*;

import java.io.Serializable;
import java.util.List;

/**
 * Values produced by an enum-value provider. {@code executedSql} is informational (the UI
 * shows it so an operator can turn it into a {@code distinct_sql_<param>} override); a
 * provider that does not execute SQL leaves it null.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DataTaskEnumFetchResult implements Serializable {

    private List<String> values;

    private String executedSql;
}