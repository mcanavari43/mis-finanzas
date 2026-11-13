package com.misfinanzas.expensetracker.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.misfinanzas.expensetracker.security.IngestAuthentication;
import com.misfinanzas.expensetracker.service.ExpenseIngestService;
import com.misfinanzas.expensetracker.service.IngestExpense;
import com.misfinanzas.expensetracker.service.IngestIdentity;
import com.misfinanzas.expensetracker.service.IngestResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class IngestControllerTest {

    private static final IngestIdentity IDENTITY = new IngestIdentity(5, 9, Locale.forLanguageTag("es"),
            ZoneId.of("Europe/Rome"));

    private final ExpenseIngestService service = mock(ExpenseIngestService.class);
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new IngestController(new IngestRequestReader(new ObjectMapper()), service))
            .setMessageConverters(new StringHttpMessageConverter(), new MappingJackson2HttpMessageConverter(new ObjectMapper().findAndRegisterModules()
                    .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)))
            .build();

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder expense(String body) {
        return post("/api/ingest/expenses").principal(new IngestAuthentication(IDENTITY))
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void aNewExpenseIs201WithItsStoredValues() throws Exception {
        when(service.ingest(any(), any())).thenReturn(
                new IngestResult(42, true, new BigDecimal("12.50"), "EUR", LocalDate.parse("2026-11-12")));

        mvc.perform(expense("{\"amount\":\"12,50\",\"merchant\":\"Cafe\"}"))
                .andExpect(status().isCreated())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.amount").value(12.50))
                .andExpect(jsonPath("$.currency").value("EUR"))
                .andExpect(jsonPath("$.date").value("2026-11-12"));
    }

    @Test
    void anExpenseThatWasAlreadyThereIs200() throws Exception {
        when(service.ingest(any(), any())).thenReturn(
                new IngestResult(42, false, new BigDecimal("12.50"), "EUR", LocalDate.parse("2026-11-12")));

        mvc.perform(expense("{\"amount\":12.5,\"merchant\":\"Cafe\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(42));
    }

    @Test
    void theServiceGetsTheCallerTheParsedExpenseAndTheIdempotencyKey() throws Exception {
        when(service.ingest(any(), any())).thenReturn(
                new IngestResult(1, true, new BigDecimal("3.00"), "EUR", LocalDate.parse("2026-11-12")));

        mvc.perform(expense("{\"amount\":\"3\",\"merchant\":\" Kiosk \",\"note\":\"gum\",\"currency\":\"EUR\","
                + "\"userId\":99,\"accountId\":99}").header("Idempotency-Key", "abc-1"))
                .andExpect(status().isCreated());

        ArgumentCaptor<IngestExpense> expense = ArgumentCaptor.forClass(IngestExpense.class);
        verify(service).ingest(org.mockito.ArgumentMatchers.eq(IDENTITY), expense.capture());
        assertThat(expense.getValue().merchant()).isEqualTo("Kiosk");
        assertThat(expense.getValue().note()).isEqualTo("gum");
        assertThat(expense.getValue().currency()).isEqualTo("EUR");
        assertThat(expense.getValue().idempotencyKey()).isEqualTo("abc-1");
    }

    @Test
    void withoutTheHeaderThereIsNoKey() throws Exception {
        when(service.ingest(any(), any())).thenReturn(
                new IngestResult(1, true, new BigDecimal("3.00"), "EUR", LocalDate.parse("2026-11-12")));

        mvc.perform(expense("{\"amount\":\"3\",\"merchant\":\"Kiosk\"}")).andExpect(status().isCreated());

        ArgumentCaptor<IngestExpense> expense = ArgumentCaptor.forClass(IngestExpense.class);
        verify(service).ingest(any(), expense.capture());
        assertThat(expense.getValue().idempotencyKey()).isNull();
    }
}
