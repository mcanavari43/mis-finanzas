package com.misfinanzas.expensetracker.security;

import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TokenCodecTest {

    private final TokenCodec codec = new TokenCodec();

    @Test
    void aNewTokenIs32RandomBytesInUnpaddedBase64Url() {
        String token = codec.newToken();

        assertThat(token).hasSize(43).matches("[A-Za-z0-9_-]{43}");
        assertThat(Base64.getUrlDecoder().decode(token)).hasSize(32);
    }

    @Test
    void tokensDoNotRepeat() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            seen.add(codec.newToken());
        }

        assertThat(seen).hasSize(1000);
    }

    @Test
    void theHashIsTheLowercaseHexSha256OfTheToken() {
        // Well-known SHA-256 test vector.
        assertThat(TokenCodec.hash("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void theHashIsStableAndDiffersPerToken() {
        String token = codec.newToken();

        assertThat(TokenCodec.hash(token)).isEqualTo(TokenCodec.hash(token)).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(TokenCodec.hash(token)).isNotEqualTo(TokenCodec.hash(codec.newToken()));
    }

    @Test
    void theHashNeverContainsTheToken() {
        String token = codec.newToken();

        assertThat(TokenCodec.hash(token)).doesNotContain(token);
    }

    @Test
    void aNullTokenIsRejected() {
        assertThatThrownBy(() -> TokenCodec.hash(null)).isInstanceOf(NullPointerException.class);
    }
}
