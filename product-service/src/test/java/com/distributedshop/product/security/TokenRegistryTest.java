package com.distributedshop.product.security;

import static org.assertj.core.api.Assertions.*;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TokenRegistryTest {
    private final String a = UUID.randomUUID().toString();
    private final String b = UUID.randomUUID().toString();
    private final String order = UUID.randomUUID().toString();
    static String hash(String value) { return HexFormat.of().formatHex(TokenRegistry.sha256(value)); }
    @Test void mapsCustomerFromServerConfiguration() {
        var result = new TokenRegistry(hash(a), hash(b), hash(order)).authenticate(a);
        assertThat(result.principal()).isEqualTo("customer:demo-a");
        assertThat(result.customerId()).isEqualTo("55555555-5555-4555-8555-555555555555");
        assertThat(result.authority()).isEqualTo("ROLE_CUSTOMER");
    }
    @Test void mapsOnlyConfiguredService() {
        var registry = new TokenRegistry(hash(a), hash(b), hash(order));
        assertThat(registry.authenticate(order).authority()).isEqualTo("service:order");
        assertThat(registry.authenticate(UUID.randomUUID().toString())).isNull();
    }
    @ParameterizedTest @ValueSource(strings = {"", " ", "not-a-digest"})
    void failsClosedWithoutDigest(String invalid) {
        assertThatThrownBy(() -> new TokenRegistry(invalid, hash(b), hash(order))).isInstanceOf(IllegalStateException.class);
    }
    @Test void refusesSharedCredentialAcrossRoles() {
        assertThatThrownBy(() -> new TokenRegistry(hash(a), hash(b), hash(a))).isInstanceOf(IllegalStateException.class);
    }
    @Test void keepsPrincipalAcrossRotation() {
        String rotated = UUID.randomUUID().toString();
        var oldIdentity = new TokenRegistry(hash(a), hash(b), hash(order)).authenticate(a);
        var newIdentity = new TokenRegistry(hash(rotated), hash(b), hash(order)).authenticate(rotated);
        assertThat(newIdentity).isEqualTo(oldIdentity);
    }
}
