// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.auth;

import com.cs.common.enums.DurationTimeEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/**
 * Client account view exposed to authenticators. The secret never leaves the host process and is
 * excluded from {@code toString()} so accidental logging cannot leak it.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ClientAccount {

    private Long id;

    private String name;

    private String appKey;

    @ToString.Exclude
    private String appSecret;

    private String authType;

    /** Expiry kind of the client row; {@code ONLY_ONCE} is honoured by the built-in token scheme only. */
    private DurationTimeEnum expireDuration;

    /** Epoch seconds as stored; {@code <= 0} is no deadline (never expires / one-shot). */
    private Long expireAt;

    /**
     * Whether the client is past its expiry at {@code nowEpochSeconds}. A positive {@code expireAt} is an
     * absolute deadline; a time-limited client without one counts as expired. The built-in token scheme
     * judges its tokens by the same rule.
     */
    public static boolean isExpired(DurationTimeEnum expireDuration, Long expireAt, long nowEpochSeconds) {
        if (null != expireAt && expireAt > 0) {
            return expireAt <= nowEpochSeconds;
        }
        return DurationTimeEnum.TIME_VALUE == expireDuration;
    }
}