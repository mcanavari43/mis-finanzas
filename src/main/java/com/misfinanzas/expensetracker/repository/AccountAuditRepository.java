package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.AccountAudit;
import org.springframework.data.repository.Repository;

import java.util.List;

/** The append-only audit trail of admin account actions. There is deliberately no update or delete. */
public interface AccountAuditRepository extends Repository<AccountAudit, Long> {

    AccountAudit save(AccountAudit entry);

    /** The latest entries for the admin Activity list, newest first. */
    List<AccountAudit> findTop50ByOrderByCreatedAtDescIdDesc();
}
