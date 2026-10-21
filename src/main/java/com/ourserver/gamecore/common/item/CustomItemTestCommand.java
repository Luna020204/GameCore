package com.ourserver.gamecore.common.item;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.persistence.PersistentDataContainerView;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import java.util.Map;
import java.util.Objects;

/**
 * Development-only admin commands for checking PDC identification on a real
 * server. Not a gameplay command: register it only when
 * {@link TestCustomItems#isEnabled} is true.
 *
 * <ul>
 *   <li>{@code /gamecore item give <id>} gives one registered custom item.</li>
 *   <li>{@code /gamecore item inspect} identifies the item in the main hand.</li>
 * </ul>
 */
public final class CustomItemTestCommand {

    public static final String PERMISSION = "gamecore.admin";
    public static final String DESCRIPTION = "GameCore item test commands (development only)";

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final CustomItemRegistry registry;
    private final CustomItemIdentifier identifier;
    private final CustomItemFactory factory;
    private final CustomItemKeys keys;

    public CustomItemTestCommand(CustomItems items) {
        Objects.requireNonNull(items, "items");
        this.registry = items.registry();
        this.identifier = items.identifier();
        this.factory = items.factory();
        this.keys = items.keys();
    }

    public LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal("gamecore")
                .requires(source -> source.getSender().hasPermission(PERMISSION))
                .then(Commands.literal("item")
                        .then(Commands.literal("give")
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .suggests((context, builder) -> {
                                            String typed = builder.getRemainingLowerCase();
                                            registry.getAll().stream()
                                                    .map(CustomItemDefinition::id)
                                                    .filter(id -> id.startsWith(typed))
                                                    .forEach(builder::suggest);
                                            return builder.buildFuture();
                                        })
                                        .executes(this::give)))
                        .then(Commands.literal("inspect")
                                .executes(this::inspect)))
                .build();
    }

    private int give(CommandContext<CommandSourceStack> context) {
        CommandSender sender = context.getSource().getSender();
        if (!(context.getSource().getExecutor() instanceof Player player)) {
            sender.sendMessage(error("플레이어만 아이템을 받을 수 있습니다."));
            return 0;
        }

        String rawId = StringArgumentType.getString(context, "id");
        CustomItemDefinition definition;
        switch (registry.lookup(rawId)) {
            case CustomItemLookup.Malformed malformed -> {
                sender.sendMessage(error("ID 형식이 잘못됐습니다: <id>", rawId));
                return 0;
            }
            case CustomItemLookup.Unregistered unregistered -> {
                sender.sendMessage(error("등록되지 않은 ID입니다: <id>", rawId));
                return 0;
            }
            case CustomItemLookup.Valid valid -> definition = valid.definition();
        }

        ItemStack item = factory.create(definition);
        // A single item either fits whole or not at all, so a leftover means
        // nothing was added. It is not dropped, so a full inventory gives nothing.
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(item);
        if (!leftover.isEmpty()) {
            sender.sendMessage(error("인벤토리가 가득 차서 <id>을(를) 지급하지 않았습니다.", definition.id()));
            return 0;
        }

        sender.sendMessage(MINI_MESSAGE.deserialize(
                "<green><player>에게 <id> v<version>을(를) 지급했습니다.",
                Placeholder.unparsed("player", player.getName()),
                Placeholder.unparsed("id", definition.id()),
                Placeholder.unparsed("version", String.valueOf(definition.version()))));
        return Command.SINGLE_SUCCESS;
    }

    private int inspect(CommandContext<CommandSourceStack> context) {
        CommandSender sender = context.getSource().getSender();
        if (!(context.getSource().getExecutor() instanceof Player player)) {
            sender.sendMessage(error("플레이어만 손에 든 아이템을 검사할 수 있습니다."));
            return 0;
        }

        ItemStack item = player.getInventory().getItemInMainHand();
        if (item.isEmpty()) {
            sender.sendMessage(error("주 손에 아이템을 들고 실행하세요."));
            return 0;
        }

        PersistentDataContainerView pdc = item.getPersistentDataContainer();
        sender.sendMessage(Component.text("[GameCore] 아이템 검사"));
        sender.sendMessage(Component.text("판정: ").append(CustomItemDescriptions.describe(identifier.identify(item))));
        sender.sendMessage(line("재료", item.getType().name()));
        sender.sendMessage(line("PDC " + keys.itemId(), storedId(pdc)));
        sender.sendMessage(line("PDC " + keys.itemVersion(), storedVersion(pdc)));
        sender.sendMessage(Component.text("표시 이름 (판정에 사용하지 않음): ").append(item.effectiveName()));
        return Command.SINGLE_SUCCESS;
    }

    // These show what is stored, including values of the wrong type, without interpreting it.
    private String storedId(PersistentDataContainerView pdc) {
        if (!pdc.has(keys.itemId())) {
            return "(없음)";
        }
        return pdc.has(keys.itemId(), PersistentDataType.STRING)
                ? '"' + pdc.get(keys.itemId(), PersistentDataType.STRING) + '"'
                : "(문자열이 아닌 값)";
    }

    private String storedVersion(PersistentDataContainerView pdc) {
        if (!pdc.has(keys.itemVersion())) {
            return "(없음)";
        }
        return pdc.has(keys.itemVersion(), PersistentDataType.INTEGER)
                ? String.valueOf(pdc.get(keys.itemVersion(), PersistentDataType.INTEGER))
                : "(정수가 아닌 값)";
    }

    private static Component line(String label, String value) {
        return Component.text(label + ": " + value);
    }

    private static Component error(String message) {
        return MINI_MESSAGE.deserialize("<red>" + message);
    }

    private static Component error(String message, String id) {
        return MINI_MESSAGE.deserialize("<red>" + message, Placeholder.unparsed("id", id));
    }
}
