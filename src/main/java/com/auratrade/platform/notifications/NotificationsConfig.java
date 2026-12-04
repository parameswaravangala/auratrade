package com.auratrade.platform.notifications;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

@Configuration(proxyBeanMethods = false)
class NotificationsConfig {

  @Bean
  Notifications notifications(JdbcClient jdbc, Clock clock) {
    return new Notifications(jdbc, clock);
  }
}
