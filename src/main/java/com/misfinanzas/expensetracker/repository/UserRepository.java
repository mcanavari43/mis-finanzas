package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {

    /** Exact match: callers pass the email already trimmed and lower-cased. */
    Optional<User> findByEmail(String email);
}
