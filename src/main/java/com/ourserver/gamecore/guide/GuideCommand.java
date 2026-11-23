package com.ourserver.gamecore.guide;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;

import java.util.Objects;

/**
 * {@code /guide [claim|sell|condense|terminal]}: how the server works, for new players (GDD 9.4,
 * 9.5 "how well new players understand errors"). Static text, so it also works from the console and
 * touches neither the database nor the world.
 *
 * <p>A player joining for the first time is told once that the guide exists.
 */
public final class GuideCommand implements Listener {

    public static final String NAME = "guide";
    public static final String PERMISSION = "gamecore.guide";
    public static final String DESCRIPTION = "Explains how the server works";

    /** The config key for the server's name, shown in the first-join welcome. */
    public static final String SERVER_NAME_KEY = "server-name";

    static final Component FIRST_JOIN = firstJoin("");

    private final Plugin plugin;
    private final Component firstJoin;

    public GuideCommand(Plugin plugin) {
        this(plugin, "");
    }

    /** {@code serverName} is shown in the welcome; blank leaves it out. */
    public GuideCommand(Plugin plugin, String serverName) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.firstJoin = firstJoin(Objects.requireNonNull(serverName, "serverName"));
    }

    /** "Welcome to NAME!" (or "Welcome!" without a name) and a pointer to /guide. */
    static Component firstJoin(String serverName) {
        String name = serverName.strip();
        return MiniMessage.miniMessage().deserialize(
                "<gold>Welcome" + (name.isEmpty() ? "" : " to <name>") + "!</gold> <gray>Type <yellow>/guide</yellow>"
                        + " to learn how claims, selling and Auto-Sell Terminals work.",
                Placeholder.unparsed("name", name));
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> show(context.getSource(), GuidePages.Topic.OVERVIEW));
        for (GuidePages.Topic topic : GuidePages.Topic.values()) {
            if (topic != GuidePages.Topic.OVERVIEW) {
                root.then(Commands.literal(topic.word()).executes(context -> show(context.getSource(), topic)));
            }
        }
        return root.build();
    }

    private static int show(CommandSourceStack source, GuidePages.Topic topic) {
        source.getSender().sendMessage(GuidePages.page(topic));
        return Command.SINGLE_SUCCESS;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!player.hasPlayedBefore() && player.hasPermission(PERMISSION)) {
            player.sendMessage(firstJoin);
        }
    }
}
