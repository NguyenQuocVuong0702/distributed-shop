package com.distributedshop.order;

import static org.assertj.core.api.Assertions.*;
import com.distributedshop.order.config.OrderSettings;
import com.distributedshop.order.service.*;
import org.junit.jupiter.api.Test;

class OrderRulesTest {
    @Test void tenStatesProtectFinalAndConfirmationBoundaries() {
        assertThat(OrderState.values()).hasSize(10);
        for (OrderState state : new OrderState[]{OrderState.CONFIRMED,OrderState.REJECTED,OrderState.CANCELLED,OrderState.MANUAL_REVIEW}) {
            assertThat(state.permits(OrderState.PENDING)).isFalse();
        }
        assertThat(OrderState.CONFIRMING.cancellable()).isFalse();
        assertThat(OrderState.PAYMENT_UNKNOWN.cancellable()).isTrue();
        assertThat(OrderState.COMPENSATING.permits(OrderState.CONFIRMED)).isFalse();
    }
    @Test void moneyUsesIntegerAndChecksOverflow() {
        assertThat(Money.lineAmount(250000,2)).isEqualTo(500000);
        assertThat(Money.lineAmount(0,999)).isZero();
        assertThatThrownBy(() -> Money.lineAmount(Money.MAX_AMOUNT,2)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> Money.add(Money.MAX_AMOUNT,1)).isInstanceOf(RuntimeException.class);
    }
    @Test void configurationRejectsInvalidTimeoutsAndBackoff() {
        assertThatThrownBy(() -> new OrderSettings(false,4,3,"1,2,4",5,900)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new OrderSettings(false,1,3,"1,0,4",5,900)).isInstanceOf(IllegalStateException.class);
    }
}
