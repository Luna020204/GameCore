package com.ourserver.gamecore.common.item;

/**
 * Test-only access to registry builders for tests in other packages. The real base
 * material check needs a running server, so these builders skip it.
 */
public final class TestRegistries {

    private TestRegistries() {
    }

    public static CustomItemRegistry.Builder builderWithoutMaterialCheck() {
        return CustomItemRegistry.builder(material -> true);
    }
}
