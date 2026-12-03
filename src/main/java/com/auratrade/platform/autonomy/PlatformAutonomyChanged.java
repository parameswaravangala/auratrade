package com.auratrade.platform.autonomy;

import java.util.List;

/**
 * Published inside the switch change's transaction (ADR 0079): listeners revert autonomous
 * approvals and notify holders in the same transaction, so a switch change and its consequences
 * commit together or not at all.
 *
 * @param accountsTurnedOff accounts whose own switch the platform switch turned off (empty when
 *     turning on)
 */
public record PlatformAutonomyChanged(boolean enabled, String by, List<Long> accountsTurnedOff) {}
