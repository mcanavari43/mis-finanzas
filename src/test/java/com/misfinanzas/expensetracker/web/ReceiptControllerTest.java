package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.DefaultCurrencyService;
import com.misfinanzas.expensetracker.support.TestUsers;
import com.misfinanzas.expensetracker.domain.TransactionType;
import com.misfinanzas.expensetracker.extraction.ExtractionResult;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.service.TransactionCommand;
import com.misfinanzas.expensetracker.service.TransactionService;
import com.misfinanzas.expensetracker.domain.Category;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@WebMvcTest(ReceiptController.class)
@org.springframework.context.annotation.Import(ViewerCurrencyResolver.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
class ReceiptControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DefaultCurrencyService currencyPreference;

    @Autowired
    private ViewerCurrencyResolver viewerCurrency;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    @MockitoBean
    private TransactionService transactionService;

    @MockitoBean
    private RateLimiter rateLimiter;

    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10};
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0};

    @BeforeEach
    void allowUploads() {
        when(rateLimiter.tryAcquire(any(), anyInt(), any())).thenReturn(true);
    }

    @Test
    void getUpload_rendersUploadForm() throws Exception {
        mockMvc.perform(get("/upload").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("upload"));
    }

    @Test
    void getUpload_formCarriesACsrfTokenAndThePageASignOutForm() throws Exception {
        mockMvc.perform(get("/upload").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.matchesRegex("(?s).*action=\"/upload\".*name=\"_csrf\".*"),
                        org.hamcrest.Matchers.containsString("action=\"/logout\""))));
    }

    @Test
    void postUpload_withoutACsrfToken_isForbiddenAndNeverReachesTheExtractor() throws Exception {
        MockMultipartFile photo = new MockMultipartFile("photo", "r.jpg", "image/jpeg", JPEG);

        mockMvc.perform(multipart("/upload").file(photo).with(user(TestUsers.principal(1))))
                .andExpect(status().isForbidden());

        verify(receiptExtractor, never()).extract(anyLong(), any(), any());
    }

    @Test
    void getUpload_rendersAccessibleLoadingOverlayWithLocalizedMessages() throws Exception {
        mockMvc.perform(get("/upload").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("data-loading-form aria-busy=\"false\""),
                        org.hamcrest.Matchers.containsString("data-loading-button"),
                        org.hamcrest.Matchers.containsString("data-loading-overlay hidden"),
                        org.hamcrest.Matchers.containsString("role=\"status\" aria-live=\"polite\""),
                        org.hamcrest.Matchers.containsString("data-message=\"Leyendo tu recibo…\""),
                        org.hamcrest.Matchers.containsString(
                                "data-slow-message=\"Está tardando un poco más, seguimos trabajando…\""),
                        org.hamcrest.Matchers.containsString("Sacá o elegí una foto del recibo y se lee automáticamente."),
                        org.hamcrest.Matchers.matchesRegex("(?s).*<script src=\"/js/early(-[0-9a-f]+)?\\.js\"></script>.*"))));
    }

    @Test
    void postUpload_prefillsConfirmForm_whenExtractionSucceeds() throws Exception {
        ExtractionResult result = new ExtractionResult("Mercadona", new BigDecimal("42.50"),
                LocalDate.of(2026, 6, 10), "Supermercado", "EUR", 0.92, true);
        when(receiptExtractor.extract(eq(1L), any(), eq("image/jpeg"))).thenReturn(result);
        MockMultipartFile photo = new MockMultipartFile("photo", "receipt.jpg", "image/jpeg", JPEG);

        mockMvc.perform(multipart("/upload").file(photo).with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Mercadona")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("42.5")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("value=\"2026-06-10\"")));
    }

    @Test
    void postUpload_preselectsTheUsersMatchingCategory() throws Exception {
        Category groceries = new Category(1L, "Supermercado", "supermercado");
        org.springframework.test.util.ReflectionTestUtils.setField(groceries, "id", 12L);
        Category leisure = new Category(1L, "Ocio", "ocio");
        org.springframework.test.util.ReflectionTestUtils.setField(leisure, "id", 13L);
        when(transactionService.categories(1L)).thenReturn(List.of(leisure, groceries));
        when(transactionService.existingCategory(1L, "Supermercado")).thenReturn(java.util.Optional.of(groceries));
        when(receiptExtractor.extract(eq(1L), any(), eq("image/jpeg"))).thenReturn(new ExtractionResult("Mercadona",
                new BigDecimal("42.50"), LocalDate.of(2026, 6, 10), "Supermercado", "EUR", 0.92, true));

        mockMvc.perform(multipart("/upload").file(new MockMultipartFile("photo", "r.jpg", "image/jpeg", JPEG))
                        .with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.matchesRegex(
                        "(?s).*<option value=\"12\"\\s+selected=\"selected\">Supermercado</option>.*")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "<option value=\"13\">Ocio</option>")))
                .andExpect(content().string(org.hamcrest.Matchers.matchesRegex(
                        "(?s).*<input[^>]*name=\"newCategory\" value=\"\".*")));
    }

    @Test
    void postUpload_prefillsTheNewCategoryField_whenTheSuggestionIsNotACategoryOfTheUser() throws Exception {
        when(receiptExtractor.extract(eq(1L), any(), eq("image/jpeg"))).thenReturn(new ExtractionResult("Farmacia Sol",
                new BigDecimal("8.20"), LocalDate.of(2026, 6, 10), "Farmacia", "EUR", 0.92, true));

        mockMvc.perform(multipart("/upload").file(new MockMultipartFile("photo", "r.jpg", "image/jpeg", JPEG))
                        .with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.matchesRegex(
                        "(?s).*<input[^>]*name=\"newCategory\" value=\"Farmacia\".*")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "<option value=\"\" data-new-category selected=\"selected\">")));
    }

    @Test
    void postConfirm_withASelectedCategory_savesThatCategoryId() throws Exception {
        mockMvc.perform(post("/confirm").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("amount", "42.50").param("currency", "EUR").param("date", "2026-06-10")
                        .param("concept", "Mercadona").param("categoryId", "12").param("newCategory", ""))
                .andExpect(redirectedUrl("/dashboard"));

        verify(transactionService).save(eq(1L), eq(TransactionType.EXPENSE), eq(new TransactionCommand(
                new BigDecimal("42.50"), "EUR", LocalDate.of(2026, 6, 10), "Mercadona", 12L, "")));
    }

    @Test
    void postConfirm_withAForeignCategoryId_isA404() throws Exception {
        when(transactionService.save(anyLong(), any(), any()))
                .thenThrow(new java.util.NoSuchElementException("Category not found: 99"));

        mockMvc.perform(post("/confirm").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("amount", "42.50").param("currency", "EUR").param("date", "2026-06-10")
                        .param("concept", "Mercadona").param("categoryId", "99"))
                .andExpect(status().isNotFound());
    }

    @Test
    void postUpload_keepsTheCurrencyPrintedOnTheReceipt_overTheUsersDefault() throws Exception {
        when(currencyPreference.preference(1L)).thenReturn(Optional.of("ARS"));
        when(receiptExtractor.extract(eq(1L), any(), eq("image/jpeg"))).thenReturn(new ExtractionResult("Mercadona",
                new BigDecimal("42.50"), LocalDate.of(2026, 6, 10), "Supermercado", "EUR", 0.92, true));
        MockMultipartFile photo = new MockMultipartFile("photo", "receipt.jpg", "image/jpeg", JPEG);

        mockMvc.perform(multipart("/upload").file(photo).with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(model().attribute("form", org.hamcrest.Matchers.hasProperty("currency",
                        org.hamcrest.Matchers.is("EUR"))));
    }

    @Test
    void postUpload_usesTheUsersDefaultCurrency_whenTheReceiptShowsNone() throws Exception {
        when(receiptExtractor.extract(eq(1L), any(), eq("image/jpeg"))).thenReturn(new ExtractionResult("Kiosco",
                new BigDecimal("1500.00"), LocalDate.of(2026, 6, 10), "Supermercado", null, 0.92, true));
        MockMultipartFile photo = new MockMultipartFile("photo", "receipt.jpg", "image/jpeg", JPEG);

        mockMvc.perform(multipart("/upload").file(photo).with(csrf()).with(user(TestUsers.principal(1)))
                        .cookie(new jakarta.servlet.http.Cookie("tz", "America/Argentina/Cordoba")))
                .andExpect(status().isOk())
                .andExpect(model().attribute("form", org.hamcrest.Matchers.hasProperty("currency",
                        org.hamcrest.Matchers.is("ARS"))))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("value=\"ARS\"")));
    }

    @Test
    void postUpload_unreadablePhotoStartsTheManualFormInTheStoredDefaultCurrency() throws Exception {
        when(currencyPreference.preference(1L)).thenReturn(Optional.of("USD"));
        when(receiptExtractor.extract(anyLong(), any(), any())).thenReturn(ExtractionResult.unreadable());
        MockMultipartFile photo = new MockMultipartFile("photo", "blurry.jpg", "image/jpeg", JPEG);

        mockMvc.perform(multipart("/upload").file(photo).with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(model().attribute("form", org.hamcrest.Matchers.hasProperty("currency",
                        org.hamcrest.Matchers.is("USD"))));
    }

    @Test
    void postUpload_rendersEmptyConfirmForm_whenExtractionIsUnreadable() throws Exception {
        when(receiptExtractor.extract(anyLong(), any(), any())).thenReturn(ExtractionResult.unreadable());
        MockMultipartFile photo = new MockMultipartFile("photo", "blurry.jpg", "image/jpeg", JPEG);

        mockMvc.perform(multipart("/upload").file(photo).with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"))
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("No se pudo leer la foto. Completá los datos manualmente.")));
    }

    private static final String CONCEPT_MISSING_ES =
            "No pude encontrar la descripción en el ticket. Podés escribirla vos o dejarla vacía.";
    private static final String CONCEPT_MISSING_IT =
            "Non sono riuscito a trovare la descrizione nello scontrino. Puoi scriverla tu o lasciarla vuota.";

    private void scanWithoutMerchant() {
        when(receiptExtractor.extract(eq(1L), any(), eq("image/jpeg"))).thenReturn(new ExtractionResult(null,
                new BigDecimal("42.50"), LocalDate.of(2026, 6, 10), "Supermercado", "EUR", 0.92, true));
    }

    @Test
    void postUpload_leavesTheDescriptionEmptyWithANotice_whenTheScanFoundNone() throws Exception {
        scanWithoutMerchant();

        mockMvc.perform(multipart("/upload").file(new MockMultipartFile("photo", "r.jpg", "image/jpeg", JPEG))
                        .with(csrf()).with(user(TestUsers.principal(1))).header("Accept-Language", "es"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.matchesRegex(
                        "(?s).*<input id=\"concept\"[^>]*name=\"concept\" value=\"\".*")))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("value=\"null\""))))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(CONCEPT_MISSING_ES)));
    }

    @Test
    void postUpload_showsTheMissingDescriptionNoticeInItalian() throws Exception {
        scanWithoutMerchant();

        mockMvc.perform(multipart("/upload").file(new MockMultipartFile("photo", "r.jpg", "image/jpeg", JPEG))
                        .with(csrf()).with(user(TestUsers.principal(1)))
                        .locale(java.util.Locale.ITALIAN).header("Accept-Language", "it"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.matchesRegex(
                        "(?s).*<input id=\"concept\"[^>]*name=\"concept\" value=\"\".*")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(CONCEPT_MISSING_IT)));
    }

    @Test
    void postUpload_showsNoMissingDescriptionNotice_whenTheScanFoundOne() throws Exception {
        when(receiptExtractor.extract(eq(1L), any(), eq("image/jpeg"))).thenReturn(new ExtractionResult("Mercadona",
                new BigDecimal("42.50"), LocalDate.of(2026, 6, 10), "Supermercado", "EUR", 0.92, true));

        mockMvc.perform(multipart("/upload").file(new MockMultipartFile("photo", "r.jpg", "image/jpeg", JPEG))
                        .with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString(CONCEPT_MISSING_ES))));
    }

    @Test
    void postUpload_carriesTheMissingDescriptionFlagInAHiddenField() throws Exception {
        scanWithoutMerchant();

        mockMvc.perform(multipart("/upload").file(new MockMultipartFile("photo", "r.jpg", "image/jpeg", JPEG))
                        .with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.matchesRegex(
                        "(?s).*<input type=\"hidden\"[^>]*name=\"conceptMissing\" value=\"true\".*")));
    }

    @Test
    void postConfirm_showsTheMissingDescriptionNoticeAgain_whenValidationFails() throws Exception {
        mockMvc.perform(post("/confirm").with(csrf()).with(user(TestUsers.principal(1)))
                        .header("Accept-Language", "es")
                        .param("currency", "EUR").param("date", "2026-06-10").param("concept", "")
                        .param("categoryId", "12").param("conceptMissing", "true"))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(CONCEPT_MISSING_ES)))
                .andExpect(content().string(org.hamcrest.Matchers.matchesRegex(
                        "(?s).*name=\"conceptMissing\" value=\"true\".*")));

        verify(transactionService, never()).save(anyLong(), any(), any());
    }

    @Test
    void postConfirm_showsNoMissingDescriptionNotice_whenValidationFailsForAScanThatHadOne() throws Exception {
        mockMvc.perform(post("/confirm").with(csrf()).with(user(TestUsers.principal(1)))
                        .header("Accept-Language", "es")
                        .param("currency", "EUR").param("date", "2026-06-10").param("concept", "Mercadona")
                        .param("categoryId", "12"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString(CONCEPT_MISSING_ES))));
    }

    @Test
    void postConfirm_ignoresANewCategoryNamedNull_andUsesTheSelectedCategory() throws Exception {
        mockMvc.perform(post("/confirm").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("amount", "42.50").param("currency", "EUR").param("date", "2026-06-10")
                        .param("concept", "Mercadona").param("categoryId", "12").param("newCategory", "Null"))
                .andExpect(redirectedUrl("/dashboard"));

        verify(transactionService).save(eq(1L), eq(TransactionType.EXPENSE), eq(new TransactionCommand(
                new BigDecimal("42.50"), "EUR", LocalDate.of(2026, 6, 10), "Mercadona", 12L, "")));
    }

    @Test
    void postConfirm_withOnlyANewCategoryNamedNull_requiresACategory() throws Exception {
        mockMvc.perform(post("/confirm").with(csrf()).with(user(TestUsers.principal(1)))
                        .header("Accept-Language", "es")
                        .param("amount", "42.50").param("currency", "EUR").param("date", "2026-06-10")
                        .param("concept", "Mercadona").param("newCategory", "null"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "La categoría es obligatoria para un gasto.")));

        verify(transactionService, never()).save(anyLong(), any(), any());
    }

    @Test
    void postConfirm_withTheLiteralNullDescription_savesAnEmptyOne() throws Exception {
        mockMvc.perform(post("/confirm").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("amount", "42.50").param("currency", "EUR").param("date", "2026-06-10")
                        .param("concept", "null").param("categoryId", "12").param("newCategory", ""))
                .andExpect(redirectedUrl("/dashboard"));

        verify(transactionService).save(eq(1L), eq(TransactionType.EXPENSE), eq(new TransactionCommand(
                new BigDecimal("42.50"), "EUR", LocalDate.of(2026, 6, 10), "", 12L, "")));
    }

    @Test
    void postConfirm_persistsAsExpense_onlyOnExplicitConfirm() throws Exception {
        mockMvc.perform(post("/confirm").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("amount", "42.50")
                        .param("currency", "EUR")
                        .param("date", "2026-06-10")
                        .param("concept", "Mercadona")
                        .param("newCategory", "Supermercado"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/dashboard"));

        verify(transactionService).save(eq(1L), eq(TransactionType.EXPENSE), eq(new TransactionCommand(
                new BigDecimal("42.50"), "EUR", LocalDate.of(2026, 6, 10), "Mercadona", "Supermercado")));
    }

    @Test
    void postUpload_rendersUploadFormWithError_whenContentTypeIsNotImage() throws Exception {
        MockMultipartFile file = new MockMultipartFile("photo", "receipt.pdf", "application/pdf", JPEG);

        mockMvc.perform(multipart("/upload").file(file).with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(view().name("upload"))
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("El archivo debe ser una imagen JPEG, PNG, GIF o WebP.")));
    }

    @Test
    void postUpload_rendersUploadFormWithError_whenImageFormatIsNotSupportedByExtractor() throws Exception {
        MockMultipartFile file = new MockMultipartFile("photo", "receipt.heic", "image/heic", JPEG);

        mockMvc.perform(multipart("/upload").file(file).with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(view().name("upload"))
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("El archivo debe ser una imagen JPEG, PNG, GIF o WebP.")));
        // No extraction attempt.
        verify(receiptExtractor, never()).extract(anyLong(), any(), any());
    }

    @Test
    void postUpload_passesActualContentTypeToExtractor() throws Exception {
        when(receiptExtractor.extract(anyLong(), any(), any())).thenReturn(ExtractionResult.unreadable());
        MockMultipartFile photo = new MockMultipartFile("photo", "receipt.png", "image/png", PNG);

        mockMvc.perform(multipart("/upload").file(photo).with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"));

        verify(receiptExtractor).extract(eq(1L), any(), eq("image/png"));
    }

    @Test
    void postUpload_rendersUploadFormWithError_whenFileIsEmpty() throws Exception {
        MockMultipartFile file = new MockMultipartFile("photo", "receipt.jpg", "image/jpeg", new byte[0]);

        mockMvc.perform(multipart("/upload").file(file).with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(view().name("upload"))
                .andExpect(content().string(
                        org.hamcrest.Matchers.containsString("El archivo debe ser una imagen JPEG, PNG, GIF o WebP.")));
    }

    @Test
    void postUpload_degradesGracefully_whenReadingPhotoThrowsIOException() throws IOException {
        MultipartFile brokenFile = mock(MultipartFile.class);
        when(brokenFile.isEmpty()).thenReturn(false);
        when(brokenFile.getContentType()).thenReturn("image/jpeg");
        when(brokenFile.getBytes()).thenThrow(new IOException("disk read error"));

        ReceiptController controller = new ReceiptController(receiptExtractor, transactionService, rateLimiter,
                viewerCurrency);
        org.springframework.ui.Model model = new org.springframework.ui.ExtendedModelMap();

        String view = controller.upload(1L, brokenFile, model, new org.springframework.mock.web.MockHttpServletRequest(),
                new org.springframework.mock.web.MockHttpServletResponse());

        org.assertj.core.api.Assertions.assertThat(view).isEqualTo("confirm");
        org.assertj.core.api.Assertions.assertThat(model.getAttribute("unreadableNotice")).isEqualTo(true);
        // No extraction attempt.
        verify(receiptExtractor, never()).extract(anyLong(), any(), any());
    }

    @Test
    void postConfirm_rejectsBlankCategory_andDoesNotPersist() throws Exception {
        mockMvc.perform(post("/confirm").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("amount", "42.50")
                        .param("currency", "EUR")
                        .param("date", "2026-06-10")
                        .param("concept", "Mercadona")
                        .param("newCategory", ""))
                .andExpect(status().isOk())
                .andExpect(view().name("confirm"));

        verify(transactionService, never()).save(org.mockito.ArgumentMatchers.anyLong(), any(), any());
    }

    @Test
    void postUpload_extractsForTheAuthenticatedUserOnly() throws Exception {
        when(receiptExtractor.extract(anyLong(), any(), any())).thenReturn(ExtractionResult.unreadable());
        MockMultipartFile photo = new MockMultipartFile("photo", "receipt.png", "image/png", PNG);

        mockMvc.perform(multipart("/upload").file(photo).with(csrf()).with(user(TestUsers.principal(2))))
                .andExpect(status().isOk());

        verify(receiptExtractor).extract(eq(2L), any(), eq("image/png"));
        verify(receiptExtractor, never()).extract(eq(1L), any(), any());
    }

    @Test
    void postConfirm_savesUnderTheAuthenticatedUser() throws Exception {
        mockMvc.perform(post("/confirm").with(csrf()).with(user(TestUsers.principal(2)))
                        .param("amount", "1.00").param("currency", "EUR").param("date", "2026-06-10")
                        .param("concept", "Dia").param("newCategory", "Zapatos"))
                .andExpect(redirectedUrl("/dashboard"));

        verify(transactionService).save(eq(2L), eq(TransactionType.EXPENSE), any());
        verify(transactionService, never()).save(eq(1L), any(), any());
    }

    @Test
    void postUpload_rejectsABodyThatIsNotTheDeclaredImageType_with415() throws Exception {
        // PNG bytes declared as JPEG, and a PDF declared as an image.
        MockMultipartFile mismatch = new MockMultipartFile("photo", "r.jpg", "image/jpeg", PNG);
        MockMultipartFile pdf = new MockMultipartFile("photo", "r.jpg", "image/jpeg", "%PDF-1.7".getBytes());

        for (MockMultipartFile file : List.of(mismatch, pdf)) {
            mockMvc.perform(multipart("/upload").file(file).with(csrf()).with(user(TestUsers.principal(1))))
                    .andExpect(status().isUnsupportedMediaType())
                    .andExpect(view().name("upload"))
                    .andExpect(content().string(
                            org.hamcrest.Matchers.containsString("El archivo debe ser una imagen JPEG, PNG, GIF o WebP.")));
        }
        verify(receiptExtractor, never()).extract(anyLong(), any(), any());
    }

    @Test
    void postUpload_limitsEachUserToTwentyUploadsPerHour_with429() throws Exception {
        when(rateLimiter.tryAcquire("upload:1", 20, java.time.Duration.ofHours(1))).thenReturn(false);
        MockMultipartFile photo = new MockMultipartFile("photo", "r.jpg", "image/jpeg", JPEG);

        mockMvc.perform(multipart("/upload").file(photo).with(csrf()).with(user(TestUsers.principal(1))))
                .andExpect(status().isTooManyRequests())
                .andExpect(view().name("upload"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Subiste demasiados recibos")));

        verify(receiptExtractor, never()).extract(anyLong(), any(), any());
    }

    @Test
    void postUpload_rateLimitIsPerUser() throws Exception {
        when(rateLimiter.tryAcquire("upload:1", 20, java.time.Duration.ofHours(1))).thenReturn(false);
        when(receiptExtractor.extract(anyLong(), any(), any())).thenReturn(ExtractionResult.unreadable());
        MockMultipartFile photo = new MockMultipartFile("photo", "r.jpg", "image/jpeg", JPEG);

        mockMvc.perform(multipart("/upload").file(photo).with(csrf()).with(user(TestUsers.principal(2))))
                .andExpect(status().isOk());

        verify(rateLimiter).tryAcquire("upload:2", 20, java.time.Duration.ofHours(1));
    }

    @Test
    void getUpload_tellsAUserWithoutAKeyToConfigureOneInSettings() throws Exception {
        when(receiptExtractor.hasKey(1L)).thenReturn(false);

        mockMvc.perform(get("/upload").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("href=\"/settings\""),
                        org.hamcrest.Matchers.containsString("Para leer recibos automáticamente"))));
    }

    @Test
    void getUpload_hidesTheKeyHintOnceTheUserHasAKey() throws Exception {
        when(receiptExtractor.hasKey(1L)).thenReturn(true);

        mockMvc.perform(get("/upload").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("Para leer recibos automáticamente"))));
    }


    @Test
    void postConfirm_flashesTheFirstTransactionEventOnlyWhenTheUserHadNone() throws Exception {
        when(transactionService.hasTransactions(1L)).thenReturn(false);
        mockMvc.perform(confirmation()).andExpect(redirectedUrl("/dashboard"))
                .andExpect(flash().attribute("analyticsEvent", "first-transaction-created"));

        when(transactionService.hasTransactions(1L)).thenReturn(true);
        mockMvc.perform(confirmation()).andExpect(redirectedUrl("/dashboard")).andExpect(flash().attributeCount(0));
    }

    @Test
    void postConfirm_withValidationErrorsFlashesNothing() throws Exception {
        when(transactionService.hasTransactions(1L)).thenReturn(false);

        mockMvc.perform(confirmation().with(r -> {
                    r.setParameter("amount", "");
                    return r;
                })).andExpect(view().name("confirm"))
                .andExpect(flash().attributeCount(0));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder confirmation() {
        return post("/confirm").with(csrf()).with(user(TestUsers.principal(1)))
                .param("amount", "42.50").param("currency", "EUR").param("date", "2026-06-10")
                .param("concept", "Mercadona").param("categoryId", "12").param("newCategory", "");
    }
}
