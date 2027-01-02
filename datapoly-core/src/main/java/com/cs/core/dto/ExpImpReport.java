// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * What an import did (round 3, C1): the APIs created, the functions created, the functions the file carried but
 * the database already holds in another form (skipped, never overwritten), and the functions the imported scripts
 * call that nobody provides.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExpImpReport {

    private int assignments;

    private int functionsImported;

    @Builder.Default
    private List<String> functionsSkipped = new ArrayList<>();

    @Builder.Default
    private List<String> functionsMissing = new ArrayList<>();
}
