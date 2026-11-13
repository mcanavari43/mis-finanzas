package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.repository.IngestTokenRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

/**
 * Stores an expense posted by a phone automation (spec R12-R16), once.
 *
 * <p>Everything for one request runs in one database transaction that starts by locking the owner's {@code users}
 * row, so simultaneous requests of the same user, whichever tokens they carry, are handled one after another: the
 * second one finds the first one's row. The token is checked again after the lock, because the authentication
 * filter ran before it and a revocation may have landed since.
 *
 * <p>A repeated request is recognised by its idempotency key (unique per user, whatever the time elapsed) or,
 * without a key, by the same normalized merchant, amount, currency and date within {@value #WINDOW_SECONDS}
 * seconds. The note is deliberately not compared: a changing note must not defeat the check.
 *
 * <p>{@link #ingest} is not transactional itself: a failed attempt has to roll back and the retry needs a clean
 * transaction and persistence context. Do not call it from inside a transaction.
 */
public class ExpenseIngestService {

    static final long WINDOW_SECONDS = 120;

    private final TransactionService transactions;
    private final TransactionRepository transactionRepository;
    private final IngestTokenRepository tokens;
    private final UserRepository users;
    private final CategoryNormalizer categories;
    private final DefaultCurrencyService preferences;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public ExpenseIngestService(TransactionService transactions, TransactionRepository transactionRepository,
                                IngestTokenRepository tokens, UserRepository users, CategoryNormalizer categories,
                                DefaultCurrencyService preferences, PlatformTransactionManager transactionManager,
                                Clock clock) {
        this.transactions = transactions;
        this.transactionRepository = transactionRepository;
        this.tokens = tokens;
        this.users = users;
        this.categories = categories;
        this.preferences = preferences;
        this.transaction = new TransactionTemplate(transactionManager);
        // A retry must not join a caller's transaction: after a failure that one is rollback-only.
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    /**
     * Creates the expense, or returns the one that already exists for it.
     *
     * <p>Tried twice at most: a unique-key violation (a request with the same key committed first) and a lock
     * failure (the row lock timed out or lost a deadlock) are both worth one more try in a new transaction, where
     * the first request's row is now visible. A second failure of either kind propagates.
     *
     * @throws IngestTokenRevokedException when the token was revoked or its owner removed or disabled meanwhile
     * @throws AmountRejectedException     for a currency that is invalid or ambiguous
     */
    public IngestResult ingest(IngestIdentity who, IngestExpense expense) {
        try {
            return attempt(who, expense);
        } catch (DataIntegrityViolationException | PessimisticLockingFailureException e) {
            return attempt(who, expense);
        }
    }

    private IngestResult attempt(IngestIdentity who, IngestExpense expense) {
        return transaction.execute(status -> {
            long userId = who.userId();
            requireStillValid(who);
            String currency = IngestCurrency.resolve(expense.amount(), expense.currency(),
                    preferences.preference(userId).orElse(null), who.zone());
            Instant now = clock.instant();
            LocalDate date = expense.date() != null ? expense.date() : LocalDate.ofInstant(now, who.zone());
            String merchantKey = CategoryNormalizer.normalize(expense.merchant());
            Optional<Transaction> existing = expense.idempotencyKey() != null
                    ? transactionRepository.findByUserIdAndIngestKey(userId, expense.idempotencyKey())
                    : transactionRepository.findIngestedSince(userId, merchantKey, expense.amount().value(), currency,
                            date, now.minus(Duration.ofSeconds(WINDOW_SECONDS))).stream().findFirst();
            if (existing.isPresent()) {
                return resultOf(existing.get(), false);
            }
            TransactionCommand command = commandFor(userId, who, expense, currency, date);
            return resultOf(transactions.saveIngested(userId, command, expense.idempotencyKey(), merchantKey, now),
                    true);
        });
    }

    /** Locks the owner, then re-reads the token: both must still be good. */
    private void requireStillValid(IngestIdentity who) {
        boolean ownerEnabled = users.findForUpdateById(who.userId()).filter(owner -> owner.isEnabled()).isPresent();
        if (!ownerEnabled || tokens.findByIdAndUserId(who.tokenId(), who.userId())
                .filter(token -> token.isActive()).isEmpty()) {
            throw new IngestTokenRevokedException();
        }
    }

    /** The user's existing "uncategorized" category (either language, the token's first), else a new one. */
    private TransactionCommand commandFor(long userId, IngestIdentity who, IngestExpense expense, String currency,
                                          LocalDate date) {
        Optional<Category> existing = DefaultCategories.uncategorizedNames(who.lang()).stream()
                .map(name -> categories.existing(userId, name))
                .flatMap(Optional::stream)
                .findFirst();
        return existing
                .map(category -> new TransactionCommand(expense.amount().value(), currency, date, expense.concept(),
                        category.getId(), null))
                .orElseGet(() -> new TransactionCommand(expense.amount().value(), currency, date, expense.concept(),
                        DefaultCategories.uncategorizedFor(who.lang())));
    }

    private static IngestResult resultOf(Transaction row, boolean created) {
        return new IngestResult(row.getId(), created, row.getAmount(), row.getCurrency(), row.getDate());
    }
}
