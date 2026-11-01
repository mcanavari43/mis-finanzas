package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {

    /** Exact match: callers pass the email already trimmed and lower-cased. */
    Optional<User> findByEmail(String email);

    /** Stamps the moment of a successful login. */
    @Transactional
    @Modifying
    @Query("update User u set u.lastLoginAt = :at where u.id = :id")
    int recordLogin(@Param("id") long id, @Param("at") Instant at);

    /** The insights tone stored for the account; empty when the id is unknown. */
    @Query("select u.tone from User u where u.id = :id")
    Optional<String> findToneById(@Param("id") long id);

    /** Stores the insights tone (the database CHECK rejects anything but passive/normal/angry). */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update User u set u.tone = :tone where u.id = :id")
    int updateTone(@Param("id") long id, @Param("tone") String tone);

    /** The default currency the account chose; empty when it is "automatic" (NULL) or the id is unknown. */
    @Query("select u.defaultCurrency from User u where u.id = :id")
    Optional<String> findDefaultCurrencyById(@Param("id") long id);

    /** Stores the default currency, or clears it back to "automatic" with {@code null} (the caller validates it). */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update User u set u.defaultCurrency = :currency where u.id = :id")
    int updateDefaultCurrency(@Param("id") long id, @Param("currency") String currency);

    /**
     * The enabled accounts of the role, row-locked until the transaction ends and always in id order
     * (so two transactions lock them in the same order). The last-admin guard reads this before it
     * disables anyone: concurrent disables serialise here.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<User> findByRoleAndEnabledTrueOrderByIdAsc(UserRole role);

    /**
     * The account row, locked until the transaction ends. Token creation and ingest take it first, so one user's
     * concurrent requests serialise here.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<User> findForUpdateById(Long id);

    /** Enables or disables an account; callers revoke the sessions of a disabled one. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update User u set u.enabled = :enabled where u.id = :id")
    int updateEnabled(@Param("id") long id, @Param("enabled") boolean enabled);

    /**
     * Stores a new password hash the user chose and clears the admin-reset marker (the caller has validated
     * the password and revokes the sessions).
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update User u set u.passwordHash = :hash, u.passwordResetByAdminAt = null where u.id = :id")
    int updatePasswordHash(@Param("id") long id, @Param("hash") String hash);

    /** Stores a new password hash and records that it was set through a link the administrator issued. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update User u set u.passwordHash = :hash, u.passwordResetByAdminAt = :at where u.id = :id")
    int updatePasswordHashByAdminReset(@Param("id") long id, @Param("hash") String hash, @Param("at") Instant at);

    /** When the account's password was last reset through an admin-issued link; empty when never (or unknown id). */
    @Query("select u.passwordResetByAdminAt from User u where u.id = :id")
    Optional<Instant> findPasswordResetByAdminAtById(@Param("id") long id);
}
