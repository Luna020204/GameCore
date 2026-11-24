package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.claims.ClaimIndex;
import com.ourserver.gamecore.common.item.CustomItems;
import com.ourserver.gamecore.identity.permission.PermissionService;
import io.papermc.paper.command.brigadier.Commands;
import org.bukkit.plugin.Plugin;

import java.util.Objects;
import java.util.function.Function;

/**
 * Crafter Compression Mode (GC-301), behind {@code compression.crafter.enabled} (false by default).
 * While it is off nothing is registered: no listener, no Crafter Control menu, no {@code /crafter}
 * command, and every Crafter, including ones that still carry the mode, works the vanilla way.
 */
public final class CrafterCompressionFeature {

    /** Server ticks between two refreshes of the open Crafter Control menus. */
    static final long MENU_REFRESH_TICKS = 10L;

    private final Plugin plugin;
    private final CrafterCompressionListener listener;
    private final CrafterCommand command;
    private final CrafterControlActions menuActions;
    private final CrafterControlListener menuListener;
    private final CrafterPendingGuard pendingGuard;

    public CrafterCompressionFeature(Plugin plugin, CustomItems items, ClaimIndex claims, PermissionService permissions) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        Objects.requireNonNull(items, "items");
        Objects.requireNonNull(claims, "claims");
        Objects.requireNonNull(permissions, "permissions");
        CrafterBlocks blocks = new CrafterBlocks(plugin);
        CondensedRecipe recipe = CondensedRecipe.CONDENSED_BONE_MEAL;
        this.listener = new CrafterCompressionListener(plugin, blocks, claims, recipe, items.identifier(), items.factory());
        this.command = new CrafterCommand(plugin, blocks, claims, recipe, items.identifier());
        CrafterMenus menus = new CrafterMenus();
        this.menuActions = new CrafterControlActions(plugin, blocks, claims, permissions, recipe, items.identifier(),
                items.factory(), menus);
        this.menuListener = new CrafterControlListener(menus, menuActions, () -> plugin.getServer().getCurrentTick());
        this.pendingGuard = new CrafterPendingGuard(blocks);
    }

    /** Whether {@code compression.crafter.enabled} is true. */
    public static boolean enabled(Function<String, Object> config) {
        return CrafterCompression.enabled(config);
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(listener, plugin);
        plugin.getServer().getPluginManager().registerEvents(menuListener, plugin);
        plugin.getServer().getPluginManager().registerEvents(pendingGuard, plugin);
        listener.reportLoaded();
        plugin.getServer().getScheduler().runTaskTimer(plugin, menuActions::refreshAll, MENU_REFRESH_TICKS, MENU_REFRESH_TICKS);
    }

    public void register(Commands registrar) {
        command.register(registrar);
    }

    /** Closes open menus and drops queued crafts (their grids keep their items). The server cancels the tasks. */
    public void stop() {
        menuActions.closeAll();
        listener.stop();
    }
}
