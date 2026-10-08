package com.misfinanzas.expensetracker.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

import java.util.Arrays;
import java.util.List;

/**
 * Refuses to start when the {@code demo} profile is combined with any other
 * profile except an allow-listed one ({@code app.demo-allowed-profiles},
 * default {@code test}): the demo signs every visitor in without a password,
 * so next to a deploy profile (prod, staging, anything not known to be safe)
 * it would be an open door. An allow-list fails safe for profiles added later.
 *
 * <p>It is an {@link EnvironmentPostProcessor} registered in
 * {@code META-INF/spring.factories} and ordered last, so it runs after the
 * config data processor has resolved the active profiles from the environment
 * variables and every config file.
 */
public class ProfileGuard implements EnvironmentPostProcessor, Ordered {

    static final String DEMO = "demo";
    private static final String ALLOWED_PROPERTY = "app.demo-allowed-profiles";
    private static final String[] DEFAULT_ALLOWED = {"test"};

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        List<String> active = Arrays.asList(environment.getActiveProfiles());
        if (!active.contains(DEMO)) {
            return;
        }
        List<String> allowed = Arrays.stream(environment.getProperty(ALLOWED_PROPERTY, String[].class, DEFAULT_ALLOWED))
                .map(String::strip).toList();
        for (String profile : active) {
            if (!DEMO.equals(profile) && !allowed.contains(profile)) {
                throw new IllegalStateException("The '" + DEMO + "' profile signs every visitor in without a password"
                        + " and must not be combined with the profile '" + profile + "'");
            }
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
