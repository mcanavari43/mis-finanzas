package com.misfinanzas.expensetracker.integration;

import org.junit.jupiter.api.BeforeEach;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.service.TransactionCommand;
import com.misfinanzas.expensetracker.service.TransactionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end verification of the silent near-duplicate category merge
 * (spec: "Silent Near-Duplicate Category Merge", "Category breakdown stays
 * consistent after merge") through the real
 * {@code TransactionService -> CategoryNormalizer -> CategoryRepository}
 * stack, saving real case/accent/whitespace variants of the same category
 * name rather than mocking the normalizer.
 *
 * <p>Overrides the shared test datasource URL with a DB name unique to this
 * class, so isolation from other {@code @SpringBootTest} classes does not
 * depend on Surefire's default sequential class ordering.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:CategoryMergeIntegrationTest;DB_CLOSE_DELAY=-1")
@Transactional
class CategoryMergeIntegrationTest {

    private static final LocalDate FROM = LocalDate.of(2026, 6, 1);
    private static final LocalDate TO = LocalDate.of(2026, 6, 30);

    @Autowired
    private TransactionService transactionService;

    @Autowired
    private CategoryRepository categoryRepository;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    @Autowired
    private UserRepository userRepository;

    private long userId;

    @BeforeEach
    void createOwner() {
        userId = Owners.create(userRepository, "owner@example.com");
    }

    @Test
    void caseAccentAndWhitespaceVariants_silentlyMergeIntoOneCategory() {
        transactionService.save(userId, TransactionType.EXPENSE, new TransactionCommand(new BigDecimal("30.00"), "EUR",
                LocalDate.of(2026, 6, 10), "Mercadona", "Supermercado"));
        transactionService.save(userId, TransactionType.EXPENSE, new TransactionCommand(new BigDecimal("20.00"), "EUR",
                LocalDate.of(2026, 6, 15), "Carrefour", "SUPERMERCADO "));
        transactionService.save(userId, TransactionType.EXPENSE, new TransactionCommand(new BigDecimal("50.00"), "EUR",
                LocalDate.of(2026, 6, 20), "Dia", "Súpermercado"));

        List<Category> categories = categoryRepository.findByUserIdOrderByDisplayNameAsc(userId);
        assertThat(categories).hasSize(1);
        assertThat(categories.get(0).getDisplayName()).isEqualTo("Supermercado");

        List<TransactionService.CategoryBreakdown> breakdown = transactionService.categoryBreakdown(userId, FROM, TO, "EUR");
        assertThat(breakdown).hasSize(1);
        assertThat(breakdown.get(0).categoryName()).isEqualTo("Supermercado");
        assertThat(breakdown.get(0).amount()).isEqualByComparingTo("100.00");
        assertThat(breakdown.get(0).percentage()).isEqualByComparingTo("100.00");
    }

    @Test
    void distinctCategories_doNotMerge_andBreakdownPercentagesStillSumToExactly100() {
        transactionService.save(userId, TransactionType.EXPENSE, new TransactionCommand(new BigDecimal("10.00"), "EUR",
                LocalDate.of(2026, 6, 10), "Mercadona", "Supermercado"));
        transactionService.save(userId, TransactionType.EXPENSE, new TransactionCommand(new BigDecimal("10.00"), "EUR",
                LocalDate.of(2026, 6, 12), "Farmacia Central", "Farmacia"));
        transactionService.save(userId, TransactionType.EXPENSE, new TransactionCommand(new BigDecimal("10.00"), "EUR",
                LocalDate.of(2026, 6, 20), "Ferreteria Lopez", "Ferreteria"));

        assertThat(categoryRepository.findByUserIdOrderByDisplayNameAsc(userId)).hasSize(3);

        List<TransactionService.CategoryBreakdown> breakdown = transactionService.categoryBreakdown(userId, FROM, TO, "EUR");
        assertThat(breakdown).hasSize(3);
        BigDecimal percentageSum = breakdown.stream()
                .map(TransactionService.CategoryBreakdown::percentage)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(percentageSum).isEqualByComparingTo("100.00");
    }
}
