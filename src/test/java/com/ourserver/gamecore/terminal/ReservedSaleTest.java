package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.economy.MarketResource;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReservedSaleTest {
    @Test
    void restoredReservationKeepsExactPaymentAndSlotIdentities() {
        var sale = new ReservedSale(UUID.randomUUID(), UUID.randomUUID(),
                Map.of(26, "f".repeat(64), 0, "0".repeat(64)), Map.of(MarketResource.BONE_MEAL, 576L));
        var restored = ReservedSale.decode(sale.encode());
        assertEquals(sale, restored);
        assertEquals(sale.transaction(), restored.transaction());
        assertEquals(sale.encode(), restored.encode());
    }

    @Test
    void invalidSlotCannotBecomeAReservation() {
        assertThrows(IllegalArgumentException.class, () -> new ReservedSale(UUID.randomUUID(), UUID.randomUUID(),
                Map.of(27, "1".repeat(64)), Map.of(MarketResource.IRON, 1L)));
    }
}
