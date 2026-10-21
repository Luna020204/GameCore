package com.ourserver.gamecore.common.item;

import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

class CustomItemKeysTest {

    private static final NamespacedKey ITEM_ID = new NamespacedKey("gamecore", CustomItemKeys.ITEM_ID);
    private static final NamespacedKey ITEM_VERSION = new NamespacedKey("gamecore", CustomItemKeys.ITEM_VERSION);

    @Test
    void acceptsDistinctKeys() {
        new CustomItemKeys(ITEM_ID, ITEM_VERSION);
    }

    @Test
    void rejectsNullKeys() {
        assertThrows(NullPointerException.class, () -> new CustomItemKeys(null, ITEM_VERSION));
        assertThrows(NullPointerException.class, () -> new CustomItemKeys(ITEM_ID, null));
    }

    @Test
    void rejectsSameKeyForIdAndVersion() {
        assertThrows(IllegalArgumentException.class, () -> new CustomItemKeys(ITEM_ID, ITEM_ID));
    }

    @Test
    void forPluginRejectsNull() {
        assertThrows(NullPointerException.class, () -> CustomItemKeys.forPlugin(null));
    }
}
