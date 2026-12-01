package com.nexuspay.sourceips.config;

import com.nexuspay.sourceips.gatewayclient.NexusPayProperties;
import com.nexuspay.sourceips.iso20022.XsdValidator;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Shared beans: the Nexus XSDs, the settings, the clock; scheduling for status chasing and reconciliation. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NexusPayProperties.class)
@EnableScheduling
public class ContractsConfig {

    /** Compiles the 17 Nexus XSDs once at startup; thread-safe, inject it where messages are checked. */
    @Bean
    XsdValidator xsdValidator() {
        return XsdValidator.load();
    }

    /** UTC: every time in messages, logs and APIs is UTC. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
