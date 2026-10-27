package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DefaultCurrencyServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final DefaultCurrencyService service = new DefaultCurrencyService(users);

    @Test
    void readsThePreferenceOfTheGivenUser() {
        when(users.findDefaultCurrencyById(4L)).thenReturn(Optional.of("ARS"));

        assertThat(service.preference(4L)).contains("ARS");
        assertThat(service.preference(5L)).isEmpty();
    }

    @Test
    void storesAnOfferedCodeForTheGivenUser() {
        service.save(4L, "ARS");

        verify(users).updateDefaultCurrency(4L, "ARS");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void anEmptyChoiceClearsThePreferenceBackToAutomatic(String code) {
        service.save(4L, code);

        verify(users).updateDefaultCurrency(4L, null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"XYZ", "JPY", "ars", "EURO", "<script>"})
    void rejectsAnythingOutsideTheOfferedList_withoutTouchingTheRow(String code) {
        assertThatThrownBy(() -> service.save(4L, code))
                .isInstanceOf(DefaultCurrencyRejectedException.class)
                .extracting(e -> ((DefaultCurrencyRejectedException) e).getMessageKey())
                .isEqualTo("settings.currency.invalid");

        verify(users, never()).updateDefaultCurrency(anyLong(), any());
    }
}
