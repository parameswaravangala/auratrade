package com.auratrade.platform.notifications;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class NotificationSeverityTest {
  @Test
  void severityUsesLifecycleEvidenceRatherThanMessageText() {
    assertThat(
            Notifications.severity(
                NotificationKind.RECOMMENDATION_REVISED, "INVALIDATED", "INVALIDATED"))
        .isEqualTo(Notifications.Severity.CRITICAL);
    assertThat(Notifications.severity(NotificationKind.RECOMMENDATION_REVISED, "STALE", "STALE"))
        .isEqualTo(Notifications.Severity.HIGH);
    assertThat(
            Notifications.severity(
                NotificationKind.RECOMMENDATION_REVISED, "PUBLISHED", "MATERIAL_CHANGE"))
        .isEqualTo(Notifications.Severity.WARNING);
    assertThat(
            Notifications.severity(NotificationKind.RECOMMENDATION_REVISED, "EXPIRED", "EXPIRED"))
        .isEqualTo(Notifications.Severity.INFO);
    assertThat(Notifications.severity(NotificationKind.RECOMMENDATION_NEWS_RISK, null, null))
        .isEqualTo(Notifications.Severity.HIGH);
    assertThat(Notifications.severity(NotificationKind.HOLDING_BELOW_STOP, null, null))
        .isEqualTo(Notifications.Severity.CRITICAL);
    assertThat(Notifications.severity(NotificationKind.HOLDING_AT_RISK, null, null))
        .isEqualTo(Notifications.Severity.HIGH);
    assertThat(Notifications.severity(NotificationKind.RECOMMENDATION_ENTRY_NEAR, null, null))
        .isEqualTo(Notifications.Severity.INFO);
  }
}
