package com.ourserver.gamecore.compression;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.claims.ActiveClaim;
import com.ourserver.gamecore.claims.ClaimIndex;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import com.mojang.brigadier.arguments.StringArgumentType;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.block.Block;
import org.bukkit.block.Crafter;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code /crafter compress on|off|status} on the Crafter the player looks at, within {@value #REACH}
 * blocks. Only the Owner or a Manager of the claim the Crafter stands in, or a server admin
 * ({@value #ADMIN_PERMISSION}), may use it; Members and other players may not. Turning the mode on
 * needs an active claim, and binds the mode to it.
 */
final class CrafterCommand {

    static final String NAME = "crafter";
    static final String PERMISSION = "gamecore.crafter";
    static final String ADMIN_PERMISSION = "gamecore.admin";
    static final String DESCRIPTION = "Turns Compression Mode on or off for the Crafter you are looking at";
    static final int REACH = 6;

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final Component PLAYERS_ONLY = MINI_MESSAGE.deserialize("<red>Only players can use this command.");
    private static final Component NOT_LOOKING =
            MINI_MESSAGE.deserialize("<yellow>Look at a Crafter within " + REACH + " blocks.");
    private static final Component DENIED =
            MINI_MESSAGE.deserialize("<red>Only the owner or a manager of the claim this Crafter is in can do that.");
    private static final Component NO_CLAIM =
            MINI_MESSAGE.deserialize("<red>Compression Mode only works on a Crafter inside an active claim.");
    private static final Component SAVE_FAILED = MINI_MESSAGE.deserialize("<red>Could not save the change. Try again.");

    private final Plugin plugin;
    private final CrafterBlocks blocks;
    private final ClaimIndex claims;
    private final CondensedRecipe recipe;
    private final CustomItemIdentifier identifier;

    CrafterCommand(Plugin plugin, CrafterBlocks blocks, ClaimIndex claims, CondensedRecipe recipe,
                   CustomItemIdentifier identifier) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.recipe = Objects.requireNonNull(recipe, "recipe");
        this.identifier = Objects.requireNonNull(identifier, "identifier");
    }

    void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .then(Commands.literal("compress")
                        .executes(context -> withCrafter(context.getSource(), this::status))
                        .then(Commands.literal("on").executes(context -> withCrafter(context.getSource(), this::on)))
                        .then(Commands.literal("off").executes(context -> withCrafter(context.getSource(), this::off)))
                        .then(Commands.literal("status").executes(context -> withCrafter(context.getSource(), this::status)))
                        .then(Commands.literal("resolve")
                                .requires(source -> source.getSender().hasPermission(ADMIN_PERMISSION))
                                .then(Commands.argument("craft", StringArgumentType.word())
                                        .then(Commands.argument("result", StringArgumentType.word())
                                                .suggests((context, builder) -> builder.suggest("delivered").suggest("refund").buildFuture())
                                                .executes(context -> withCrafter(context.getSource(), (p, b, c, claim) -> resolve(p, b, c,
                                                        StringArgumentType.getString(context, "craft"),
                                                        StringArgumentType.getString(context, "result"))))))))
                .build();
    }

    private static final Component PENDING_BLOCKS_CHANGE = MINI_MESSAGE.deserialize(
            "<red>This Crafter has an unconfirmed craft, so its mode cannot be changed. "
                    + "An admin must check its output and use /crafter compress resolve.");

    /**
     * Admins only, after checking the output by hand: {@code delivered} when the Condensed Bone Meal is
     * there (the marker goes), {@code refund} when it is not (the 576 go back into the empty grid). The
     * craft ID from {@code status} must be typed, so a resolve is never sent blind.
     */
    private int resolve(Player player, Block block, Crafter crafter, String craft, String resultText) {
        if (!player.hasPermission(ADMIN_PERMISSION)) {
            player.sendMessage(DENIED);
            return 0;
        }
        Optional<String> record = blocks.pendingRecord(crafter.getPersistentDataContainer());
        if (record.isEmpty()) {
            player.sendMessage(MINI_MESSAGE.deserialize("<yellow>This Crafter has no unconfirmed craft."));
            return 0;
        }
        if (!CrafterCompression.sameCraft(record.get(), craft)) {
            player.sendMessage(MINI_MESSAGE.deserialize("<red>That is not this Crafter's craft ID. "
                    + "Check it with /crafter compress status."));
            return 0;
        }
        Optional<CrafterCompression.Resolution> resolution = CrafterCompression.Resolution.parse(resultText);
        if (resolution.isEmpty()) {
            player.sendMessage(MINI_MESSAGE.deserialize("<red>Use delivered or refund."));
            return 0;
        }
        boolean done = switch (resolution.get()) {
            case DELIVERED -> blocks.resolveDelivered(block, record.get());
            case REFUND -> blocks.resolveRefund(block, record.get(), refund());
        };
        if (!done) {
            player.sendMessage(MINI_MESSAGE.deserialize(resolution.get() == CrafterCompression.Resolution.REFUND
                    ? "<red>Could not refund. Empty the Crafter's grid first, then try again."
                    : "<red>Could not save the change. Try again."));
            return 0;
        }
        plugin.getLogger().warning(player.getName() + " resolved the unconfirmed craft at "
                + CrafterCompressionListener.where(block) + " as " + resolution.get() + ": " + record.get());
        player.sendMessage(MINI_MESSAGE.deserialize(resolution.get() == CrafterCompression.Resolution.REFUND
                ? "<green>Refunded: the 576 bone meal are back in the grid. The Crafter compresses again on the next pulse."
                : "<green>Resolved as delivered. The Crafter compresses again on the next pulse."));
        return Command.SINGLE_SUCCESS;
    }

    private ItemStack[] refund() {
        Material raw = recipe.variant().resource().rawMaterial();
        ItemStack[] items = new ItemStack[CondensedRecipe.GRID_SLOTS];
        for (int i = 0; i < items.length; i++) {
            items[i] = new ItemStack(raw, recipe.perSlot());
        }
        return items;
    }

    private interface Action {
        int run(Player player, Block block, Crafter crafter, Optional<ActiveClaim> claim);
    }

    private int withCrafter(CommandSourceStack source, Action action) {
        CommandSender sender = source.getSender();
        if (!(sender instanceof Player player)) {
            sender.sendMessage(PLAYERS_ONLY);
            return 0;
        }
        Block block = player.getTargetBlockExact(REACH);
        if (block == null || !(block.getState(false) instanceof Crafter crafter)) {
            player.sendMessage(NOT_LOOKING);
            return 0;
        }
        Optional<ActiveClaim> claim = claims.at(block.getWorld().getUID(), block.getX(), block.getZ(),
                System.currentTimeMillis());
        if (!CrafterCompression.mayUse(claim, player.getUniqueId(), player.hasPermission(ADMIN_PERMISSION))) {
            player.sendMessage(DENIED);
            return 0;
        }
        return action.run(player, block, crafter, claim);
    }

    private int on(Player player, Block block, Crafter crafter, Optional<ActiveClaim> claim) {
        if (claim.isEmpty()) {
            player.sendMessage(NO_CLAIM);
            return 0;
        }
        if (!CrafterCompression.mayChangeMode(blocks.pending(crafter.getPersistentDataContainer()))) {
            player.sendMessage(PENDING_BLOCKS_CHANGE);
            return 0;
        }
        if (!blocks.turnOn(block, claim.get().claim().claimId())) {
            player.sendMessage(SAVE_FAILED);
            return 0;
        }
        player.sendMessage(MINI_MESSAGE.deserialize(
                "<green>Compression Mode on.</green> <gray>This Crafter now only crafts Condensed Bone Meal: "
                        + "9 stacks of 64 bone meal (576) for 1. Until all 576 are in, a redstone pulse uses nothing up."));
        return Command.SINGLE_SUCCESS;
    }

    private int off(Player player, Block block, Crafter crafter, Optional<ActiveClaim> claim) {
        if (!CrafterCompression.mayChangeMode(blocks.pending(crafter.getPersistentDataContainer()))) {
            player.sendMessage(PENDING_BLOCKS_CHANGE);
            return 0;
        }
        if (!blocks.turnOff(block)) {
            player.sendMessage(SAVE_FAILED);
            return 0;
        }
        player.sendMessage(MINI_MESSAGE.deserialize(
                "<yellow>Compression Mode off.</yellow> <gray>This Crafter crafts vanilla recipes again."));
        return Command.SINGLE_SUCCESS;
    }

    private int status(Player player, Block block, Crafter crafter, Optional<ActiveClaim> claim) {
        PersistentDataContainer data = crafter.getPersistentDataContainer();
        List<MatrixSlot> slots = CrafterBlocks.slots(crafter.getInventory().getContents(), identifier);
        Optional<UUID> here = claim.map(active -> active.claim().claimId());
        String mode = modeText(blocks.modeStored(data),
                CrafterCompression.claimApplies(blocks.boundClaim(data), here), blocks.pending(data));
        player.sendMessage(MINI_MESSAGE.deserialize(
                "<gold>Crafter Compression</gold>\n"
                        + "<gray>Mode: <mode>\n"
                        + "<gray>Bone meal: <white><total></white> / <white><needed></white>  <dark_gray>(<rows>)</dark_gray>\n"
                        + "<gray>Output: <white><output></white>",
                TagResolver.resolver(
                        Placeholder.parsed("mode", mode),
                        Placeholder.unparsed("total", Integer.toString(CrafterCompression.rawTotal(recipe, slots))),
                        Placeholder.unparsed("needed", Integer.toString(recipe.variant().tier().inputAmount())),
                        Placeholder.unparsed("rows", CrafterCompression.gridRows(recipe, slots)),
                        Placeholder.unparsed("output", CrafterBlocks.target(block).describe()))));
        blocks.pendingRecord(data).ifPresent(record -> player.sendMessage(MINI_MESSAGE.deserialize(
                "<red>Unconfirmed craft <white><id></white>: <gray><record></gray>\n"
                        + "<gray>An admin checks the output, then: /crafter compress resolve <id> delivered|refund",
                TagResolver.resolver(
                        Placeholder.unparsed("id", CrafterCompression.shortCraftId(record)),
                        Placeholder.unparsed("record", record)))));
        return Command.SINGLE_SUCCESS;
    }

    /** MiniMessage text for the mode line. */
    static String modeText(boolean stored, boolean claimApplies, boolean pending) {
        if (!stored) {
            return "<white>off</white> <dark_gray>(vanilla crafting)";
        }
        if (pending) {
            return "<red>stopped: an unconfirmed craft needs checking";
        }
        if (!claimApplies) {
            return "<yellow>paused: the claim it was turned on in is not active here";
        }
        return "<green>on";
    }
}
