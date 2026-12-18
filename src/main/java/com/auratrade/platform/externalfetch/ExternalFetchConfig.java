package com.auratrade.platform.externalfetch;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ExternalFetchConfig {

  /** Fail closed: a missing property means no outside fetches. */
  @Bean
  ExternalFetchGate externalFetchGate(
      @Value("${auratrade.external-fetch.enabled:false}") boolean enabled) {
    return new ExternalFetchGate(enabled);
  }
}
