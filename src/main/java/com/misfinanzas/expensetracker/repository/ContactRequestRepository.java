package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.ContactRequest;
import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.Optional;

/** The "Quiero usarla" requests. Not tenant data: they belong to no account and only the admin reads them. */
public interface ContactRequestRepository extends Repository<ContactRequest, Long> {

    ContactRequest save(ContactRequest request);

    Optional<ContactRequest> findById(Long id);

    /** Newest first, bounded so a flood of requests cannot make the admin page unbounded. */
    List<ContactRequest> findTop200ByOrderByCreatedAtDescIdDesc();

    long countByHandledAtIsNull();

    void delete(ContactRequest request);
}
