package com.ourserver.gamecore.welcome;

import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WelcomeCommandTest {

    @Test
    void gcwelcomeIsAnOperatorPreviewWithNoArguments() {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> method.getName().equals("isEnabled") ? Boolean.TRUE : null);
        WelcomeChat welcome = new WelcomeChat(WelcomeSettings.parse(key -> null),
                new WelcomeSessions((delay, period, step) -> () -> { }, id -> java.util.Optional.empty()));

        CommandNode<CommandSourceStack> node = new WelcomeCommand(plugin, welcome).build();

        assertEquals("gcwelcome", node.getName());
        assertNotNull(node.getCommand());
        assertTrue(node.getChildren().isEmpty());
        assertEquals("gamecore.admin", WelcomeCommand.PERMISSION);
    }
}
