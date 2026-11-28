package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemAppearance;
import com.ourserver.gamecore.common.item.CustomItemDefinition;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemRegistry;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Condensed tools: a sword, pickaxe, axe, shovel and hoe of condensed iron, condensed gold and
 * condensed diamond, crafted in the vanilla tool shapes with condensed items (576 raw each) in place
 * of ingots or diamonds, and ordinary sticks. Among themselves condensed iron &lt; condensed gold
 * &lt; condensed diamond in durability, mining speed and attack.
 *
 * <p>Each tool is a netherite tool underneath, so it can mine everything, drawn with its own
 * material's look. Every condensed tool will get a special ability later; {@link #isCondensedTool}
 * is how that code will recognise one.
 *
 * <p>Everything here is plain data, testable without a server; {@link CondensedToolCraft} applies it.
 */
public final class CondensedTools {

    /** The three condensed materials, weakest first. */
    public enum Grade {
        IRON(CompressionItems.CONDENSED_IRON, "Condensed Iron", NamedTextColor.WHITE, "iron", 3000, 10, 1),
        GOLD(CompressionItems.CONDENSED_GOLD, "Condensed Gold", NamedTextColor.GOLD, "golden", 4500, 17, 2),
        DIAMOND(CompressionItems.CONDENSED_DIAMOND, "Condensed Diamond", NamedTextColor.AQUA, "diamond", 6000, 26, 3);

        private final CustomItemDefinition material;
        private final String title;
        private final NamedTextColor colour;
        private final String look;
        private final int durability;
        private final int miningBonus;
        private final int extraDamage;

        Grade(CustomItemDefinition material, String title, NamedTextColor colour, String look, int durability,
              int miningBonus, int extraDamage) {
            this.material = material;
            this.title = title;
            this.colour = colour;
            this.look = look;
            this.durability = durability;
            this.miningBonus = miningBonus;
            this.extraDamage = extraDamage;
        }

        /** The condensed item this grade is made from. */
        public CustomItemDefinition material() {
            return material;
        }

        /** Uses before the tool breaks (a netherite tool has 2,031). */
        public int durability() {
            return durability;
        }

        /** Added to mining speed, like Efficiency (III is 10, V is 26). */
        public int miningBonus() {
            return miningBonus;
        }

        /** Attack damage above a netherite tool of the same kind. */
        public int extraDamage() {
            return extraDamage;
        }
    }

    /** The five tools, with their vanilla recipe shape and netherite stats. */
    public enum Kind {
        SWORD("Sword", List.of("C", "C", "S"), false, 8, 1.6),
        PICKAXE("Pickaxe", List.of("CCC", " S ", " S "), false, 6, 1.2),
        AXE("Axe", List.of("CC", "CS", " S"), true, 10, 1.0),
        SHOVEL("Shovel", List.of("C", "S", "S"), false, 6.5, 1.0),
        HOE("Hoe", List.of("CC", " S", " S"), true, 1, 4.0);

        private final String title;
        private final List<String> shape;
        private final boolean mirrorable;
        private final double netheriteDamage;
        private final double attackSpeed;

        Kind(String title, List<String> shape, boolean mirrorable, double netheriteDamage, double attackSpeed) {
            this.title = title;
            this.shape = shape;
            this.mirrorable = mirrorable;
            this.netheriteDamage = netheriteDamage;
            this.attackSpeed = attackSpeed;
        }

        /** The netherite tool each condensed tool is underneath. */
        public Material base() {
            return Material.valueOf("NETHERITE_" + name());
        }

        /** Rows of the recipe: C a condensed item, S a stick, space empty. */
        public List<String> shape() {
            return shape;
        }

        public double attackSpeed() {
            return attackSpeed;
        }
    }

    /** One condensed tool. */
    public record Tool(Grade grade, Kind kind, CustomItemDefinition definition) {

        /** Total attack damage, a netherite tool's plus the grade's extra (the hoe stays at 1). */
        public double attackDamage() {
            return kind == Kind.HOE ? kind.netheriteDamage : kind.netheriteDamage + grade.extraDamage;
        }

        /** The vanilla item whose look it borrows, such as {@code minecraft:golden_pickaxe}. */
        public String lookKey() {
            return grade.look + "_" + kind.name().toLowerCase(Locale.ROOT);
        }
    }

    private static final Map<String, Tool> TOOLS = build();

    private CondensedTools() {
    }

    private static Map<String, Tool> build() {
        Map<String, Tool> tools = new LinkedHashMap<>();
        for (Grade grade : Grade.values()) {
            for (Kind kind : Kind.values()) {
                String id = "condensed_" + grade.name().toLowerCase(Locale.ROOT) + "_" + kind.name().toLowerCase(Locale.ROOT);
                Tool draft = new Tool(grade, kind, null);
                CustomItemDefinition definition = new CustomItemDefinition(id, kind.base(), 1, CustomItemAppearance.of(
                        Component.text(grade.title + " " + kind.title, grade.colour).decoration(TextDecoration.ITALIC, false),
                        lore("Condensed tool", NamedTextColor.LIGHT_PURPLE),
                        lore("Durability " + grade.durability + ", mining speed +" + grade.miningBonus
                                + (kind == Kind.HOE ? "" : ", attack " + trim(draft.attackDamage())), NamedTextColor.GRAY),
                        lore("Special ability: coming soon", NamedTextColor.DARK_GRAY))
                        .withEnchantGlint());
                tools.put(id, new Tool(grade, kind, definition));
            }
        }
        return Collections.unmodifiableMap(tools);
    }

    private static Component lore(String text, NamedTextColor colour) {
        return Component.text(text, colour).decoration(TextDecoration.ITALIC, false);
    }

    private static String trim(double value) {
        return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value);
    }

    /** Every condensed tool, by item ID, grade by grade. */
    public static Map<String, Tool> all() {
        return TOOLS;
    }

    /** The {@link com.ourserver.gamecore.common.item.CustomItemProvider} for condensed tools. */
    public static void registerItems(CustomItemRegistry.Builder builder) {
        TOOLS.values().forEach(tool -> builder.register(tool.definition()));
    }

    /** Whether an item is a condensed tool; the hook for their special abilities. */
    public static boolean isCondensedTool(CustomItemIdentification identification) {
        return identification instanceof CustomItemIdentification.Valid valid && TOOLS.containsKey(valid.definition().id());
    }

    /** What a crafting table slot holds, for matching without an ItemStack. */
    public enum Slot { EMPTY, STICK, OTHER }

    /**
     * The tool a 3 × 3 crafting grid makes, if any: the slots in reading order, each either a condensed
     * item ({@code condensed}, the grade's material) or a {@link Slot}. The shape may sit anywhere in
     * the grid, and the axe and hoe may be mirrored, as in vanilla. Every condensed slot must be the same
     * grade. A 2 × 2 grid never makes one: every tool is three rows tall.
     */
    public static Optional<Tool> craft(List<Optional<Grade>> condensed, List<Slot> slots) {
        Objects.requireNonNull(condensed, "condensed");
        Objects.requireNonNull(slots, "slots");
        if (condensed.size() != 9 || slots.size() != 9) {
            return Optional.empty();
        }
        Grade grade = null;
        for (Optional<Grade> slot : condensed) {
            if (slot.isPresent()) {
                if (grade != null && grade != slot.get()) {
                    return Optional.empty();
                }
                grade = slot.get();
            }
        }
        if (grade == null) {
            return Optional.empty();
        }
        for (Kind kind : Kind.values()) {
            for (List<String> shape : shapes(kind)) {
                if (fits(shape, condensed, slots)) {
                    return Optional.of(TOOLS.get("condensed_" + grade.name().toLowerCase(Locale.ROOT) + "_"
                            + kind.name().toLowerCase(Locale.ROOT)));
                }
            }
        }
        return Optional.empty();
    }

    private static List<List<String>> shapes(Kind kind) {
        List<List<String>> shapes = new ArrayList<>();
        shapes.add(kind.shape);
        if (kind.mirrorable) {
            List<String> mirrored = new ArrayList<>();
            for (String row : kind.shape) {
                mirrored.add(new StringBuilder(row).reverse().toString());
            }
            shapes.add(mirrored);
        }
        return shapes;
    }

    // Whether the shape, at some offset, matches the grid exactly with nothing else in it.
    private static boolean fits(List<String> shape, List<Optional<Grade>> condensed, List<Slot> slots) {
        int height = shape.size();
        int width = shape.getFirst().length();
        for (int top = 0; top + height <= 3; top++) {
            for (int left = 0; left + width <= 3; left++) {
                if (fitsAt(shape, top, left, condensed, slots)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean fitsAt(List<String> shape, int top, int left, List<Optional<Grade>> condensed, List<Slot> slots) {
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 3; column++) {
                int index = row * 3 + column;
                int shapeRow = row - top;
                int shapeColumn = column - left;
                char wanted = shapeRow >= 0 && shapeRow < shape.size() && shapeColumn >= 0
                        && shapeColumn < shape.getFirst().length() ? shape.get(shapeRow).charAt(shapeColumn) : ' ';
                boolean ok = switch (wanted) {
                    case 'C' -> condensed.get(index).isPresent();
                    case 'S' -> condensed.get(index).isEmpty() && slots.get(index) == Slot.STICK;
                    default -> condensed.get(index).isEmpty() && slots.get(index) == Slot.EMPTY;
                };
                if (!ok) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The grade whose material this is, if it is condensed iron, gold or diamond. */
    public static Optional<Grade> gradeOf(CustomItemIdentification identification) {
        if (identification instanceof CustomItemIdentification.Valid valid) {
            for (Grade grade : Grade.values()) {
                if (grade.material.equals(valid.definition())) {
                    return Optional.of(grade);
                }
            }
        }
        return Optional.empty();
    }
}
