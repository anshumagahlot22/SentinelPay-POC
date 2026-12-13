package com.sentinelpay.auth;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Main entry point for the SentinelPay Auth Service.
 */
@SpringBootApplication
@EnableJpaAuditing   // Automatically fills in entity created and modified dates
@EnableScheduling    // Enables background scheduled jobs
public class AuthServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AuthServiceApplication.class, args);
    }
}
