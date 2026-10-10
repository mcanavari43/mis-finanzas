package com.misfinanzas.expensetracker.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.Clock;

/**
 * Wires the first-account bootstrap into Flyway. The strategy runs during
 * schema migration, before the rest of the context exists, so it gets its own
 * encoder and clock instead of depending on the security configuration.
 */
@Configuration
public class BootstrapConfig {

    @Bean
    public FlywayMigrationStrategy ownerBootstrapMigrationStrategy(
            Environment environment,
            @Value("${app.admin.email:}") String adminEmail,
            @Value("${app.admin.password:}") String adminPassword) {
        UserBootstrap bootstrap = new UserBootstrap(adminEmail, adminPassword,
                environment.acceptsProfiles(Profiles.of("demo")), environment.acceptsProfiles(Profiles.of("prod")),
                new BCryptPasswordEncoder(), Clock.systemUTC());
        return new OwnerBootstrapMigrationStrategy(bootstrap);
    }
}
