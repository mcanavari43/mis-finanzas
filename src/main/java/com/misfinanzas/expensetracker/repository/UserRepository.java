package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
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
}
