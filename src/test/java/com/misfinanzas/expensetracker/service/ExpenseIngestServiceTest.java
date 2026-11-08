package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.IngestToken;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.repository.IngestTokenRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ExpenseIngestServiceTest {

    private static final long USER = 7L;
    private static final long TOKEN = 42L;
    private static final Instant NOW = Instant.parse("2026-10-20T12:00:00Z");
    private static final ZoneId ROME = ZoneId.of("Europe/Rome");
    private static final ZoneId BUENOS_AIRES = ZoneId.of("America/Argentina/Buenos_Aires");
    private static final Locale ES = Locale.forLanguageTag("es");
    private static final Locale IT = Locale.forLanguageTag("it");

    private final TransactionService transactions = mock(TransactionService.class);
    private final TransactionRepository transactionRepository = mock(TransactionRepository.class);
    private final IngestTokenRepository tokens = mock(IngestTokenRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final CategoryNormalizer categories = mock(CategoryNormalizer.class);
    private final DefaultCurrencyService preferences = mock(DefaultCurrencyService.class);
    private final User user = mock(User.class);
    private final IngestToken token = mock(IngestToken.class);
    private Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @BeforeEach
    void setUp() {
        when(users.findForUpdateById(USER)).thenReturn(Optional.of(user));
        when(user.isEnabled()).thenReturn(true);
        when(tokens.findByIdAndUserId(TOKEN, USER)).thenReturn(Optional.of(token));
        when(token.isActive()).thenReturn(true);
        when(preferences.preference(USER)).thenReturn(Optional.empty());
        when(transactionRepository.findByUserIdAndIngestKey(eq(USER), any())).thenReturn(Optional.empty());
        when(transactionRepository.findIngestedSince(eq(USER), any(), any(), any(), any(), any())).thenReturn(List.of());
        when(categories.existing(eq(USER), any())).thenReturn(Optional.empty());
        when(transactions.saveIngested(eq(USER), any(), any(), any(), any())).thenAnswer(call -> {
            TransactionCommand cmd = call.getArgument(1);
            Transaction row = Transaction.ingested(USER, cmd.amount(), cmd.currency(), cmd.date(), cmd.concept(), null,
                    call.getArgument(2), call.getArgument(3), call.getArgument(4));
            ReflectionTestUtils.setField(row, "id", 100L);
            return row;
        });
    }

    private ExpenseIngestService service() {
        return new ExpenseIngestService(transactions, transactionRepository, tokens, users, categories, preferences,
                mock(PlatformTransactionManager.class), clock);
    }

    private static IngestIdentity who(Locale lang, ZoneId zone) {
        return new IngestIdentity(USER, TOKEN, lang, zone);
    }

    private static IngestExpense expense(String amount, String merchant, String note, LocalDate date, String key) {
        return new IngestExpense(AmountParser.parseText(amount), null, merchant, date, note, key);
    }

    private static IngestExpense expense() {
        return expense("12,50", "Mercadona", null, null, null);
    }

    private static Transaction existing(long id) {
        Transaction row = Transaction.ingested(USER, new BigDecimal("12.50"), "EUR", LocalDate.of(2026, 10, 20),
                "Mercadona", null, "k", "mercadona", NOW.minusSeconds(30));
        ReflectionTestUtils.setField(row, "id", id);
        return row;
    }

    private TransactionCommand savedCommand() {
        ArgumentCaptor<TransactionCommand> captor = ArgumentCaptor.forClass(TransactionCommand.class);
        verify(transactions).saveIngested(eq(USER), captor.capture(), any(), any(), any());
        return captor.getValue();
    }

    @Test
    void createsTheExpenseAfterLockingTheOwnerCheckingTheTokenAndReadingThePreference() {
        IngestResult result = service().ingest(who(ES, ROME), expense());

        assertThat(result).isEqualTo(new IngestResult(100L, true, new BigDecimal("12.50"), "EUR",
                LocalDate.of(2026, 10, 20)));
        InOrder order = inOrder(users, tokens, preferences, transactionRepository, transactions);
        order.verify(users).findForUpdateById(USER);
        order.verify(tokens).findByIdAndUserId(TOKEN, USER);
        order.verify(preferences).preference(USER);
        order.verify(transactionRepository).findIngestedSince(eq(USER), any(), any(), any(), any(), any());
        order.verify(transactions).saveIngested(eq(USER), any(), any(), any(), any());
    }

    @Test
    void storesTheMerchantKeyTheClockInstantAndTheConceptOnTheRow() {
        service().ingest(who(ES, ROME), expense("12,50", "Café Ñu", "weekly", null, null));

        ArgumentCaptor<TransactionCommand> command = ArgumentCaptor.forClass(TransactionCommand.class);
        verify(transactions).saveIngested(eq(USER), command.capture(), eq(null), eq("cafe ñu"), eq(NOW));
        assertThat(command.getValue().concept()).isEqualTo("Café Ñu - weekly");
        assertThat(command.getValue().amount()).isEqualByComparingTo("12.50");
    }

    @Test
    void aRevokedTokenIsRefusedAfterTheLockWithoutReadingAnythingElse() {
        when(token.isActive()).thenReturn(false);

        assertThatThrownBy(() -> service().ingest(who(ES, ROME), expense()))
                .isInstanceOf(IngestTokenRevokedException.class);

        verify(users).findForUpdateById(USER);
        verifyNoInteractions(preferences, transactionRepository, transactions);
    }

    @Test
    void aMissingTokenARemovedOwnerAndADisabledOwnerAreAllRefused() {
        when(tokens.findByIdAndUserId(TOKEN, USER)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service().ingest(who(ES, ROME), expense()))
                .isInstanceOf(IngestTokenRevokedException.class);

        when(user.isEnabled()).thenReturn(false);
        assertThatThrownBy(() -> service().ingest(who(ES, ROME), expense()))
                .isInstanceOf(IngestTokenRevokedException.class);

        when(users.findForUpdateById(USER)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service().ingest(who(ES, ROME), expense()))
                .isInstanceOf(IngestTokenRevokedException.class);

        verifyNoInteractions(transactions);
    }

    @Test
    void anIdempotencyKeyThatExistsReturnsTheStoredRowWithoutTheWindowOrAWrite() {
        when(transactionRepository.findByUserIdAndIngestKey(USER, "k")).thenReturn(Optional.of(existing(55L)));

        IngestResult result = service().ingest(who(ES, ROME), expense("99,99", "Other", null, null, "k"));

        assertThat(result).isEqualTo(new IngestResult(55L, false, new BigDecimal("12.50"), "EUR",
                LocalDate.of(2026, 10, 20)));
        verify(transactionRepository, never()).findIngestedSince(anyLong(), any(), any(), any(), any(), any());
        verify(transactions, never()).saveIngested(anyLong(), any(), any(), any(), any());
    }

    @Test
    void aNewIdempotencyKeyCreatesTheRowWithoutConsultingTheWindow() {
        IngestResult result = service().ingest(who(ES, ROME), expense("12,50", "Mercadona", null, null, "k2"));

        assertThat(result.created()).isTrue();
        verify(transactions).saveIngested(eq(USER), any(), eq("k2"), eq("mercadona"), eq(NOW));
        verify(transactionRepository, never()).findIngestedSince(anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void withoutAKeyTheWindowIsTwoMinutesOnTheNormalizedMerchantAndIgnoresTheNote() {
        when(transactionRepository.findIngestedSince(eq(USER), any(), any(), any(), any(), any()))
                .thenReturn(List.of(existing(55L)));

        IngestResult result = service().ingest(who(ES, ROME), expense("12,50", "  MERCADONA ", "a different note",
                null, null));

        assertThat(result.id()).isEqualTo(55L);
        assertThat(result.created()).isFalse();
        verify(transactionRepository).findIngestedSince(USER, "mercadona", new BigDecimal("12.50"), "EUR",
                LocalDate.of(2026, 10, 20), NOW.minusSeconds(120));
        verify(transactions, never()).saveIngested(anyLong(), any(), any(), any(), any());
    }

    @Test
    void aDifferentDateOrAmountLooksUpADifferentWindow() {
        service().ingest(who(ES, ROME), expense("12,50", "Mercadona", null, LocalDate.of(2026, 10, 1), null));
        service().ingest(who(ES, ROME), expense("13,00", "Mercadona", null, null, null));

        verify(transactionRepository).findIngestedSince(eq(USER), eq("mercadona"), eq(new BigDecimal("12.50")),
                eq("EUR"), eq(LocalDate.of(2026, 10, 1)), any());
        verify(transactionRepository).findIngestedSince(eq(USER), eq("mercadona"), eq(new BigDecimal("13.00")),
                eq("EUR"), eq(LocalDate.of(2026, 10, 20)), any());
    }

    @Test
    void theMissingDateIsTodayInTheTokenZoneAndNotInTheDefaultOne() {
        // 02:30 UTC on the 21st: still the 20th in Buenos Aires, already the 21st in Rome.
        clock = Clock.fixed(Instant.parse("2026-10-21T02:30:00Z"), ZoneOffset.UTC);

        assertThat(service().ingest(who(ES, BUENOS_AIRES), expense()).date()).isEqualTo(LocalDate.of(2026, 10, 20));
        assertThat(service().ingest(who(ES, ROME), expense()).date()).isEqualTo(LocalDate.of(2026, 10, 21));
    }

    @Test
    void anExplicitDateIsKeptAsSent() {
        IngestResult result = service().ingest(who(ES, ROME), expense("5", "Bar", null, LocalDate.of(2999, 1, 1), null));

        assertThat(result.date()).isEqualTo(LocalDate.of(2999, 1, 1));
    }

    @Test
    void theDefaultCurrencyFollowsThePreferenceThenTheTokenZone() {
        assertThat(service().ingest(who(ES, BUENOS_AIRES), expense()).currency()).isEqualTo("ARS");
        assertThat(service().ingest(who(ES, ROME), expense()).currency()).isEqualTo("EUR");

        when(preferences.preference(USER)).thenReturn(Optional.of("USD"));
        assertThat(service().ingest(who(ES, BUENOS_AIRES), expense()).currency()).isEqualTo("USD");
    }

    @Test
    void anAmbiguousCurrencyIsRejectedBeforeAnyWrite() {
        assertThatThrownBy(() -> service().ingest(who(ES, ROME), expense("$12.50", "Bar", null, null, null)))
                .isInstanceOfSatisfying(AmountRejectedException.class,
                        e -> assertThat(e.getCode()).isEqualTo("ambiguous_amount"));

        verify(transactions, never()).saveIngested(anyLong(), any(), any(), any(), any());
    }

    @Test
    void theUncategorizedCategoryIsCreatedInTheTokenLanguage() {
        service().ingest(who(ES, ROME), expense());
        assertThat(savedCommand().newCategoryName()).isEqualTo("Sin categoría");
        assertThat(savedCommand().categoryId()).isNull();
    }

    @Test
    void theItalianTokenGetsTheItalianName() {
        service().ingest(who(IT, ROME), expense());
        assertThat(savedCommand().newCategoryName()).isEqualTo("Senza categoria");
    }

    @Test
    void anExistingUncategorizedCategoryInEitherLanguageIsReusedTheTokenLanguageFirst() {
        Category spanish = category(11L, "Sin categoría");
        Category italian = category(12L, "Senza categoria");
        when(categories.existing(USER, "Senza categoria")).thenReturn(Optional.of(italian));

        service().ingest(who(ES, ROME), expense());
        assertThat(savedCommand().categoryId()).isEqualTo(12L);

        when(categories.existing(USER, "Sin categoría")).thenReturn(Optional.of(spanish));
        service().ingest(who(ES, ROME), expense());
        verify(transactions, times(2)).saveIngested(eq(USER), any(), any(), any(), any());
        ArgumentCaptor<TransactionCommand> all = ArgumentCaptor.forClass(TransactionCommand.class);
        verify(transactions, times(2)).saveIngested(eq(USER), all.capture(), any(), any(), any());
        assertThat(all.getAllValues().get(1).categoryId()).isEqualTo(11L);
    }

    private static Category category(long id, String name) {
        Category category = new Category(USER, name, CategoryNormalizer.normalize(name));
        ReflectionTestUtils.setField(category, "id", id);
        return category;
    }

    @Test
    void aUniqueKeyViolationIsRetriedOnceAndThenSeesTheRowThatWon() {
        when(transactions.saveIngested(eq(USER), any(), eq("k"), any(), any()))
                .thenThrow(new DataIntegrityViolationException("uk_transactions_user_ingest_key"));
        when(transactionRepository.findByUserIdAndIngestKey(USER, "k")).thenReturn(Optional.empty(),
                Optional.of(existing(55L)));

        IngestResult result = service().ingest(who(ES, ROME), expense("12,50", "Mercadona", null, null, "k"));

        assertThat(result.id()).isEqualTo(55L);
        assertThat(result.created()).isFalse();
        verify(users, times(2)).findForUpdateById(USER);
    }

    @Test
    void lockFailuresAreRetriedOnce() {
        when(users.findForUpdateById(USER)).thenThrow(new CannotAcquireLockException("lock timeout"))
                .thenReturn(Optional.of(user));
        assertThat(service().ingest(who(ES, ROME), expense()).created()).isTrue();
        verify(users, times(2)).findForUpdateById(USER);
    }

    @Test
    void anyPessimisticLockingFailureIsRetriedToo() {
        when(users.findForUpdateById(USER)).thenThrow(new PessimisticLockingFailureException("deadlock"))
                .thenReturn(Optional.of(user));
        assertThat(service().ingest(who(ES, ROME), expense()).created()).isTrue();
    }

    @Test
    void aSecondFailureOfEitherKindPropagates() {
        when(users.findForUpdateById(USER)).thenThrow(new DataIntegrityViolationException("first"),
                new CannotAcquireLockException("second"));
        assertThatThrownBy(() -> service().ingest(who(ES, ROME), expense()))
                .isInstanceOf(CannotAcquireLockException.class);
        verify(users, times(2)).findForUpdateById(USER);
    }

    @Test
    void twoIntegrityViolationsInARowPropagate() {
        when(users.findForUpdateById(USER)).thenThrow(new DataIntegrityViolationException("first"),
                new DataIntegrityViolationException("second"));
        assertThatThrownBy(() -> service().ingest(who(ES, ROME), expense()))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessage("second");
    }

    @Test
    void otherFailuresAreNotRetried() {
        when(users.findForUpdateById(USER)).thenThrow(new IllegalStateException("boom"));
        assertThatThrownBy(() -> service().ingest(who(ES, ROME), expense())).isInstanceOf(IllegalStateException.class);
        verify(users, times(1)).findForUpdateById(USER);

        assertThatThrownBy(() -> service().ingest(who(ES, ROME), expense("$12.50", "Bar", null, null, null)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void ingestIsNeverTransactionalItself() throws Exception {
        assertThat(ExpenseIngestService.class.isAnnotationPresent(Transactional.class)).isFalse();
        assertThat(ExpenseIngestService.class.getMethod("ingest", IngestIdentity.class, IngestExpense.class)
                .isAnnotationPresent(Transactional.class)).isFalse();
    }
}
