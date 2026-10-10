package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.security.TokenCodec;
import com.misfinanzas.expensetracker.service.AccountTokenService.IssuedToken;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AccountTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-10T10:00:00Z");

    @Mock
    private AccountTokenRepository tokens;

    private AccountTokenService service;

    @BeforeEach
    void createService() {
        service = new AccountTokenService(tokens, new TokenCodec(), Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofDays(7));
    }

    @Test
    void anInvitationStoresOnlyTheHashAndExpiresAfterTheConfiguredTtl() {
        when(tokens.save(any())).thenAnswer(call -> call.getArgument(0));

        IssuedToken issued = service.issueInvitation(7L, "  for Ana ");

        ArgumentCaptor<AccountToken> saved = ArgumentCaptor.forClass(AccountToken.class);
        verify(tokens).save(saved.capture());
        AccountToken token = saved.getValue();
        assertThat(token.getPurpose()).isEqualTo(TokenPurpose.INVITATION);
        assertThat(token.getUserId()).isNull();
        assertThat(token.getCreatedBy()).isEqualTo(7L);
        assertThat(token.getLabel()).isEqualTo("for Ana");
        assertThat(token.getCreatedAt()).isEqualTo(NOW);
        assertThat(token.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofDays(7)));
        assertThat(token.getTokenHash()).isEqualTo(TokenCodec.hash(issued.rawToken()));
        assertThat(token.getTokenHash()).doesNotContain(issued.rawToken());
        assertThat(token.toString()).doesNotContain(issued.rawToken());
        assertThat(issued.rawToken()).hasSize(43);
        assertThat(issued.expiresAt()).isEqualTo(NOW.plus(Duration.ofDays(7)));
    }

    @Test
    void theTtlIsConfigurable() {
        AccountTokenService shortLived = new AccountTokenService(tokens, new TokenCodec(),
                Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofHours(2));
        when(tokens.save(any())).thenAnswer(call -> call.getArgument(0));

        IssuedToken issued = shortLived.issueInvitation(7L, null);

        assertThat(issued.expiresAt()).isEqualTo(NOW.plus(Duration.ofHours(2)));
    }

    @Test
    void aBlankLabelIsStoredAsNothingAndAnOverlongOneIsRejected() {
        when(tokens.save(any())).thenAnswer(call -> call.getArgument(0));

        service.issueInvitation(7L, "   ");

        ArgumentCaptor<AccountToken> saved = ArgumentCaptor.forClass(AccountToken.class);
        verify(tokens).save(saved.capture());
        assertThat(saved.getValue().getLabel()).isNull();
        assertThatThrownBy(() -> service.issueInvitation(7L, "x".repeat(101)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void everyInvitationGetsADifferentToken() {
        when(tokens.save(any())).thenAnswer(call -> call.getArgument(0));

        assertThat(service.issueInvitation(7L, null).rawToken()).isNotEqualTo(service.issueInvitation(7L, null).rawToken());
    }

    @Test
    void redeemingHashesTheTokenAndSucceedsOnlyWhenExactlyOneRowChanged() {
        String raw = "raw-token-value";
        when(tokens.redeem(TokenCodec.hash(raw), TokenPurpose.INVITATION, NOW)).thenReturn(1);

        assertThat(service.redeem(raw, TokenPurpose.INVITATION)).isTrue();
    }

    @Test
    void redeemingFailsWhenNoRowChanged() {
        when(tokens.redeem(anyString(), eq(TokenPurpose.INVITATION), eq(NOW))).thenReturn(0);

        assertThat(service.redeem("used-or-expired", TokenPurpose.INVITATION)).isFalse();
    }

    @Test
    void redeemingNeverPassesTheRawTokenToTheRepository() {
        String raw = "raw-token-value";
        when(tokens.redeem(anyString(), any(), any())).thenReturn(0);

        service.redeem(raw, TokenPurpose.INVITATION);

        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(tokens).redeem(hash.capture(), eq(TokenPurpose.INVITATION), eq(NOW));
        assertThat(hash.getValue()).isNotEqualTo(raw).hasSize(64);
    }

    @Test
    void moreThanOneChangedRowIsAnInvariantBreach() {
        when(tokens.redeem(anyString(), any(), any())).thenReturn(2);

        assertThatThrownBy(() -> service.redeem("raw", TokenPurpose.INVITATION))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aMissingOrBlankTokenIsNeverLookedUp() {
        assertThat(service.redeem(null, TokenPurpose.INVITATION)).isFalse();
        assertThat(service.redeem("  ", TokenPurpose.INVITATION)).isFalse();
        assertThat(service.isRedeemable(null, TokenPurpose.INVITATION)).isFalse();
        assertThat(service.isRedeemable("", TokenPurpose.INVITATION)).isFalse();

        verifyNoInteractions(tokens);
    }

    @Test
    void anOversizedTokenIsRefusedWithoutHittingTheDatabase() {
        assertThat(service.redeem("x".repeat(500), TokenPurpose.INVITATION)).isFalse();
        assertThat(service.isRedeemable("x".repeat(500), TokenPurpose.INVITATION)).isFalse();

        verifyNoInteractions(tokens);
    }

    @Test
    void checkingRedeemabilityDoesNotConsumeTheToken() {
        String raw = "raw-token-value";
        when(tokens.isRedeemable(TokenCodec.hash(raw), TokenPurpose.INVITATION, NOW)).thenReturn(true);

        assertThat(service.isRedeemable(raw, TokenPurpose.INVITATION)).isTrue();
        verify(tokens, never()).redeem(anyString(), any(), any());
    }

    @Test
    void revokingAnInvitationReportsWhetherARowChanged() {
        when(tokens.revokeInvitation(5L, NOW)).thenReturn(1);
        when(tokens.revokeInvitation(6L, NOW)).thenReturn(0);

        assertThat(service.revokeInvitation(5L)).isTrue();
        assertThat(service.revokeInvitation(6L)).isFalse();
    }
}
