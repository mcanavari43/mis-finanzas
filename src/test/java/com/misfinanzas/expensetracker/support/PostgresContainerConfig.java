package com.misfinanzas.expensetracker.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A throwaway PostgreSQL for the {@code postgres}-tagged suite. {@code @ServiceConnection}
 * points the application's DataSource (and Flyway) at the container, overriding the
 * H2 URL from the test application.yml.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresContainerConfig {

    static final DockerImageName IMAGE = DockerImageName.parse("postgres:16-alpine");

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgresContainer() {
        return new PostgreSQLContainer<>(IMAGE);
    }
}
