package com.misfinanzas.expensetracker.integration;

import org.junit.jupiter.api.BeforeEach;
import com.misfinanzas.expensetracker.support.Owners;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.domain.Category;
import com.misfinanzas.expensetracker.domain.Transaction;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.extraction.ExtractionResult;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.repository.CategoryRepository;
import com.misfinanzas.expensetracker.repository.TransactionRepository;
import com.misfinanzas.expensetracker.web.TransactionForm;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * End-to-end verification of the receipt capture flow (spec:
 * "Photo-to-Expense Extraction", "Extraction Failure Fallback") through the
 * real {@code ReceiptController -> TransactionService -> TransactionRepository}
 * stack, with only {@link ReceiptExtractionService} mocked (no live vision-provider
 * calls). Confirms the spec's "MUST NOT persist any transaction before
 * explicit user confirmation" rule holds end-to-end for both a successful
 * and an unreadable extraction.
 *
 * <p>Overrides the shared test datasource URL with a DB name unique to this
 * class, so isolation from other {@code @SpringBootTest} classes does not
 * depend on Surefire's default sequential class ordering.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ReceiptUploadConfirmFlowIntegrationTest;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@Transactional
class ReceiptUploadConfirmFlowIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TransactionRepository transactionRepository;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    private long userId;

    @BeforeEach
    void createOwner() {
        userId = Owners.create(userRepository, "owner@example.com");
    }

    @Test
    void successfulExtraction_prefillsConfirmScreen_andPersistsOnlyAfterConfirm() throws Exception {
        when(receiptExtractor.extract(anyLong(), any(), any())).thenReturn(new ExtractionResult(
                "Mercadona", new BigDecimal("42.50"), LocalDate.of(2026, 6, 10),
                "Supermercado", "EUR", 0.92, true));
        MockMultipartFile photo = new MockMultipartFile("photo", "receipt.jpg", "image/jpeg", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10});

        MvcResult uploadResult = mockMvc.perform(multipart("/upload").file(photo).with(csrf()).with(user(TestUsers.principal(userId))))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"))
                .andExpect(model().attribute("unreadableNotice", false))
                .andReturn();
        TransactionForm prefilled = (TransactionForm) uploadResult.getModelAndView().getModel().get("form");
        assertThat(prefilled.getAmount()).isEqualByComparingTo("42.50");
        assertThat(prefilled.getCurrency()).isEqualTo("EUR");
        assertThat(prefilled.getDate()).isEqualTo(LocalDate.of(2026, 6, 10));
        assertThat(prefilled.getConcept()).isEqualTo("Mercadona");
        assertThat(prefilled.getCategoryId()).as("the user has no such category yet").isNull();
        assertThat(prefilled.getNewCategory()).isEqualTo("Supermercado");
        assertThat(Owners.transactionsOf(transactionRepository, userId)).isEmpty();

        mockMvc.perform(post("/confirm").with(csrf()).with(user(TestUsers.principal(userId)))
                        .param("amount", "42.50")
                        .param("currency", "EUR")
                        .param("date", "2026-06-10")
                        .param("concept", "Mercadona")
                        .param("newCategory", "Supermercado"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/dashboard"));

        List<Transaction> persisted = Owners.transactionsOf(transactionRepository, userId);
        assertThat(persisted).hasSize(1);
        Transaction saved = persisted.get(0);
        assertThat(saved.getType()).isEqualTo(TransactionType.EXPENSE);
        assertThat(saved.getAmount()).isEqualByComparingTo("42.50");
        assertThat(saved.getConcept()).isEqualTo("Mercadona");
        assertThat(saved.getCategory().getDisplayName()).isEqualTo("Supermercado");
    }

    @Test
    void unreadableExtraction_rendersEmptyConfirmScreen_andUserCanStillSaveManually() throws Exception {
        when(receiptExtractor.extract(anyLong(), any(), any())).thenReturn(ExtractionResult.unreadable());
        MockMultipartFile photo = new MockMultipartFile("photo", "blurry.jpg", "image/jpeg", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10});

        MvcResult uploadResult = mockMvc.perform(multipart("/upload").file(photo).with(csrf()).with(user(TestUsers.principal(userId))))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"))
                .andExpect(model().attribute("unreadableNotice", true))
                .andReturn();
        TransactionForm emptyForm = (TransactionForm) uploadResult.getModelAndView().getModel().get("form");
        assertThat(emptyForm.getAmount()).isNull();
        assertThat(emptyForm.getDate()).isNull();
        assertThat(emptyForm.getConcept()).isNull();
        assertThat(emptyForm.getCategoryId()).isNull();
        assertThat(emptyForm.getNewCategory()).isNull();
        assertThat(Owners.transactionsOf(transactionRepository, userId)).isEmpty();

        // Extraction failure is never a dead end (spec: "Extraction Failure
        // Fallback") — the same confirm screen renders empty, and the user
        // fills it manually; it saves like any normal expense.
        mockMvc.perform(post("/confirm").with(csrf()).with(user(TestUsers.principal(userId)))
                        .param("amount", "15.00")
                        .param("currency", "EUR")
                        .param("date", "2026-06-11")
                        .param("concept", "Manual entry after unreadable photo")
                        .param("newCategory", "Varios"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/dashboard"));

        List<Transaction> persisted = Owners.transactionsOf(transactionRepository, userId);
        assertThat(persisted).hasSize(1);
        assertThat(persisted.get(0).getConcept()).isEqualTo("Manual entry after unreadable photo");
        assertThat(persisted.get(0).getCategory().getDisplayName()).isEqualTo("Varios");
    }

    @Test
    void aSuggestedCategoryTheUserAlreadyHasIsPreselected_andTheChoiceIsSaved() throws Exception {
        Category groceries = categoryRepository.save(new Category(userId, "Supermercado", "supermercado"));
        when(receiptExtractor.extract(anyLong(), any(), any())).thenReturn(new ExtractionResult(
                "Mercadona", new BigDecimal("42.50"), LocalDate.of(2026, 6, 10),
                "SUPERMERCADO", "EUR", 0.92, true));
        MockMultipartFile photo = new MockMultipartFile("photo", "receipt.jpg", "image/jpeg",
                new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10});

        MvcResult uploadResult = mockMvc.perform(multipart("/upload").file(photo).with(csrf())
                        .with(user(TestUsers.principal(userId))))
                .andExpect(status().isOk())
                .andReturn();
        TransactionForm prefilled = (TransactionForm) uploadResult.getModelAndView().getModel().get("form");
        assertThat(prefilled.getCategoryId()).isEqualTo(groceries.getId());
        assertThat(prefilled.getNewCategory()).isNull();
        assertThat(uploadResult.getResponse().getContentAsString())
                .containsPattern("<option value=\"" + groceries.getId() + "\"[^>]*selected");

        mockMvc.perform(post("/confirm").with(csrf()).with(user(TestUsers.principal(userId)))
                        .param("amount", "42.50").param("currency", "EUR").param("date", "2026-06-10")
                        .param("concept", "Mercadona").param("categoryId", String.valueOf(groceries.getId())))
                .andExpect(status().is3xxRedirection());

        assertThat(Owners.transactionsOf(transactionRepository, userId)).singleElement()
                .satisfies(saved -> assertThat(saved.getCategory().getId()).isEqualTo(groceries.getId()));
    }
}
