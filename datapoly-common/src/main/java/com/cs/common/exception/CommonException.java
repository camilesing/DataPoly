// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.exception;

import com.cs.common.util.I18nUtils;
import lombok.Data;

@Data
public class CommonException extends RuntimeException {

    private ResponseErrorCode code;

    public CommonException(ResponseErrorCode code, String message) {
        super(I18nUtils.getMessage(message));
        this.code = code;
    }

    public CommonException(ResponseErrorCode code, String messageKey, Object... args) {
        super(I18nUtils.getMessage(messageKey, args));
        this.code = code;
    }

    public CommonException(ResponseErrorCode code, Throwable cause) {
        super(cause);
        this.code = code;
    }
}
