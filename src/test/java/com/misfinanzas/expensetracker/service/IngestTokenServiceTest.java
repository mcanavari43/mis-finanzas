package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.IngestToken;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.repository.IngestTokenLookupRepository;
import com.misfinanzas.expensetracker.repository.IngestTokenRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.TokenCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class IngestTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-20T12:00:00Z");
    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Europe/Rome");
    private static final ZoneId BUENOS_AIRES = ZoneId.of("America/Argentina/Buenos_Aires");

    private final IngestTokenRepository tokens = mock(IngestTokenRepository.class);
    private final IngestTokenLookupRepository lookup = mock(IngestTokenLookupRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private IngestTokenService service;

    @BeforeEach
    void setUp() {
        service = new IngestTokenService(tokens, lookup, users, new TokenCodec(), mock(PlatformTransactionManager.class),
                Clock.fixed(NOW, ZoneOffset.UTC), DEFAULT_ZONE);
        when(users.findForUpdateById(7L)).thenReturn(Optional.of(mock(User.class)));
        when(tokens.save(any())).thenAnswer(call -> {
            IngestToken row = call.getArgument(0);
            ReflectionTestUtils.setField(row, "id", 42L);
            return row;
        });
    }

    private IngestToken saved() {
        ArgumentCaptor<IngestToken> captor = ArgumentCaptor.forClass(IngestToken.class);
        verify(tokens).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void createsAFortyThreeCharacterSecretAndStoresOnlyItsHash() {
        IngestTokenService.Created created = service.create(7L, "My phone", Locale.forLanguageTag("es"), BUENOS_AIRES);

        assertThat(created.id()).isEqualTo(42L);
        assertThat(created.rawToken()).matches("[A-Za-z0-9_-]{43}");
        IngestToken row = saved();
        assertThat(row.getTokenHash()).isEqualTo(TokenCodec.hash(created.rawToken())).hasSize(64);
        assertThat(row.getTokenHash()).doesNotContain(created.rawToken());
        assertThat(row.toString()).doesNotContain(created.rawToken());
        assertThat(created.toString()).doesNotContain(created.rawToken());
        assertThat(row.getUserId()).isEqualTo(7L);
        assertThat(row.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void trimsTheLabel() {
        service.create(7L, "  My phone \t", Locale.forLanguageTag("es"), BUENOS_AIRES);

        assertThat(saved().getLabel()).isEqualTo("My phone");
    }

    @Test
    void acceptsALabelOfExactlySixtyCharacters() {
        service.create(7L, "x".repeat(60), Locale.forLanguageTag("es"), BUENOS_AIRES);

        assertThat(saved().getLabel()).hasSize(60);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\t"})
    void aBlankLabelIsRejected(String label) {
        assertThatThrownBy(() -> service.create(7L, label, Locale.forLanguageTag("es"), BUENOS_AIRES))
                .isInstanceOf(IngestTokenRejectedException.class)
                .extracting("messageKey").isEqualTo("settings.ingest.label.invalid");

        verifyNoInteractions(tokens);
    }

    @Test
    void aLabelOverSixtyCharactersIsRejected() {
        assertThatThrownBy(() -> service.create(7L, "x".repeat(61), Locale.forLanguageTag("es"), BUENOS_AIRES))
                .isInstanceOf(IngestTokenRejectedException.class)
                .extracting("messageKey").isEqualTo("settings.ingest.label.invalid");
    }

    @Test
    void refusesTheSixthActiveTokenButAllowsTheFifth() {
        when(tokens.countByUserIdAndRevokedAtIsNull(7L)).thenReturn(4L);
        service.create(7L, "fifth", Locale.forLanguageTag("es"), BUENOS_AIRES);
        verify(tokens).save(any());

        when(tokens.countByUserIdAndRevokedAtIsNull(7L)).thenReturn(5L);
        assertThatThrownBy(() -> service.create(7L, "sixth", Locale.forLanguageTag("es"), BUENOS_AIRES))
                .isInstanceOf(IngestTokenRejectedException.class)
                .extracting("messageKey").isEqualTo("settings.ingest.limit");
    }

    @Test
    void locksTheUserRowBeforeCountingAndInserting() {
        service.create(7L, "My phone", Locale.forLanguageTag("es"), BUENOS_AIRES);

        InOrder order = inOrder(users, tokens);
        order.verify(users).findForUpdateById(7L);
        order.verify(tokens).countByUserIdAndRevokedAtIsNull(7L);
        order.verify(tokens).save(any());
    }

    @Test
    void anUnknownUserCannotCreateATokenAndNothingIsInserted() {
        when(users.findForUpdateById(9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(9L, "My phone", Locale.forLanguageTag("es"), BUENOS_AIRES))
                .isInstanceOf(IngestTokenRejectedException.class);

        verify(tokens, never()).save(any());
    }

    @Test
    void snapshotsTheLanguageWhenItIsSpanishOrItalianAndFallsBackToSpanishOtherwise() {
        service.create(7L, "it", Locale.ITALIAN, BUENOS_AIRES);
        service.create(7L, "en", Locale.ENGLISH, BUENOS_AIRES);

        ArgumentCaptor<IngestToken> captor = ArgumentCaptor.forClass(IngestToken.class);
        verify(tokens, org.mockito.Mockito.times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(IngestToken::getLang).containsExactly("it", "es");
    }

    @Test
    void snapshotsTheZoneAndStoresTheDefaultZoneWhenThereIsNone() {
        service.create(7L, "with zone", Locale.forLanguageTag("es"), BUENOS_AIRES);
        service.create(7L, "no zone", Locale.forLanguageTag("es"), null);

        ArgumentCaptor<IngestToken> captor = ArgumentCaptor.forClass(IngestToken.class);
        verify(tokens, org.mockito.Mockito.times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(IngestToken::getZoneId)
                .containsExactly("America/Argentina/Buenos_Aires", "Europe/Rome");
    }

    @Test
    void revokingATokenOfAnotherUserIsRefusedAndRevokesNothing() {
        when(tokens.findByIdAndUserId(5L, 7L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.revoke(7L, 5L))
                .isInstanceOf(java.util.NoSuchElementException.class);

        verify(tokens, never()).revoke(anyLong(), anyLong(), any());
    }

    @Test
    void revokingAnOwnTokenStampsTheMoment() {
        when(tokens.findByIdAndUserId(5L, 7L)).thenReturn(Optional.of(token("My phone", "es", "Europe/Rome")));

        service.revoke(7L, 5L);

        verify(tokens).revoke(5L, 7L, NOW);
    }

    @Test
    void listsTheTokensOfTheUser() {
        IngestToken token = token("My phone", "es", "Europe/Rome");
        when(tokens.listByUserId(7L)).thenReturn(List.of(token));

        assertThat(service.all(7L)).containsExactly(token);
    }

    @Test
    void authenticateReturnsTheIdentityAndTouchesTheToken() {
        IngestToken row = token("My phone", "it", "America/Argentina/Buenos_Aires");
        when(lookup.findActiveByHash(TokenCodec.hash("secret"))).thenReturn(Optional.of(row));

        IngestIdentity identity = service.authenticate("secret").orElseThrow();

        assertThat(identity.userId()).isEqualTo(7L);
        assertThat(identity.tokenId()).isEqualTo(11L);
        assertThat(identity.lang().getLanguage()).isEqualTo("it");
        assertThat(identity.zone()).isEqualTo(BUENOS_AIRES);
        verify(lookup).touch(11L, NOW);
    }

    @Test
    void identifyReturnsTheIdentityWithoutTouchingAndMarkUsedTouches() {
        when(lookup.findActiveByHash(TokenCodec.hash("secret")))
                .thenReturn(Optional.of(token("My phone", "it", "America/Argentina/Buenos_Aires")));

        IngestIdentity identity = service.identify("secret").orElseThrow();

        assertThat(identity.tokenId()).isEqualTo(11L);
        assertThat(identity.zone()).isEqualTo(BUENOS_AIRES);
        verify(lookup, never()).touch(anyLong(), any());

        service.markUsed(identity);

        verify(lookup).touch(11L, NOW);
    }

    @Test
    void identifyOfAnUnknownOrOversizedSecretIsEmpty() {
        when(lookup.findActiveByHash(any())).thenReturn(Optional.empty());

        assertThat(service.identify("unknown")).isEmpty();
        assertThat(service.identify(null)).isEmpty();
        assertThat(service.identify("x".repeat(129))).isEmpty();
        verify(lookup, never()).touch(anyLong(), any());
    }

    @Test
    void authenticateFallsBackToTheDefaultZoneWhenTheStoredOneNoLongerParses() {
        when(lookup.findActiveByHash(TokenCodec.hash("secret")))
                .thenReturn(Optional.of(token("My phone", "es", "Mars/Olympus_Mons")));

        assertThat(service.authenticate("secret").orElseThrow().zone()).isEqualTo(DEFAULT_ZONE);
    }

    @Test
    void anUnknownOrRevokedSecretAuthenticatesNothingAndTouchesNothing() {
        when(lookup.findActiveByHash(any())).thenReturn(Optional.empty());

        assertThat(service.authenticate("unknown")).isEmpty();

        verify(lookup, never()).touch(anyLong(), any());
    }

    @Test
    void anAbsentOrOversizedSecretIsRejectedBeforeHashing() {
        assertThat(service.authenticate(null)).isEmpty();
        assertThat(service.authenticate("")).isEmpty();
        assertThat(service.authenticate("x".repeat(129))).isEmpty();

        verifyNoInteractions(lookup);
    }

    private static IngestToken token(String label, String lang, String zone) {
        IngestToken row = new IngestToken(7L, "h".repeat(64), label, lang, zone, NOW.minusSeconds(60));
        ReflectionTestUtils.setField(row, "id", 11L);
        return row;
    }
}
