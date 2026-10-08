package com.misfinanzas.expensetracker.support;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;

import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.repository.TransactionRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Persists real accounts so financial rows can reference them (user_id has a foreign key). */
public final class Owners {

    private Owners() {
    }

    /** Saves an enabled USER with the given email and returns its generated id. */
    public static long create(UserRepository users, String email) {
        return users.saveAndFlush(new User(email, "$2a$10$hash", UserRole.USER, Instant.parse("2026-10-08T10:00:00Z")))
                .getId();
    }

    /** Every transaction of the user, whatever its date. */
    public static List<Transaction> transactionsOf(TransactionRepository transactions, long userId) {
        return transactions.findByUserIdAndDateBetweenOrderByDateDescIdDesc(userId, LocalDate.of(1900, 1, 1),
                LocalDate.of(2999, 12, 31));
    }
}
