package com.distributedshop.product.service;

import static org.assertj.core.api.Assertions.*;
import com.distributedshop.product.exception.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MoneyTest {
    @ParameterizedTest
    @CsvSource({"0,999,0", "250000,2,500000", "9000000000000,1,9000000000000", "100,999,99900"})
    void calculatesExactIntegerVnd(long price, int quantity, long expected) {
        assertThat(Money.lineAmount(price, quantity)).isEqualTo(expected);
    }
    @ParameterizedTest
    @CsvSource({"9000000000000,2", "-1,1", "9223372036854775807,999", "100,0", "100,1000"})
    void rejectsInvalidLineAmounts(long price, int quantity) {
        assertThatThrownBy(() -> Money.lineAmount(price, quantity)).isInstanceOfSatisfying(ApiException.class,
                e -> { assertThat(e.code()).isEqualTo("AMOUNT_OUT_OF_RANGE"); assertThat(e.status()).isEqualTo(422); });
    }
    @Test void rejectsSumOverLimit() { assertThatThrownBy(() -> Money.add(Money.MAX_AMOUNT, 1)).isInstanceOf(ApiException.class); }
    @Test void rejectsMachineOverflow() { assertThatThrownBy(() -> Money.add(Long.MAX_VALUE, 1)).isInstanceOf(ApiException.class); }
    @Test void acceptsExactLimit() { assertThat(Money.add(Money.MAX_AMOUNT - 1, 1)).isEqualTo(Money.MAX_AMOUNT); }
}
