package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.Application;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.core.Ordered;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The demo profile signs every visitor in without a password, so it must
 * never run next to a deploy profile. The guard runs as an environment
 * post-processor so it sees the profiles resolved from every source.
 */
class ProfileGuardTest {

    private final ProfileGuard guard = new ProfileGuard();

    private static MockEnvironment environment(String... profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        return environment;
    }

    @Test
    void demoTogetherWithProdIsRefused() {
        assertThatThrownBy(() -> guard.postProcessEnvironment(environment("demo", "prod"), null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("demo")
                .hasMessageContaining("prod");
    }

    @Test
    void demoOnItsOwnAndEveryOtherCombinationAreAllowed() {
        assertThatCode(() -> guard.postProcessEnvironment(environment("demo"), null)).doesNotThrowAnyException();
        assertThatCode(() -> guard.postProcessEnvironment(environment("prod"), null)).doesNotThrowAnyException();
        assertThatCode(() -> guard.postProcessEnvironment(environment(), null)).doesNotThrowAnyException();
        assertThatCode(() -> guard.postProcessEnvironment(environment("demo", "local"), null))
                .doesNotThrowAnyException();
    }

    @Test
    void theDeployProfilesAreConfigurable() {
        MockEnvironment staging = environment("demo", "staging");
        staging.setProperty("app.deploy-profiles", "prod,staging");

        assertThatThrownBy(() -> guard.postProcessEnvironment(staging, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("staging");
    }

    @Test
    void runsAfterTheConfigFilesHaveBeenResolved() {
        assertThat(guard.getOrder()).isEqualTo(Ordered.LOWEST_PRECEDENCE);
    }

    @Test
    void isRegisteredSoThatStartingTheApplicationWithBothProfilesFails() {
        SpringApplicationBuilder application = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .profiles("demo", "prod");

        assertThatThrownBy(application::run).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("demo");
    }
}
