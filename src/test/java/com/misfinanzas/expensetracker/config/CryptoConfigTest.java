package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.domain.AiProvider;
import com.misfinanzas.expensetracker.security.SecretCipher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class CryptoConfigTest {

    private static final String VALID = Base64.getEncoder().encodeToString(new byte[32]);

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(CryptoConfig.class);

    @Test
    void aValidBase64Of32BytesCreatesTheCipher() {
        runner.withPropertyValues("app.master-key=" + VALID).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(SecretCipher.class);
            SecretCipher cipher = context.getBean(SecretCipher.class);
            assertThat(cipher.decrypt(cipher.encrypt("abc12345", 1L, AiProvider.GEMINI), 1L, AiProvider.GEMINI)
                    .reveal()).isEqualTo("abc12345");
        });
    }

    @Test
    void surroundingWhitespaceFromAnEnvFileIsTolerated() {
        runner.withPropertyValues("app.master-key=  " + VALID + "  ")
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(SecretCipher.class));
    }

    @Test
    void aMissingKeyAbortsStartupWithAnActionableMessage() {
        runner.run(context -> {
            assertThat(context).hasFailed();
            Throwable failure = rootCause(context.getStartupFailure());
            assertThat(failure).isInstanceOf(IllegalStateException.class);
            assertThat(failure.getMessage())
                    .contains("APP_MASTER_KEY")
                    .contains("openssl rand -base64 32")
                    .contains("deploy/README.md");
        });
    }

    @Test
    void aBlankKeyAbortsStartup() {
        runner.withPropertyValues("app.master-key=   ")
                .run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-base64-at-all!!", "c2hvcnQ=", "QUJD"})
    void aKeyThatIsNotBase64Of32BytesAbortsWithoutEchoingIt(String bad) {
        runner.withPropertyValues("app.master-key=" + bad).run(context -> {
            assertThat(context).hasFailed();
            Throwable failure = rootCause(context.getStartupFailure());
            assertThat(failure).isInstanceOf(IllegalStateException.class);
            assertThat(failure.getMessage()).contains("APP_MASTER_KEY").doesNotContain(bad);
        });
    }

    @Test
    void sixteenBytesIsTooShort() {
        String sixteen = Base64.getEncoder().encodeToString(new byte[16]);

        runner.withPropertyValues("app.master-key=" + sixteen).run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure()).getMessage()).doesNotContain(sixteen);
        });
    }

    @Test
    void theDemoProfileNeedsNoKeyAndHasNoCipher() {
        runner.withInitializer(context -> context.getEnvironment().setActiveProfiles("demo"))
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(SecretCipher.class));
    }

    private static Throwable rootCause(Throwable t) {
        Throwable cause = t;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }
}
