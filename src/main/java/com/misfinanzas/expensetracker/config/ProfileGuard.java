package com.misfinanzas.expensetracker.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

import java.util.Arrays;
import java.util.List;

/**
 * Refuses to start when the {@code demo} profile is combined with a deploy
 * profile ({@code app.deploy-profiles}, default {@code prod}): the demo signs
 * every visitor in as the demo user, so on a real deployment it would be an
 * open door.
 *
 * <p>It is an {@link EnvironmentPostProcessor} registered in
 * {@code META-INF/spring.factories} and ordered last, so it runs after the
 * config data processor has resolved the active profiles from the environment
 * variables and every config file.
 */
public class ProfileGuard implements EnvironmentPostProcessor, Ordered {

    static final String DEMO = "demo";
    private static final String DEPLOY_PROFILES_PROPERTY = "app.deploy-profiles";
    private static final String[] DEFAULT_DEPLOY_PROFILES = {"prod"};

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        List<String> active = Arrays.asList(environment.getActiveProfiles());
        if (!active.contains(DEMO)) {
            return;
        }
        String[] deploy = environment.getProperty(DEPLOY_PROFILES_PROPERTY, String[].class, DEFAULT_DEPLOY_PROFILES);
        for (String profile : deploy) {
            if (active.contains(profile.strip())) {
                throw new IllegalStateException("The '" + DEMO + "' profile signs every visitor in without a password"
                        + " and must never be combined with the deploy profile '" + profile.strip() + "'");
            }
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
