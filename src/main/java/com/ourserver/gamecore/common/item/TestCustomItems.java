package com.ourserver.gamecore.common.item;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import java.util.List;
import java.util.Objects;

/**
 * Development-only item definitions for checking PDC identification on a real
 * server with {@link CustomItemTestCommand}. They are registered only when
 * {@value #CONFIG_PATH} is true, so production servers never know them.
 */
public final class TestCustomItems {

    public static final String CONFIG_PATH = "debug.item-test-commands";
    public static final String ID_PREFIX = "test_";

    // Version 2, so stored versions 1, 2 and 3 show Outdated, Valid and InvalidVersion.
    public static final CustomItemDefinition TEST_CUSTOM_ITEM = new CustomItemDefinition(
            "test_custom_item", Material.STICK, 2,
            CustomItemAppearance.of(
                    Component.text("테스트 커스텀 아이템", NamedTextColor.YELLOW),
                    Component.text("개발용 테스트 아이템", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("GC-004 PDC 식별 확인용", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false)));

    public static final List<CustomItemDefinition> DEFINITIONS = List.of(TEST_CUSTOM_ITEM);

    private TestCustomItems() {
    }

    /** True only for an explicit boolean {@code true}; anything else keeps the commands off. */
    public static boolean isEnabled(ConfigurationSection config) {
        Objects.requireNonNull(config, "config");
        return config.isBoolean(CONFIG_PATH) && config.getBoolean(CONFIG_PATH);
    }

    /** The {@link CustomItemProvider} for the test items: {@code TestCustomItems::registerAll}. */
    public static void registerAll(CustomItemRegistry.Builder builder) {
        Objects.requireNonNull(builder, "builder");
        DEFINITIONS.forEach(builder::register);
    }
}
