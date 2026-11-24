package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.common.item.CustomItemAppearance;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The terminal item asks the pack for the MK-I model and is otherwise the same item as before. */
class TerminalItemModelTest {

    @Test
    void theTerminalItemCarriesTheModelKeyAndStaysABarrel() {
        CustomItemAppearance appearance = TerminalItems.AUTO_SELL_TERMINAL.appearance();

        assertEquals(TerminalModel.MODEL_KEY, appearance.modelKey());
        assertEquals(Material.BARREL, TerminalItems.AUTO_SELL_TERMINAL.baseMaterial(), "placing it still makes a barrel");
        assertEquals("auto_sell_terminal", TerminalItems.AUTO_SELL_TERMINAL.id(), "existing items are still recognised");
        assertTrue(appearance.enchantGlint(), "the look without the pack is unchanged");
        assertNull(TerminalItems.TERMINAL_FRAME.appearance().modelKey(), "only the terminal itself changes");
    }

    @Test
    void aModelKeyIsAddedWithoutChangingTheRestOfAnAppearance() {
        CustomItemAppearance plain = CustomItemAppearance.of(Component.text("Name"), Component.text("a")).withEnchantGlint();
        CustomItemAppearance modelled = plain.withModel("slabbyte:x");

        assertEquals(plain.name(), modelled.name());
        assertEquals(plain.lore(), modelled.lore());
        assertTrue(modelled.enchantGlint());
        assertEquals("slabbyte:x", modelled.withEnchantGlint().modelKey(), "kept by the other builder");
        assertFalse(new CustomItemAppearance(null, java.util.List.of()).withModel("slabbyte:x").isVanilla());
        assertTrue(CustomItemAppearance.NONE.isVanilla());
        assertThrows(IllegalArgumentException.class, () -> plain.withModel(" "));
        assertThrows(NullPointerException.class, () -> plain.withModel(null));
    }
}
