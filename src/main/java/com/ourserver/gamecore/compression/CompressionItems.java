package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemAppearance;
import com.ourserver.gamecore.common.item.CustomItemDefinition;
import com.ourserver.gamecore.common.item.CustomItemProvider;
import com.ourserver.gamecore.common.item.CustomItemRegistry;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The custom item definitions of the enabled {@link CompressionVariant}s. Only these are
 * registered; resources and tiers that are not enabled have no item.
 *
 * <p>{@link #registerItems} is the {@link CustomItemProvider} for compression.
 */
public final class CompressionItems {

    private static final String ID_PREFIX = "condensed_";

    public static final CustomItemDefinition CONDENSED_BONE_MEAL = new CustomItemDefinition(
            idFor(new CompressionVariant(CompressionResource.BONE_MEAL, CompressionTier.TIER_1)),
            CompressionResource.BONE_MEAL.rawMaterial(),
            1,
            CustomItemAppearance.of(
                    Component.text("Condensed Bone Meal", NamedTextColor.WHITE)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("원본 본밀 " + CompressionTier.TIER_1.rawAmount() + "개", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false))
                    .withEnchantGlint());

    public static final CustomItemDefinition CONDENSED_IRON = condensed(CompressionResource.IRON, "Condensed Iron",
            NamedTextColor.WHITE, "철 주괴");
    public static final CustomItemDefinition CONDENSED_GOLD = condensed(CompressionResource.GOLD, "Condensed Gold",
            NamedTextColor.GOLD, "금 주괴");
    public static final CustomItemDefinition CONDENSED_DIAMOND = condensed(CompressionResource.DIAMOND, "Condensed Diamond",
            NamedTextColor.AQUA, "다이아몬드");

    private static CustomItemDefinition condensed(CompressionResource resource, String name, NamedTextColor colour,
                                                  String raw) {
        return new CustomItemDefinition(
                idFor(new CompressionVariant(resource, CompressionTier.TIER_1)),
                resource.rawMaterial(),
                1,
                CustomItemAppearance.of(
                        Component.text(name, colour).decoration(TextDecoration.ITALIC, false),
                        Component.text("원본 " + raw + " " + CompressionTier.TIER_1.rawAmount() + "개", NamedTextColor.GRAY)
                                .decoration(TextDecoration.ITALIC, false),
                        Component.text("응축 장비의 재료", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false))
                        .withEnchantGlint());
    }

    // One definition per enabled variant, in CompressionVariant.ENABLED order.
    private static final Map<CompressionVariant, CustomItemDefinition> DEFINITIONS = buildDefinitions();

    private CompressionItems() {
    }

    /**
     * The item ID of a variant. Tier 1 is {@code condensed_<resource>}; the IDs of higher
     * tiers are not decided yet, so asking for one fails.
     */
    public static String idFor(CompressionVariant variant) {
        Objects.requireNonNull(variant, "variant");
        if (variant.tier() != CompressionTier.TIER_1) {
            throw new IllegalArgumentException("No item ID rule for " + variant.tier() + " yet: " + variant);
        }
        return ID_PREFIX + variant.resource().idName();
    }

    /** All registered compression definitions, keyed by variant, in enabled order. */
    public static Map<CompressionVariant, CustomItemDefinition> definitions() {
        return DEFINITIONS;
    }

    /** The {@link CustomItemProvider} for compression: {@code CompressionItems::registerItems}. */
    public static void registerItems(CustomItemRegistry.Builder builder) {
        Objects.requireNonNull(builder, "builder");
        DEFINITIONS.values().forEach(builder::register);
    }

    private static Map<CompressionVariant, CustomItemDefinition> buildDefinitions() {
        Map<CompressionVariant, CustomItemDefinition> byVariant = new LinkedHashMap<>();
        for (CompressionVariant variant : CompressionVariant.ENABLED) {
            byVariant.put(variant, definitionOf(variant));
        }
        return Collections.unmodifiableMap(byVariant);
    }

    private static CustomItemDefinition definitionOf(CompressionVariant variant) {
        if (variant.tier() == CompressionTier.TIER_1) {
            switch (variant.resource()) {
                case BONE_MEAL -> {
                    return CONDENSED_BONE_MEAL;
                }
                case IRON -> {
                    return CONDENSED_IRON;
                }
                case GOLD -> {
                    return CONDENSED_GOLD;
                }
                case DIAMOND -> {
                    return CONDENSED_DIAMOND;
                }
                default -> {
                }
            }
        }
        throw new IllegalStateException("Enabled variant " + variant + " has no item definition");
    }
}
