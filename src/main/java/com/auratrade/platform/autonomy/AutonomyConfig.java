package com.auratrade.platform.autonomy;

import com.auratrade.platform.audit.AuditLog;
import java.time.Clock;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
class AutonomyConfig {

  @Bean
  AutonomySwitches autonomySwitches(
      JdbcClient jdbc,
      PlatformTransactionManager transactions,
      Clock clock,
      ApplicationEventPublisher events,
      AuditLog audit) {
    return new AutonomySwitches(jdbc, new TransactionTemplate(transactions), clock, events, audit);
  }
}
