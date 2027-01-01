// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.dto;

import com.cs.common.exception.ResponseErrorCode;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import java.io.Serializable;

@Schema(description = "响应结果")
@AllArgsConstructor
@Data
public class ResultEntity<T> implements Serializable {

    private static final String SUCCESS = "success";

    @Schema(description = "状态码")
    private Integer code;

    @Schema(description = "状态描述")
    private String message;

    @Schema(description = "数据")
    private T data;

    public static <T> ResultEntity success() {
        return new ResultEntity(ResponseErrorCode.SUCCESS.getCode(), SUCCESS, null);
    }

    public static <T> ResultEntity success(T data) {
        return new ResultEntity<>(ResponseErrorCode.SUCCESS.getCode(), SUCCESS, data);
    }

    /**
     * An answer with a code of the caller's choosing: a script's {@code resp.exit(code, message, data)}. Not a
     * failure — no {@code ResponseErrorCode} is looked up, the message is the caller's as it is.
     */
    public static <T> ResultEntity<T> of(int code, String message, T data) {
        return new ResultEntity<>(code, message, data);
    }

    public static ResultEntity failed(ResponseErrorCode code) {
        return new ResultEntity(code.getCode(), code.getMessage(), null);
    }

    public static ResultEntity failed(ResponseErrorCode code, String message) {
        return new ResultEntity(code.getCode(), code.getMessage() + "," + message, null);
    }

    public static ResultEntity failed(String message) {
        return new ResultEntity(ResponseErrorCode.ERROR_INTERNAL_ERROR.getCode(), message, null);
    }
}
