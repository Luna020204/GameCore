package com.ourserver.gamecore.common.item;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestCustomItemsTest {

    @Test
    void testItemIsStickVersionTwo() {
        assertEquals("test_custom_item", TestCustomItems.TEST_CUSTOM_ITEM.id());
        assertEquals(Material.STICK, TestCustomItems.TEST_CUSTOM_ITEM.baseMaterial());
        assertEquals(2, TestCustomItems.TEST_CUSTOM_ITEM.version());
    }

    @Test
    void testItemHasReadableNameAndDevelopmentLore() {
        CustomItemAppearance appearance = TestCustomItems.TEST_CUSTOM_ITEM.appearance();
        PlainTextComponentSerializer plain = PlainTextComponentSerializer.plainText();

        assertEquals("테스트 커스텀 아이템", plain.serialize(appearance.name()));
        assertEquals(List.of("개발용 테스트 아이템", "GC-004 PDC 식별 확인용"),
                appearance.lore().stream().map(plain::serialize).toList());
    }

    @Test
    void everyTestItemIdHasTestPrefix() {
        TestCustomItems.DEFINITIONS.forEach(definition -> assertTrue(
                definition.id().startsWith(TestCustomItems.ID_PREFIX),
                "test item without prefix: " + definition.id()));
    }

    @Test
    void registerAllAddsTestItems() {
        CustomItemRegistry.Builder builder = CustomItemRegistry.builder(material -> true);
        TestCustomItems.registerAll(builder);

        assertEquals(TestCustomItems.DEFINITIONS, builder.build().getAll());
    }

    @Test
    void registryWithoutTestItemsDoesNotKnowThem() {
        CustomItemRegistry registry = CustomItemRegistry.builder(material -> true).build();

        assertEquals(new CustomItemLookup.Unregistered("test_custom_item"),
                registry.lookup("test_custom_item"));
    }

    @Test
    void enabledOnlyForExplicitTrue() {
        assertTrue(TestCustomItems.isEnabled(config("debug:\n  item-test-commands: true\n")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "debug:\n  item-test-commands: false\n",
            "debug:\n  item-test-commands: \"true\"\n",
            "debug:\n  item-test-commands: 1\n",
            "debug: true\n"
    })
    void disabledForMissingOrNonBooleanValues(String yaml) {
        assertFalse(TestCustomItems.isEnabled(config(yaml)));
    }

    @Test
    void bundledConfigKeepsTestCommandsOff() throws Exception {
        YamlConfiguration bundled = resource("config.yml");

        assertTrue(bundled.isBoolean(TestCustomItems.CONFIG_PATH));
        assertFalse(TestCustomItems.isEnabled(bundled));
    }

    @Test
    void adminPermissionDefaultsToOp() throws Exception {
        YamlConfiguration plugin = resource("plugin.yml");

        assertEquals("op", plugin.getString("permissions." + CustomItemTestCommand.PERMISSION + ".default"));
    }

    private static YamlConfiguration config(String yaml) {
        YamlConfiguration config = new YamlConfiguration();
        try {
            config.loadFromString(yaml);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        return config;
    }

    private static YamlConfiguration resource(String name) throws Exception {
        try (InputStream in = TestCustomItemsTest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(in, name + " is not on the classpath");
            try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                return YamlConfiguration.loadConfiguration(reader);
            }
        }
    }
}
