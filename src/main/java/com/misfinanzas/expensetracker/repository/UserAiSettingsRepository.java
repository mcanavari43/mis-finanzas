package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.UserAiSettings;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * Per-user AI settings. Like the financial repositories it extends the bare
 * {@link Repository}, so there is no {@code findAll} or {@code findById}: every
 * read and delete names the user. {@code save} writes the entity it is given
 * (callers load it by user id first, or build it from the caller's id).
 */
public interface UserAiSettingsRepository extends Repository<UserAiSettings, Long> {

    UserAiSettings save(UserAiSettings settings);

    Optional<UserAiSettings> findByUserId(long userId);

    @Transactional
    @Modifying
    @Query("delete from UserAiSettings s where s.userId = :userId")
    int deleteByUserId(@Param("userId") long userId);
}
