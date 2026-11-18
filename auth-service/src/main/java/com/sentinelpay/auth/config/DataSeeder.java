package com.sentinelpay.auth.config;

import com.sentinelpay.auth.entity.UserEntity;
import com.sentinelpay.auth.repository.RoleRepository;
import com.sentinelpay.auth.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Seeds default admin and regular test users on startup if they do not exist yet.
 */
@Component
@ConditionalOnProperty(name = "auth.seed.enabled", havingValue = "true", matchIfMissing = true)
public class DataSeeder implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DataSeeder.class);

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;

    public DataSeeder(UserRepository userRepository,
                      RoleRepository roleRepository,
                      PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    @Transactional
    public void run(String... args) {
        seedAdminUser();
        seedStandardUser();
    }

    private void seedAdminUser() {
        if (!userRepository.existsByUsername("admin")) {
            log.info("Seeding default admin user ('admin')...");
            UserEntity admin = new UserEntity(
                    "admin",
                    "admin@sentinelpay.com",
                    passwordEncoder.encode("Admin@123456")
            );

            roleRepository.findByName("ROLE_ADMIN").ifPresent(admin::addRole);
            roleRepository.findByName("ROLE_USER").ifPresent(admin::addRole);

            userRepository.save(admin);
            log.info("Default admin user created successfully with roles [ROLE_ADMIN, ROLE_USER]");
        } else {
            log.debug("Admin user already exists. Skipping seed.");
        }
    }

    private void seedStandardUser() {
        if (!userRepository.existsByUsername("user")) {
            log.info("Seeding default standard user ('user')...");
            UserEntity user = new UserEntity(
                    "user",
                    "user@sentinelpay.com",
                    passwordEncoder.encode("User@123456")
            );

            roleRepository.findByName("ROLE_USER").ifPresent(user::addRole);

            userRepository.save(user);
            log.info("Default user created successfully with role [ROLE_USER]");
        } else {
            log.debug("Standard user already exists. Skipping seed.");
        }
    }
}
