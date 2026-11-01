package com.misfinanzas.expensetracker.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class IngestTokenTest {

    private static final Instant CREATED = Instant.parse("2026-10-27T10:00:00Z");

    private IngestToken token() {
        return new IngestToken(1L, "a".repeat(64), "iPhone", "es", "America/Argentina/Buenos_Aires", CREATED);
    }

    @Test
    void aNewTokenIsActiveAndNeverUsed() {
        IngestToken token = token();

        assertThat(token.isActive()).isTrue();
        assertThat(token.status()).isEqualTo(IngestToken.Status.ACTIVE);
        assertThat(token.getLastUsedAt()).isNull();
        assertThat(token.getRevokedAt()).isNull();
        assertThat(token.getLabel()).isEqualTo("iPhone");
        assertThat(token.getLang()).isEqualTo("es");
        assertThat(token.getZoneId()).isEqualTo("America/Argentina/Buenos_Aires");
        assertThat(token.getCreatedAt()).isEqualTo(CREATED);
    }

    @Test
    void revokingMakesItInactive() {
        IngestToken token = token();

        token.revoke(CREATED.plusSeconds(60));

        assertThat(token.isActive()).isFalse();
        assertThat(token.status()).isEqualTo(IngestToken.Status.REVOKED);
        assertThat(token.getRevokedAt()).isEqualTo(CREATED.plusSeconds(60));
    }

    @Test
    void theHashNeverAppearsInToString() {
        assertThat(token().toString()).doesNotContain("a".repeat(64));
    }
}
