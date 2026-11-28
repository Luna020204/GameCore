package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.common.item.CustomItemDefinition;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemRegistry;
import com.ourserver.gamecore.common.item.TestCustomItems;
import com.ourserver.gamecore.common.item.TestRegistries;
import com.ourserver.gamecore.compression.CompressionItems;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalItemsTest {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @Test
    void terminalFrameIdMaterialAndVersion() {
        CustomItemDefinition definition = TerminalItems.TERMINAL_FRAME;

        assertEquals("terminal_frame", definition.id());
        assertEquals(Material.IRON_BARS, definition.baseMaterial());
        assertEquals(1, definition.version());
    }

    @Test
    void terminalFrameHasANonItalicNameAndLore() {
        var appearance = TerminalItems.TERMINAL_FRAME.appearance();

        assertEquals("Terminal Frame", PLAIN.serialize(appearance.name()));
        assertEquals(List.of("Auto-Sell Terminal 재료"), appearance.lore().stream().map(PLAIN::serialize).toList());
        assertEquals(TextDecoration.State.FALSE, appearance.name().decoration(TextDecoration.ITALIC));
        appearance.lore().forEach(line ->
                assertEquals(TextDecoration.State.FALSE, line.decoration(TextDecoration.ITALIC)));
        assertFalse(appearance.enchantGlint());
    }

    @Test
    void autoSellTerminalIdMaterialAndVersion() {
        CustomItemDefinition definition = TerminalItems.AUTO_SELL_TERMINAL;

        assertEquals("auto_sell_terminal", definition.id());
        assertEquals(Material.BARREL, definition.baseMaterial());
        assertEquals(1, definition.version());
    }

    @Test
    void autoSellTerminalHasANonItalicNameLoreAndGlint() {
        var appearance = TerminalItems.AUTO_SELL_TERMINAL.appearance();

        assertEquals("Auto-Sell Terminal", PLAIN.serialize(appearance.name()));
        assertEquals(List.of("자원 자동 판매 장치"), appearance.lore().stream().map(PLAIN::serialize).toList());
        assertEquals(TextDecoration.State.FALSE, appearance.name().decoration(TextDecoration.ITALIC));
        appearance.lore().forEach(line ->
                assertEquals(TextDecoration.State.FALSE, line.decoration(TextDecoration.ITALIC)));
        assertTrue(appearance.enchantGlint());
    }

    @Test
    void registerItemsRegistersFrameThenTerminal() {
        CustomItemRegistry.Builder builder = TestRegistries.builderWithoutMaterialCheck();
        TerminalItems.registerItems(builder);

        assertEquals(List.of(TerminalItems.TERMINAL_FRAME, TerminalItems.AUTO_SELL_TERMINAL), builder.build().getAll());
    }

    @Test
    void terminalCompressionAndTestItemsCanBeRegisteredTogether() {
        CustomItemRegistry.Builder builder = TestRegistries.builderWithoutMaterialCheck();
        CompressionItems.registerItems(builder);
        TerminalItems.registerItems(builder);
        TestCustomItems.registerAll(builder);

        assertEquals(7, builder.build().getAll().size());
    }

    @Test
    void registerItemsRejectsNull() {
        assertThrows(NullPointerException.class, () -> TerminalItems.registerItems(null));
    }

    @Test
    void definitionsCannotBeChanged() {
        assertThrows(UnsupportedOperationException.class, () -> TerminalItems.definitions().clear());
    }

    @Test
    void terminalIdsAreNotTestItemIds() {
        TerminalItems.definitions().forEach(definition ->
                assertFalse(definition.id().startsWith(TestCustomItems.ID_PREFIX), definition.id()));
    }

    @Test
    void validAndDamagedFramesAreTerminalItems() {
        CustomItemDefinition frame = TerminalItems.TERMINAL_FRAME;

        assertTrue(TerminalItems.isTerminalItem(new CustomItemIdentification.Valid(frame)));
        assertTrue(TerminalItems.isTerminalItem(new CustomItemIdentification.Outdated(frame, 0)));
        assertTrue(TerminalItems.isTerminalItem(new CustomItemIdentification.InvalidVersion(frame, null)));
        assertTrue(TerminalItems.isTerminalItem(new CustomItemIdentification.MaterialMismatch(frame, Material.STICK)));
        assertTrue(TerminalItems.isTerminalItem(new CustomItemIdentification.Valid(TerminalItems.AUTO_SELL_TERMINAL)));
        assertTrue(TerminalItems.isTerminalItem(new CustomItemIdentification.Outdated(TerminalItems.AUTO_SELL_TERMINAL, 0)));
    }

    @Test
    void onlyAValidAutoSellTerminalIsPlaceable() {
        CustomItemDefinition terminal = TerminalItems.AUTO_SELL_TERMINAL;
        assertTrue(TerminalItems.isPlaceable(new CustomItemIdentification.Valid(terminal)));
        assertFalse(TerminalItems.isPlaceable(new CustomItemIdentification.Valid(TerminalItems.TERMINAL_FRAME)));
        assertFalse(TerminalItems.isPlaceable(new CustomItemIdentification.Outdated(terminal, 0)));
        assertFalse(TerminalItems.isPlaceable(new CustomItemIdentification.InvalidVersion(terminal, null)));
        assertFalse(TerminalItems.isPlaceable(new CustomItemIdentification.MaterialMismatch(terminal, Material.CHEST)));
        assertFalse(TerminalItems.isPlaceable(new CustomItemIdentification.Valid(CompressionItems.CONDENSED_BONE_MEAL)));
        assertFalse(TerminalItems.isPlaceable(new CustomItemIdentification.NotCustom()));
    }

    @Test
    void vanillaAndOtherItemsAreNotTerminalItems() {
        assertFalse(TerminalItems.isTerminalItem(new CustomItemIdentification.NotCustom()));
        assertFalse(TerminalItems.isTerminalItem(new CustomItemIdentification.Malformed("Terminal_Frame")));
        assertFalse(TerminalItems.isTerminalItem(new CustomItemIdentification.Unregistered("terminal_core")));
        assertFalse(TerminalItems.isTerminalItem(new CustomItemIdentification.Valid(CompressionItems.CONDENSED_BONE_MEAL)));
        assertFalse(TerminalItems.isTerminalItem(new CustomItemIdentification.Valid(TestCustomItems.TEST_CUSTOM_ITEM)));
    }

    @Test
    void isTerminalItemRejectsNull() {
        assertThrows(NullPointerException.class, () -> TerminalItems.isTerminalItem(null));
    }
}
