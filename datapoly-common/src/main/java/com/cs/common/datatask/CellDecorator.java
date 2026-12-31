// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.datatask;

/**
 * Optional extension point applied cell-by-cell after projection and just before
 * handing rows to the sink (masking, unit conversion, enrichment, ...).
 * Hosts register implementations as Spring beans; every decorator participates.
 */
public interface CellDecorator {

    Object decorate(String column, int columnIndex, Object value);
}
