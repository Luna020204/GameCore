package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemIdentification;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Condensed tools: fifteen of them, crafted in vanilla shapes, and iron < gold < diamond. */
class CondensedToolsTest {

    private static final CondensedTools.Grade I = CondensedTools.Grade.IRON;

    // A grid from three rows of three characters: C condensed (of the given grade), S stick, X anything else.
    private static Optional<CondensedTools.Tool> craft(CondensedTools.Grade grade, String... rows) {
        List<Optional<CondensedTools.Grade>> condensed = new ArrayList<>();
        List<CondensedTools.Slot> slots = new ArrayList<>();
        for (String row : rows) {
            for (char c : row.toCharArray()) {
                condensed.add(c == 'C' ? Optional.of(grade) : c == 'G' ? Optional.of(CondensedTools.Grade.GOLD) : Optional.empty());
                slots.add(switch (c) {
                    case 'S' -> CondensedTools.Slot.STICK;
                    case ' ' -> CondensedTools.Slot.EMPTY;
                    default -> CondensedTools.Slot.OTHER;
                });
            }
        }
        return CondensedTools.craft(condensed, slots);
    }

    @Test
    void thereAreFiveToolsOfEachOfThreeGrades() {
        assertEquals(15, CondensedTools.all().size());
        CondensedTools.Tool pickaxe = CondensedTools.all().get("condensed_gold_pickaxe");
        assertEquals(Material.NETHERITE_PICKAXE, pickaxe.definition().baseMaterial(), "mines everything");
        assertEquals("golden_pickaxe", pickaxe.lookKey());
        assertTrue(CondensedTools.isCondensedTool(new CustomItemIdentification.Valid(pickaxe.definition())));
        assertFalse(CondensedTools.isCondensedTool(new CustomItemIdentification.Valid(CompressionItems.CONDENSED_GOLD)));
    }

    @Test
    void ironIsWeakerThanGoldWhichIsWeakerThanDiamond() {
        CondensedTools.Grade[] grades = CondensedTools.Grade.values();
        for (int i = 1; i < grades.length; i++) {
            assertTrue(grades[i - 1].durability() < grades[i].durability());
            assertTrue(grades[i - 1].miningBonus() < grades[i].miningBonus());
            assertTrue(grades[i - 1].extraDamage() < grades[i].extraDamage());
        }
        assertTrue(CondensedTools.Grade.IRON.durability() > 2031, "above a netherite tool");
        assertEquals(9, CondensedTools.all().get("condensed_iron_sword").attackDamage());
        assertEquals(11, CondensedTools.all().get("condensed_diamond_sword").attackDamage());
    }

    @Test
    void theVanillaShapesMakeTheTools() {
        assertEquals("condensed_iron_pickaxe", craft(I, "CCC", " S ", " S ").orElseThrow().definition().id());
        assertEquals("condensed_iron_sword", craft(I, "  C", "  C", "  S").orElseThrow().definition().id(), "in any column");
        assertEquals("condensed_iron_axe", craft(I, "CC ", "CS ", " S ").orElseThrow().definition().id());
        assertEquals("condensed_iron_axe", craft(I, " CC", " SC", " S ").orElseThrow().definition().id(), "mirrored");
        assertEquals("condensed_iron_shovel", craft(I, " C ", " S ", " S ").orElseThrow().definition().id());
        assertEquals("condensed_iron_hoe", craft(I, "CC ", " S ", " S ").orElseThrow().definition().id());
        assertEquals("condensed_diamond_pickaxe",
                craft(CondensedTools.Grade.DIAMOND, "CCC", " S ", " S ").orElseThrow().definition().id());
    }

    @Test
    void anythingElseInTheGridOrMixedGradesMakeNothing() {
        assertTrue(craft(I, "CCC", " S ", " SX").isEmpty(), "an extra item");
        assertTrue(craft(I, "CCC", " S ", "   ").isEmpty(), "a missing stick");
        assertTrue(craft(I, "CGC", " S ", " S ").isEmpty(), "iron and gold together");
        assertTrue(craft(I, "CCC", " X ", " S ").isEmpty(), "something else where a stick goes");
        assertTrue(CondensedTools.craft(List.of(Optional.of(I), Optional.empty(), Optional.empty(), Optional.empty()),
                List.of(CondensedTools.Slot.OTHER, CondensedTools.Slot.STICK, CondensedTools.Slot.EMPTY, CondensedTools.Slot.EMPTY))
                .isEmpty(), "the 2 x 2 grid");
    }

    @Test
    void theGradeIsReadFromTheCondensedItem() {
        assertEquals(Optional.of(CondensedTools.Grade.DIAMOND),
                CondensedTools.gradeOf(new CustomItemIdentification.Valid(CompressionItems.CONDENSED_DIAMOND)));
        assertTrue(CondensedTools.gradeOf(new CustomItemIdentification.Valid(CompressionItems.CONDENSED_BONE_MEAL)).isEmpty());
        assertTrue(CondensedTools.gradeOf(new CustomItemIdentification.NotCustom()).isEmpty());
    }
}
