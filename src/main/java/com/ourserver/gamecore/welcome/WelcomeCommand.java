package com.ourserver.gamecore.welcome;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Objects;

/**
 * {@code /gcwelcome}: plays the chat welcome to the operator who types it, the same way a new player
 * sees it on their first join, however long they have played and even while {@code welcome.enabled}
 * is false. Only the sender sees it.
 */
public final class WelcomeCommand {

    public static final String NAME = "gcwelcome";
    public static final String PERMISSION = "gamecore.admin";
    public static final String DESCRIPTION = "Shows you the chat welcome new arrivals see";

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final Plugin plugin;
    private final WelcomeChat welcome;

    public WelcomeCommand(Plugin plugin, WelcomeChat welcome) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.welcome = Objects.requireNonNull(welcome, "welcome");
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> preview(context.getSource()))
                .build();
    }

    private int preview(CommandSourceStack source) {
        if (!(source.getSender() instanceof Player player)) {
            source.getSender().sendMessage(MINI_MESSAGE.deserialize("<red>Only players can preview the chat welcome."));
            return 0;
        }
        if (!welcome.settings().enabled()) {
            player.sendMessage(MINI_MESSAGE.deserialize(
                    "<yellow>Preview only: the chat welcome is off for joins (welcome.enabled: false)."));
        }
        welcome.preview(player.getUniqueId());
        return Command.SINGLE_SUCCESS;
    }
}
