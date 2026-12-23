package com.auratrade.omegabridge;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers the live link's settings ({@code auratrade.omega.link.*}). */
@Configuration
@EnableConfigurationProperties(OmegaLinkProperties.class)
class OmegaLinkConfig {}
