package com.sentinelpay.auth;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

/**
 * Entry point for the SentinelPay Auth Service.
 * <p>
 * Responsibilities: JWT issuance, user/role management, refresh token rotation.
 * </p>
 */
@SpringBootApplication
@EnableJpaAuditing // Enables @CreatedDate / @LastModifiedDate on entities
public class AuthServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AuthServiceApplication.class, args);
    }
}
