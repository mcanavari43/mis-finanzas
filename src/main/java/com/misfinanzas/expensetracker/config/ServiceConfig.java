package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.repository.CategoryBudgetRepository;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.service.BudgetService;
import com.misfinanzas.expensetracker.service.CategoryNormalizer;
import com.misfinanzas.expensetracker.service.TransactionService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the plain (non-annotated) application services as Spring beans.
 *
 * <p>{@link CategoryNormalizer} and {@link TransactionService} are
 * deliberately framework-agnostic classes (constructor injection only, no
 * {@code @Service} annotation) so they stay easily unit-testable with plain
 * Mockito, as established in PR3. This configuration is the only place that
 * wires them into the Spring context for the web layer to consume.
 */
@Configuration
public class ServiceConfig {

    @Bean
    public CategoryNormalizer categoryNormalizer(CategoryRepository categoryRepository) {
        return new CategoryNormalizer(categoryRepository);
    }

    @Bean
    public BudgetService budgetService(CategoryBudgetRepository budgetRepository,
                                       CategoryRepository categoryRepository) {
        return new BudgetService(budgetRepository, categoryRepository);
    }

    @Bean
    public TransactionService transactionService(TransactionRepository transactionRepository,
                                                  CategoryNormalizer categoryNormalizer) {
        return new TransactionService(transactionRepository, categoryNormalizer);
    }
}
