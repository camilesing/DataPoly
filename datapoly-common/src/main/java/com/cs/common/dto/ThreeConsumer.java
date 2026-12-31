// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.dto;

@FunctionalInterface
public interface ThreeConsumer<X, Y, Z> {

    void accept(X arg1, Y arg2, Z arg3);
}
