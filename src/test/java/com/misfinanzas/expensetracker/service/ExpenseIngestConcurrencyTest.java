package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.support.ExpenseIngestRaces;
import org.springframework.boot.test.context.SpringBootTest;

/** The shared ingest races on H2, in the default suite. The PostgreSQL twin is {@code ExpenseIngestConcurrencyPostgresIT}. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ExpenseIngestConcurrency;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class ExpenseIngestConcurrencyTest extends ExpenseIngestRaces {
}
