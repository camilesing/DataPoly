// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.extension;

/**
 * ServiceLoader fixture registered through
 * {@code src/test/resources/META-INF/services/com.cs.core.extension.ApiAssignmentPostProcessor};
 * no-op on purpose (test resources never ship in the module jar).
 */
public class TestSpiFixtureProcessor implements ApiAssignmentPostProcessor {
}
