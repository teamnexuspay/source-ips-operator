package com.nexuspay.sourceips;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Source IPS operator: NexusPay participant service. See the repository README for its role and flows. */
@SpringBootApplication
public class SourceIpsOperatorApplication {

    public static void main(String[] args) {
        SpringApplication.run(SourceIpsOperatorApplication.class, args);
    }
}
