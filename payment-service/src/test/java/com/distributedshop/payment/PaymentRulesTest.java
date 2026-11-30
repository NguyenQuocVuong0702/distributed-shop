package com.distributedshop.payment;

import static org.assertj.core.api.Assertions.*;
import com.distributedshop.payment.config.PaymentSettings;
import com.distributedshop.payment.security.TokenRegistry;
import java.util.*;
import org.junit.jupiter.api.Test;

class PaymentRulesTest {
    @Test void digestFailsClosedAndMapsOnlyOrder(){
        assertThatThrownBy(()->new TokenRegistry("")).isInstanceOf(IllegalStateException.class);
        String token=UUID.randomUUID().toString();var registry=new TokenRegistry(HexFormat.of().formatHex(TokenRegistry.sha256(token)));
        assertThat(registry.authenticate(token).principal()).isEqualTo("service:order");assertThat(registry.authenticate("wrong")).isNull();
    }
    @Test void configurationRejectsBadDeadlineAndDelay(){
        assertThatThrownBy(()->new PaymentSettings(4,3,"1,2,4",5,900,30)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->new PaymentSettings(1,3,"1,0,4",5,900,30)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->new PaymentSettings(1,3,"1,2,4",5,900,0)).isInstanceOf(IllegalStateException.class);
    }
}
