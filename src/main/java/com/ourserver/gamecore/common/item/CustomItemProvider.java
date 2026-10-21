package com.ourserver.gamecore.common.item;

/**
 * Registers a feature module's custom item definitions, for example the
 * condensed items of Compression or the Auto-Sell Terminal items. Called once
 * from {@link CustomItems#create}, before the registry is frozen.
 */
@FunctionalInterface
public interface CustomItemProvider {

    void registerItems(CustomItemRegistry.Builder builder);
}
