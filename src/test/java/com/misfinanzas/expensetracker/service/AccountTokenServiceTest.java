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
import java.util.List;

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
                Duration.ofHours(48), Duration.ofHours(24));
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
        assertThat(token.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(48)));
        assertThat(token.getTokenHash()).isEqualTo(TokenCodec.hash(issued.rawToken()));
        assertThat(token.getTokenHash()).doesNotContain(issued.rawToken());
        assertThat(token.toString()).doesNotContain(issued.rawToken());
        assertThat(issued.rawToken()).hasSize(43);
        assertThat(issued.expiresAt()).isEqualTo(NOW.plus(Duration.ofHours(48)));
    }

    @Test
    void aTtlAboveFortyEightHoursFailsFastAndNamesTheSetting() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

        assertThatThrownBy(() -> new AccountTokenService(tokens, new TokenCodec(), clock,
                Duration.ofHours(48).plusSeconds(1), Duration.ofHours(24)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.tokens.invitation-ttl")
                .hasMessageContaining("APP_INVITATION_TTL")
                .hasMessageContaining("48");
        assertThatThrownBy(() -> new AccountTokenService(tokens, new TokenCodec(), clock,
                Duration.ofHours(48), Duration.ofDays(7)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.tokens.reset-ttl")
                .hasMessageContaining("APP_RESET_TTL");
    }

    @Test
    void aTtlThatIsZeroOrNegativeFailsFast() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

        assertThatThrownBy(() -> new AccountTokenService(tokens, new TokenCodec(), clock,
                Duration.ZERO, Duration.ofHours(24)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.tokens.invitation-ttl");
    }

    @Test
    void exactlyFortyEightHoursIsAccepted() {
        new AccountTokenService(tokens, new TokenCodec(), Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofHours(48), Duration.ofHours(48));
    }

    @Test
    void theTtlIsConfigurable() {
        AccountTokenService shortLived = new AccountTokenService(tokens, new TokenCodec(),
                Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofHours(2), Duration.ofHours(3));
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

    @Test
    void aPasswordResetStoresOnlyTheHashForTheTargetAndExpiresAfterTheResetTtl() {
        when(tokens.save(any())).thenAnswer(call -> call.getArgument(0));

        IssuedToken issued = service.issuePasswordReset(7L, 42L);

        ArgumentCaptor<AccountToken> saved = ArgumentCaptor.forClass(AccountToken.class);
        verify(tokens).save(saved.capture());
        AccountToken token = saved.getValue();
        assertThat(token.getPurpose()).isEqualTo(TokenPurpose.PASSWORD_RESET);
        assertThat(token.getUserId()).isEqualTo(42L);
        assertThat(token.getCreatedBy()).isEqualTo(7L);
        assertThat(token.getCreatedAt()).isEqualTo(NOW);
        assertThat(token.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(24)));
        assertThat(token.getTokenHash()).isEqualTo(TokenCodec.hash(issued.rawToken()));
        assertThat(issued.rawToken()).hasSize(43);
        assertThat(issued.toString()).doesNotContain(issued.rawToken());
    }

    @Test
    void theResetTtlIsIndependentOfTheInvitationTtl() {
        AccountTokenService custom = new AccountTokenService(tokens, new TokenCodec(),
                Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofHours(48), Duration.ofHours(1));
        when(tokens.save(any())).thenAnswer(call -> call.getArgument(0));

        assertThat(custom.issuePasswordReset(7L, 42L).expiresAt()).isEqualTo(NOW.plus(Duration.ofHours(1)));
        assertThat(custom.issueInvitation(7L, null).expiresAt()).isEqualTo(NOW.plus(Duration.ofHours(48)));
    }

    @Test
    void revokingResetsDelegatesWithTheClockAndReportsWhetherOneWasRevoked() {
        when(tokens.revokePendingResets(42L, NOW)).thenReturn(2);
        when(tokens.revokePasswordReset(5L, NOW)).thenReturn(1);
        when(tokens.revokePasswordReset(6L, NOW)).thenReturn(0);

        assertThat(service.revokePendingPasswordResets(42L)).isEqualTo(2);
        assertThat(service.revokePasswordReset(5L)).isTrue();
        assertThat(service.revokePasswordReset(6L)).isFalse();
    }

    @Test
    void pendingListsAskForTheRightPurposeAtTheCurrentInstant() {
        List<AccountToken> invitations = List.of(AccountToken.invitation("a".repeat(64), 7L, null, NOW, NOW));
        List<AccountToken> resets = List.of(AccountToken.passwordReset("b".repeat(64), 42L, 7L, NOW, NOW));
        when(tokens.findPending(TokenPurpose.INVITATION, NOW)).thenReturn(invitations);
        when(tokens.findPending(TokenPurpose.PASSWORD_RESET, NOW)).thenReturn(resets);

        assertThat(service.pendingInvitations()).isSameAs(invitations);
        assertThat(service.pendingPasswordResets()).isSameAs(resets);
    }

    @Test
    void aRedeemableLinkNamesItsTarget() {
        String raw = new TokenCodec().newToken();
        String hash = TokenCodec.hash(raw);
        when(tokens.isRedeemable(hash, TokenPurpose.PASSWORD_RESET, NOW)).thenReturn(true);
        when(tokens.findByTokenHash(hash))
                .thenReturn(java.util.Optional.of(AccountToken.passwordReset(hash, 42L, 7L, NOW, NOW)));

        assertThat(service.redeemableTarget(raw, TokenPurpose.PASSWORD_RESET)).contains(42L);
    }

    @Test
    void aLinkThatCannotBeRedeemedHasNoTargetAndIsNotLookedUp() {
        String raw = new TokenCodec().newToken();
        when(tokens.isRedeemable(TokenCodec.hash(raw), TokenPurpose.PASSWORD_RESET, NOW)).thenReturn(false);

        assertThat(service.redeemableTarget(raw, TokenPurpose.PASSWORD_RESET)).isEmpty();
        verify(tokens, never()).findByTokenHash(anyString());
    }

    @Test
    void anInvitationHasNoTargetEvenWhenRedeemable() {
        String raw = new TokenCodec().newToken();
        String hash = TokenCodec.hash(raw);
        when(tokens.isRedeemable(hash, TokenPurpose.INVITATION, NOW)).thenReturn(true);
        when(tokens.findByTokenHash(hash))
                .thenReturn(java.util.Optional.of(AccountToken.invitation(hash, 7L, null, NOW, NOW)));

        assertThat(service.redeemableTarget(raw, TokenPurpose.INVITATION)).isEmpty();
    }

    @Test
    void implausibleTokensHaveNoTargetAndNeverTouchTheRepository() {
        assertThat(service.redeemableTarget(null, TokenPurpose.PASSWORD_RESET)).isEmpty();
        assertThat(service.redeemableTarget("  ", TokenPurpose.PASSWORD_RESET)).isEmpty();
        assertThat(service.redeemableTarget("x".repeat(129), TokenPurpose.PASSWORD_RESET)).isEmpty();
        verifyNoInteractions(tokens);
    }
}
