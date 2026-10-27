package com.ourserver.gamecore.common.item;

import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomItemAppearanceTest {

    @Test
    void noneHasVanillaNameAndNoLore() {
        assertNull(CustomItemAppearance.NONE.name());
        assertTrue(CustomItemAppearance.NONE.lore().isEmpty());
    }

    @Test
    void ofKeepsNameAndLoreInOrder() {
        CustomItemAppearance appearance = CustomItemAppearance.of(
                Component.text("Name"), Component.text("first"), Component.text("second"));

        assertEquals(Component.text("Name"), appearance.name());
        assertEquals(List.of(Component.text("first"), Component.text("second")), appearance.lore());
    }

    @Test
    void ofRejectsNullName() {
        assertThrows(NullPointerException.class, () -> CustomItemAppearance.of(null));
    }

    @Test
    void rejectsNullLoreList() {
        assertThrows(NullPointerException.class, () -> new CustomItemAppearance(Component.text("Name"), null));
    }

    @Test
    void rejectsNullLoreLine() {
        assertThrows(NullPointerException.class,
                () -> new CustomItemAppearance(Component.text("Name"), Arrays.asList(Component.text("a"), null)));
    }

    @Test
    void loreIsCopiedAndUnmodifiable() {
        List<Component> lore = new ArrayList<>(List.of(Component.text("a")));
        CustomItemAppearance appearance = new CustomItemAppearance(Component.text("Name"), lore);

        lore.add(Component.text("b"));

        assertEquals(List.of(Component.text("a")), appearance.lore());
        assertThrows(UnsupportedOperationException.class, () -> appearance.lore().add(Component.text("c")));
    }

    @Test
    void glintIsOffUnlessAsked() {
        assertFalse(CustomItemAppearance.NONE.enchantGlint());
        assertFalse(CustomItemAppearance.of(Component.text("Name")).enchantGlint());
        assertFalse(new CustomItemAppearance(Component.text("Name"), List.of()).enchantGlint());
    }

    @Test
    void withEnchantGlintKeepsNameAndLore() {
        CustomItemAppearance plain = CustomItemAppearance.of(Component.text("Name"), Component.text("a"));
        CustomItemAppearance glinting = plain.withEnchantGlint();

        assertTrue(glinting.enchantGlint());
        assertEquals(plain.name(), glinting.name());
        assertEquals(plain.lore(), glinting.lore());
    }

    @Test
    void onlyAnAppearanceWithNothingToApplyIsVanilla() {
        assertTrue(CustomItemAppearance.NONE.isVanilla());
        assertFalse(CustomItemAppearance.of(Component.text("Name")).isVanilla());
        assertFalse(new CustomItemAppearance(null, List.of(Component.text("a"))).isVanilla());
        assertFalse(CustomItemAppearance.NONE.withEnchantGlint().isVanilla());
    }
}
