package com.nexuspay.sourceips.config;

import com.nexuspay.sourceips.iso20022.XsdValidator;
import com.nexuspay.sourceips.gatewayclient.NexusPayProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Shared Nexus contract beans. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NexusPayProperties.class)
public class ContractsConfig {

    /** Compiles the 17 Nexus XSDs once at startup; thread-safe, inject it where messages are checked. */
    @Bean
    XsdValidator xsdValidator() {
        return XsdValidator.load();
    }
}
