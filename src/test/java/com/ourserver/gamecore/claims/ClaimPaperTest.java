package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.economy.Money;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Claim Paper's price setting and its offer message. */
class ClaimPaperTest {

    @Test
    void thePriceDefaultsToFifteenHundredCoins() {
        assertEquals(Money.ofMinor(150_000), ClaimPaper.price(key -> null));
        assertEquals(Money.ofMinor(2_500), ClaimPaper.price(Map.<String, Object>of(ClaimPaper.PRICE_KEY, 2_500)::get));
        assertEquals(Money.ofMinor(0), ClaimPaper.price(Map.<String, Object>of(ClaimPaper.PRICE_KEY, 0)::get));
        assertThrows(IllegalArgumentException.class,
                () -> ClaimPaper.price(Map.<String, Object>of(ClaimPaper.PRICE_KEY, -1)::get));
        assertThrows(IllegalArgumentException.class,
                () -> ClaimPaper.price(Map.<String, Object>of(ClaimPaper.PRICE_KEY, "cheap")::get));
    }

    @Test
    void theOfferShowsThePriceAndABuyButton() {
        Component offer = ClaimPaper.offer(Money.ofMinor(10_000));
        String text = PlainTextComponentSerializer.plainText().serialize(offer);

        assertTrue(text.contains("up to 32 × 32 for 7 days; after that you renew it with coins. It costs 100.00 coins"), text);
        assertTrue(text.contains("[Buy 1 Claim Paper: 100.00 coins]"), text);
        ClickEvent click = offer.children().stream().map(Component::clickEvent).filter(java.util.Objects::nonNull)
                .findFirst().orElseThrow();
        assertEquals("/claim paper buy", ((ClickEvent.Payload.Text) click.payload()).value());
    }

    @Test
    void theDefaultPriceIsAboveAWeekOfRentForTheLargestPaperClaim() {
        assertTrue(ClaimPaper.DEFAULT_PRICE.compareTo(ClaimPricing.price(ClaimCommand.PAPER_MAX_AREA, 7)) > 0,
                "a new claim must not be cheaper than renewing one");
    }

    @Test
    void theItemIsItsOwnDefinition() {
        assertEquals("claim_paper", ClaimPaper.DEFINITION.id());
        assertTrue(!ClaimPaper.DEFINITION.equals(StarterVoucher.DEFINITION));
    }
}
