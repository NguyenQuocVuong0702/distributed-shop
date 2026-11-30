package com.distributedshop.inventory;

import static org.assertj.core.api.Assertions.*;
import com.distributedshop.inventory.dto.InventoryRequests.Item;
import com.distributedshop.inventory.exception.ApiException;
import com.distributedshop.inventory.security.TokenRegistry;
import com.distributedshop.inventory.service.InventoryService;
import java.util.*;
import org.junit.jupiter.api.Test;

class InventoryRulesTest {
    @Test void canonicalizationSortsWithoutMergingDuplicates() {
        String a = "22222222-2222-4222-8222-222222222222", b = "22222222-2222-4222-8222-222222222223";
        assertThat(InventoryService.canonical(List.of(new Item(b, 2), new Item(a, 1)))).extracting(Item::productId).containsExactly(a, b);
        assertThatThrownBy(() -> InventoryService.canonical(List.of(new Item(a, 1), new Item(a, 2)))).isInstanceOf(ApiException.class);
    }
    @Test void digestFailsClosedAndOnlyMapsOrderToken() {
        assertThatThrownBy(() -> new TokenRegistry("")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TokenRegistry("malformed")).isInstanceOf(IllegalStateException.class);
        String token = UUID.randomUUID().toString();
        var registry = new TokenRegistry(HexFormat.of().formatHex(TokenRegistry.sha256(token)));
        assertThat(registry.authenticate(token).principal()).isEqualTo("service:order");
        assertThat(registry.authenticate("wrong")).isNull();
    }
}
