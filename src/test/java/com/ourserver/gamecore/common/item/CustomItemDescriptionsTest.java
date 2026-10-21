package com.ourserver.gamecore.common.item;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomItemDescriptionsTest {

    private static final CustomItemDefinition ITEM = TestCustomItems.TEST_CUSTOM_ITEM;

    @Test
    void everyResultNamesItsKind() {
        List<CustomItemIdentification> results = List.of(
                new CustomItemIdentification.NotCustom(),
                new CustomItemIdentification.Valid(ITEM),
                new CustomItemIdentification.Outdated(ITEM, 1),
                new CustomItemIdentification.Malformed("Bad ID"),
                new CustomItemIdentification.Unregistered("test_unknown"),
                new CustomItemIdentification.MaterialMismatch(ITEM, Material.STONE),
                new CustomItemIdentification.InvalidVersion(ITEM, 3)
        );

        for (CustomItemIdentification result : results) {
            String kind = result.getClass().getSimpleName();
            assertTrue(plain(result).startsWith(kind + ":"), "missing kind in: " + plain(result));
        }
    }

    @Test
    void validShowsIdAndVersion() {
        assertEquals("Valid: test_custom_item v2", plain(new CustomItemIdentification.Valid(ITEM)));
    }

    @Test
    void materialMismatchShowsBothMaterials() {
        String text = plain(new CustomItemIdentification.MaterialMismatch(ITEM, Material.STONE));

        assertTrue(text.contains("STICK"), text);
        assertTrue(text.contains("STONE"), text);
    }

    @Test
    void missingVersionIsShownAsMissing() {
        String text = plain(new CustomItemIdentification.InvalidVersion(ITEM, null));

        assertTrue(text.contains("없음"), text);
    }

    @Test
    void nonStringIdIsShownAsNotAString() {
        String text = plain(new CustomItemIdentification.Malformed(null));

        assertTrue(text.contains("문자열 아님"), text);
    }

    @Test
    void tagsInForgedIdAreShownAsText() {
        String text = plain(new CustomItemIdentification.Malformed("<red>fake</red>"));

        assertTrue(text.contains("<red>fake</red>"), text);
    }

    private static String plain(CustomItemIdentification result) {
        return PlainTextComponentSerializer.plainText().serialize(CustomItemDescriptions.describe(result));
    }
}
