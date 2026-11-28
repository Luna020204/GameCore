package com.ourserver.gamecore.quarry;

import com.ourserver.gamecore.common.item.CustomItemAppearance;
import com.ourserver.gamecore.common.item.CustomItemDefinition;
import com.ourserver.gamecore.common.item.CustomItemIdentification;
import com.ourserver.gamecore.common.item.CustomItemRegistry;
import com.ourserver.gamecore.economy.MarketResource;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;

import java.util.Optional;

/**
 * The gems mined in the quarry, commonest first. Each is a custom item (an echo shard underneath,
 * drawn with another item's look) and its own market resource, sold to the server at a fixed price
 * ({@link QuarrySettings}). Gems cannot be used in any recipe.
 */
public enum QuarryGems {

    QUARTZ("quartz_gem", "Quartz Gem", NamedTextColor.WHITE, "quartz", "0.1", "30"),
    AMETHYST("amethyst_gem", "Amethyst Gem", NamedTextColor.LIGHT_PURPLE, "amethyst_shard", "0.03", "100"),
    PRISMARINE("prismarine_gem", "Prismarine Gem", NamedTextColor.AQUA, "prismarine_crystals", "0.0075", "400"),
    FLUXITE("fluxite", "Fluxite", NamedTextColor.GOLD, "nether_star", "0.001", "2000");

    private final String id;
    private final String title;
    private final NamedTextColor colour;
    private final String look;
    private final String defaultChancePercent;
    private final String defaultPrice;
    private final CustomItemDefinition definition;

    QuarryGems(String id, String title, NamedTextColor colour, String look, String defaultChancePercent, String defaultPrice) {
        this.id = id;
        this.title = title;
        this.colour = colour;
        this.look = look;
        this.defaultChancePercent = defaultChancePercent;
        this.defaultPrice = defaultPrice;
        this.definition = new CustomItemDefinition(id, Material.ECHO_SHARD, 1, CustomItemAppearance.of(
                Component.text(title, colour).decoration(TextDecoration.ITALIC, false),
                Component.text("채석장에서 캔 보석", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                Component.text("/sell로 서버에 팔 수 있어요", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false))
                .withEnchantGlint());
    }

    /** The custom item ID, which is also the market resource code. */
    public String id() {
        return id;
    }

    public String title() {
        return title;
    }

    /** The vanilla item whose look the gem borrows, such as {@code minecraft:nether_star}. */
    public String look() {
        return look;
    }

    String defaultChancePercent() {
        return defaultChancePercent;
    }

    String defaultPrice() {
        return defaultPrice;
    }

    public CustomItemDefinition definition() {
        return definition;
    }

    /** The market resource this gem sells as. */
    public MarketResource resource() {
        return MarketResource.block(id);
    }

    /** The {@link com.ourserver.gamecore.common.item.CustomItemProvider} for the gems. */
    public static void registerItems(CustomItemRegistry.Builder builder) {
        for (QuarryGems gem : values()) {
            builder.register(gem.definition);
        }
    }

    /** The gem an item is, if it is one. */
    public static Optional<QuarryGems> of(CustomItemIdentification identification) {
        if (identification instanceof CustomItemIdentification.Valid valid) {
            for (QuarryGems gem : values()) {
                if (gem.definition.equals(valid.definition())) {
                    return Optional.of(gem);
                }
            }
        }
        return Optional.empty();
    }

    /** The market resource an item sells as, if it is a gem; for {@code SellableItems}. */
    public static Optional<MarketResource> resourceOf(CustomItemIdentification identification) {
        return of(identification).map(QuarryGems::resource);
    }
}
