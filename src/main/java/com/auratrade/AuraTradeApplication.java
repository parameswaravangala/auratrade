package com.auratrade;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class AuraTradeApplication {

  public static void main(String[] args) {
    var application = new SpringApplication(AuraTradeApplication.class);
    application.addInitializers(
        new SimulationEnvironmentGuard(),
        new com.auratrade.platform.externalfetch.RestrictedModeGuard());
    application.run(args);
  }
}
