package com.auratrade.omegabridge;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers the Omega handoff settings ({@code auratrade.omega.handoff.*}). */
@Configuration
@EnableConfigurationProperties(OmegaHandoffProperties.class)
class OmegaHandoffConfig {}
