package com.auratrade;

import java.util.Arrays;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/** Reject unsafe simulation configuration before the context initializes database beans. */
final class SimulationEnvironmentGuard
    implements ApplicationContextInitializer<ConfigurableApplicationContext> {
  @Override
  public void initialize(ConfigurableApplicationContext context) {
    var env = context.getEnvironment();
    var profiles = Arrays.asList(env.getActiveProfiles());
    if (!profiles.contains("simulation")) {
      return;
    }
    if (profiles.size() != 1
        || !"jdbc:postgresql://127.0.0.1:5434/auratrade_simulation"
            .equals(env.getProperty("spring.datasource.url"))
        || !"aura_simulation".equals(env.getProperty("spring.datasource.username"))
        || !"127.0.0.1".equals(env.getProperty("server.address"))
        || env.getProperty("server.port", Integer.class, 8080) != 8081
        || env.getProperty("auratrade.jobs.enabled", Boolean.class, true)
        || env.getProperty("auratrade.marketdata.upstox.stream.enabled", Boolean.class, true)
        || env.getProperty("auratrade.marketdata.upstox.recovery.enabled", Boolean.class, true)) {
      throw new IllegalStateException("Unsafe simulation profile configuration");
    }
  }
}
