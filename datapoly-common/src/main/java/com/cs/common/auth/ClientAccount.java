// Use of this source code is governed by a BSD-style license
package com.cs.common.auth;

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
}