// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import com.cs.common.model.ThrowableRunnable;
import lombok.experimental.UtilityClass;

@UtilityClass
public class LambdaUtils {

    public static void ifDo(boolean condition, ThrowableRunnable action) {
        if (condition) {
            try {
                action.run();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    public static void ifDoMayThrow(boolean condition, ThrowableRunnable action) throws Exception {
        if (condition) {
            action.run();
        }
    }

    public static void ifDoIgnoreThrow(boolean condition, ThrowableRunnable action) {
        if (condition) {
            try {
                action.run();
            } catch (Exception ignore) {  // NOSONAR
            }
        }
    }

    public static void ifDoElse(boolean condition, ThrowableRunnable trueAction, ThrowableRunnable falseAction) {
        try {
            if (condition) {
                trueAction.run();
            } else {
                falseAction.run();
            }
        } catch (Throwable e) {
            throw new RuntimeException(e);
        }
    }

}
