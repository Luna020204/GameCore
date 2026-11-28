package com.ourserver.gamecore.claims;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.ourserver.gamecore.quarry.QuarryModule;
import com.ourserver.gamecore.travel.WorldBorders;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * {@code /claim} (GC-101; the GDD's claim UI is not decided yet, GDD 10.3).
 *
 * <ul>
 *   <li>{@code /claim here [side]}: a square outline (32 × 32 unless another side is given)
 *       follows you; {@code /claim place} (or its chat button) picks the square where you stand
 *       and asks how to claim it.</li>
 *   <li>{@code /claim pos1}, {@code /claim pos2}: mark the two corners where you stand, for any
 *       rectangle. The selection is kept until you log out.</li>
 *   <li>{@code /claim info}: the claim you are standing in.</li>
 *   <li>{@code /claim list}: your claims, numbered, each with a teleport button.</li>
 *   <li>{@code /claim abandon}: the owner gives up the claim they stand in, after a confirm button.
 *       Nothing is refunded and the ground is locked for 30 minutes, as when a claim expires.</li>
 *   <li>{@code /claim tp [n]}: go to your claim {@code n}; with one claim the number can be left out.</li>
 *   <li>{@code /claim trust <player> <manager|member>}, {@code /claim untrust <player>}: the owner
 *       gives or takes a role in the claim they stand in (GC-103).</li>
 *   <li>{@code /claim confirm}: claims your selection for its first 7 days, using up your Starter
 *       Claim Voucher (the free claim, once per account, GC-105) or else one Claim Paper. One paper
 *       covers up to 32 × 32. {@code /claim place} does the same for the square where you stand.</li>
 *   <li>{@code /claim paper}: the price of a Claim Paper; {@code /claim paper buy} pays for one.</li>
 *   <li>{@code /claim renew <3|7|30>}: extend the claim you stand in from its current expiry; also
 *       shows the price first, then {@code confirm}.</li>
 *   <li>{@code /claim border on|off}: always show the edges of nearby claims, kept across logins
 *       (MS-107, {@link ClaimBorders}).</li>
 *   <li>{@code /claim admin create <owner> <days>}: admins only, creates a claim of any size on your
 *       selection, without a paper.</li>
 * </ul>
 */
public final class ClaimCommand implements Listener {

    public static final String PERMISSION = "gamecore.claim";
    static final String ADMIN_PERMISSION = "gamecore.admin";
    public static final String NAME = "claim";
    /** The side of the square {@code /claim here} shows first: the largest starter claim. */
    static final int DEFAULT_SIDE = 32;
    static final int MIN_SIDE = 4;
    /** The most one Claim Paper (or the Starter Claim Voucher) covers: 32 × 32. */
    static final long PAPER_MAX_AREA = ClaimService.STARTER_MAX_AREA;
    /** How long a claim made with a paper lasts. Renewing it costs dollars. */
    static final Duration PAPER_DURATION = ClaimService.STARTER_DURATION;
    /** The largest square one paper covers. */
    static final int MAX_SIDE = (int) Math.sqrt(PAPER_MAX_AREA);
    /** The sides offered as buttons. */
    static final List<Integer> SIDES = List.of(16, 24, 32);
    /** How long the outline follows the player before they have to start again: 3 minutes. */
    static final int PLACE_TICKS = 3 * 60 * 20;
    public static final String DESCRIPTION = "Selects areas and shows land claims";

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);
    private static final Component PLAYERS_ONLY = MINI_MESSAGE.deserialize("<red>Only players can use this command.");
    static final Component PROTECTED_ONLY = MINI_MESSAGE.deserialize(
            "<gold>This land is claimed and protected.\n<gray>Only its owner and members can see its details.");
    private static final Component FAILED = MINI_MESSAGE.deserialize("<red>Could not read claims. Please try again in a moment.");
    private static final Component OUTSIDE_BORDER = MINI_MESSAGE.deserialize("<red>Part of this area is outside the"
            + " world border. Move a corner inward with <white>/claim pos1</white> or <white>/claim pos2</white>.");
    private static final Component NEED_SELECTION =
            MINI_MESSAGE.deserialize("<yellow>Mark two corners in the same world first: /claim pos1 and /claim pos2.");

    private final ClaimService claims;
    private final Plugin plugin;
    private final Map<UUID, Selection> selections = new ConcurrentHashMap<>();
    // Players asked "claim this area?" whose answer is pending. Their selection cannot change until they answer.
    private final Set<UUID> awaiting = ConcurrentHashMap.newKeySet();
    // Players whose square outline follows them (/claim here), with its side.
    private final Map<UUID, Integer> placing = new ConcurrentHashMap<>();
    private volatile Consumer<UUID> starterUsed = id -> { };
    private volatile ClaimTickets tickets = ClaimTickets.NONE;
    private volatile ClaimTeleporter teleporter = (player, area, name, arrived) ->
            player.sendMessage(MINI_MESSAGE.deserialize("<red>Teleporting to claims is not available right now."));
    private final ClaimOutline outline;
    // MS-107: /claim border on|off, or null when the command is built without it.
    private final ClaimBorders borders;

    public ClaimCommand(ClaimService claims, Plugin plugin) {
        this(claims, plugin, null);
    }

    public ClaimCommand(ClaimService claims, Plugin plugin, ClaimBorders borders) {
        this.claims = Objects.requireNonNull(claims, "claims");
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.outline = new ClaimOutline(plugin);
        this.borders = borders;
    }

    public void register(Commands registrar) {
        registrar.register(build(), DESCRIPTION);
    }

    LiteralCommandNode<CommandSourceStack> build() {
        com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal(NAME)
                .requires(source -> plugin.isEnabled() && source.getSender().hasPermission(PERMISSION))
                .executes(context -> withPlayer(context, this::info))
                .then(Commands.literal("here")
                        .executes(context -> withPlayer(context, player -> startPlacing(player, DEFAULT_SIDE)))
                        .then(Commands.argument("side", IntegerArgumentType.integer(MIN_SIDE, MAX_SIDE))
                                .executes(context -> withPlayer(context, player -> startPlacing(player,
                                        IntegerArgumentType.getInteger(context, "side"))))))
                .then(Commands.literal("place").executes(context -> withPlayer(context, this::place)))
                .then(Commands.literal("pos1").executes(context -> withPlayer(context, player -> mark(player, true))))
                .then(Commands.literal("pos2").executes(context -> withPlayer(context, player -> mark(player, false))))
                .then(Commands.literal("info").executes(context -> withPlayer(context, this::info)))
                .then(Commands.literal("show").executes(context -> withPlayer(context, this::show)))
                .then(Commands.literal("list").executes(context -> withPlayer(context, this::list)))
                .then(Commands.literal("abandon")
                        .executes(context -> withPlayer(context, player -> abandon(player, false)))
                        .then(Commands.literal("confirm").executes(context -> withPlayer(context, player -> abandon(player, true)))))
                .then(Commands.literal("tp")
                        .executes(context -> withPlayer(context, player -> teleport(player, 0)))
                        .then(Commands.argument("number", IntegerArgumentType.integer(1, ClaimService.MAX_ACTIVE_CLAIMS))
                                .executes(context -> withPlayer(context, player -> teleport(player,
                                        IntegerArgumentType.getInteger(context, "number"))))))
                .then(Commands.literal("cancel").executes(context -> withPlayer(context, this::cancel)))
                .then(Commands.literal("paper")
                        .executes(context -> withPlayer(context, player -> tickets.buyPaper(player, false)))
                        .then(Commands.literal("buy").executes(context -> withPlayer(context, player -> tickets.buyPaper(player, true)))))
                .then(Commands.literal("confirm").executes(context -> withPlayer(context, this::confirm)))
                .then(Commands.literal("renew")
                        .then(Commands.argument("days", IntegerArgumentType.integer(1, 30))
                                .suggests((context, builder) -> {
                                    ClaimPricing.DURATIONS.forEach(days -> builder.suggest(days));
                                    return builder.buildFuture();
                                })
                                .executes(context -> withPlayer(context, player -> renew(player,
                                        IntegerArgumentType.getInteger(context, "days"), false)))
                                .then(Commands.literal("confirm").executes(context -> withPlayer(context, player -> renew(player,
                                        IntegerArgumentType.getInteger(context, "days"), true))))))
                .then(Commands.literal("trust")
                        .then(Commands.argument("player", StringArgumentType.word())
                                .then(Commands.argument("role", StringArgumentType.word())
                                        .suggests((context, builder) -> builder.suggest("manager").suggest("member").buildFuture())
                                        .executes(context -> withPlayer(context, player -> trust(player,
                                                StringArgumentType.getString(context, "player"),
                                                StringArgumentType.getString(context, "role")))))))
                .then(Commands.literal("untrust")
                        .then(Commands.argument("player", StringArgumentType.word())
                                .executes(context -> withPlayer(context, player -> untrust(player,
                                        StringArgumentType.getString(context, "player"))))))
                .then(Commands.literal("admin")
                        .requires(source -> source.getSender().hasPermission(ADMIN_PERMISSION))
                        .then(Commands.literal("create")
                                .then(Commands.argument("owner", StringArgumentType.word())
                                        .then(Commands.argument("days", IntegerArgumentType.integer(1, (int) ClaimService.MAX_DURATION.toDays()))
                                                .executes(context -> withPlayer(context, player -> adminCreate(player,
                                                        StringArgumentType.getString(context, "owner"),
                                                        IntegerArgumentType.getInteger(context, "days"))))))));
        if (borders != null) {
            root.then(borders.command());
        }
        return root.build();
    }

    private int withPlayer(CommandContext<CommandSourceStack> context, Consumer<Player> action) {
        CommandSender sender = context.getSource().getSender();
        if (!(sender instanceof Player player)) {
            sender.sendMessage(PLAYERS_ONLY);
            return 0;
        }
        action.accept(player);
        return Command.SINGLE_SUCCESS;
    }

    private void mark(Player player, boolean first) {
        if (awaiting.contains(player.getUniqueId())) {
            player.sendMessage(MINI_MESSAGE.deserialize("<yellow>Your selection is waiting for an answer. Pick an option"
                    + " above, or type <white>/claim cancel</white> to choose another area."));
            return;
        }
        placing.remove(player.getUniqueId());
        Location here = player.getLocation();
        Corner corner = new Corner(here.getWorld().getUID(), here.getBlockX(), here.getBlockZ());
        Selection selection = selections.merge(player.getUniqueId(),
                first ? new Selection(corner, null) : new Selection(null, corner),
                (old, update) -> first ? new Selection(corner, old.second()) : new Selection(old.first(), corner));
        String text = "<green>Corner " + (first ? 1 : 2) + " set at <x>, <z>.";
        ClaimArea area = selection.area();
        if (area != null) {
            text += " <gray>Selection: <w> × <l> = <a> blocks.";
        }
        player.sendMessage(MINI_MESSAGE.deserialize(text, TagResolver.resolver(
                Placeholder.unparsed("x", Integer.toString(corner.x())),
                Placeholder.unparsed("z", Integer.toString(corner.z())),
                Placeholder.unparsed("w", area == null ? "" : Long.toString(area.width())),
                Placeholder.unparsed("l", area == null ? "" : Long.toString(area.length())),
                Placeholder.unparsed("a", area == null ? "" : Long.toString(area.area())))));
        if (area != null) {
            outline.show(player, area, ClaimOutline.Kind.SELECTION);
            if (outsideBorder(player, area)) {
                return;
            }
            awaiting.add(player.getUniqueId());
            player.sendMessage(prompt(player, area));
        }
    }

    /**
     * Tells the player and returns true when part of {@code area} lies outside the world border:
     * land there cannot be reached, so it cannot be claimed.
     */
    private boolean outsideBorder(Player player, ClaimArea area) {
        World world = plugin.getServer().getWorld(area.world());
        if (world != null && world.getName().equals(QuarryModule.WORLD_NAME)) {
            player.sendMessage(MINI_MESSAGE.deserialize("<red>Land in the quarry cannot be claimed."));
            return true;
        }
        if (world == null || WorldBorders.inside(world, area.minX(), area.minZ(), area.maxX(), area.maxZ())) {
            return false;
        }
        player.sendMessage(OUTSIDE_BORDER);
        return true;
    }

    /** The {@code side} × {@code side} square around the block column x, z (the centre rounds down). */
    static ClaimArea square(UUID world, int x, int z, int side) {
        int low = side / 2;
        return ClaimArea.between(world, x - low, z - low, x - low + side - 1, z - low + side - 1);
    }

    private void startPlacing(Player player, int side) {
        UUID id = player.getUniqueId();
        if (awaiting.contains(id)) {
            player.sendMessage(MINI_MESSAGE.deserialize("<yellow>Your selection is waiting for an answer. Pick an option"
                    + " above, or type <white>/claim cancel</white> to choose another area."));
            return;
        }
        selections.remove(id);
        placing.put(id, side);
        outline.follow(player, PLACE_TICKS, viewer -> placingFrame(viewer, side), () -> {
            if (placing.remove(id, side)) {
                Player online = plugin.getServer().getPlayer(id);
                if (online != null) {
                    online.sendMessage(MINI_MESSAGE.deserialize("<gray>The claim outline timed out. Type"
                            + " <white>/claim here</white> to show it again."));
                }
            }
        });
        player.sendMessage(placingMessage(side));
    }

    // While placing: the square where the player stands now, green if it can be claimed, red if not.
    private ClaimOutline.Frame placingFrame(Player viewer, int side) {
        if (!Integer.valueOf(side).equals(placing.get(viewer.getUniqueId()))) {
            return null;
        }
        Location here = viewer.getLocation();
        ClaimArea area = square(here.getWorld().getUID(), here.getBlockX(), here.getBlockZ(), side);
        String problem = problem(here.getWorld(), area);
        String size = side + " × " + side + " = " + area.area() + " blocks";
        Component bar = problem == null
                ? MINI_MESSAGE.deserialize("<green>" + size + " - can be claimed here. Click <white>[Claim here]</white> in chat.")
                : MINI_MESSAGE.deserialize("<red>" + size + " - " + problem);
        return new ClaimOutline.Frame(area, problem == null ? ClaimOutline.Kind.OWN_CLAIM : ClaimOutline.Kind.OTHER_CLAIM, bar);
    }

    // Why the area cannot be claimed as it is, or null if nothing known stops it.
    private String problem(World world, ClaimArea area) {
        if (world.getName().equals(QuarryModule.WORLD_NAME)) {
            return "land in the quarry cannot be claimed";
        }
        if (!WorldBorders.inside(world, area.minX(), area.minZ(), area.maxX(), area.maxZ())) {
            return "part of it is outside the world border";
        }
        if (claims.index().overlapsActive(area, System.currentTimeMillis())) {
            return "it overlaps another claim";
        }
        return null;
    }

    /** The chat message shown when the outline starts following: claim, size and cancel buttons. */
    static Component placingMessage(int side) {
        Component sizes = Component.empty();
        for (int option : SIDES) {
            sizes = sizes.append(option == side
                    ? Component.text("[" + option + "]", NamedTextColor.WHITE)
                    : button("[" + option + "]", NamedTextColor.GRAY, "/claim here " + option,
                    "Show " + option + " × " + option + " = " + ((long) option * option) + " blocks"))
                    .append(Component.space());
        }
        return MINI_MESSAGE.deserialize("<gold>A " + side + " × " + side + " claim outline now follows you.</gold>"
                        + "<newline><gray>Walk until it sits where you want it. Green means it can be claimed there.")
                .appendNewline()
                .append(button("[Claim here]", NamedTextColor.GREEN, "/claim place", "Pick the square where you stand now"))
                .append(Component.space())
                .append(button("[Cancel]", NamedTextColor.RED, "/claim cancel", "Stop showing the outline"))
                .appendNewline()
                .append(Component.text("Size: ", NamedTextColor.GRAY)).append(sizes)
                .appendNewline()
                .append(MINI_MESSAGE.deserialize("<dark_gray>Clicking claims it for 7 days and uses up one Claim Paper."
                        + " After 7 days, renew it with dollars."));
    }

    private void place(Player player) {
        UUID id = player.getUniqueId();
        Integer side = placing.get(id);
        if (side == null) {
            player.sendMessage(MINI_MESSAGE.deserialize("<yellow>Type <white>/claim here</white> first to show the"
                    + " claim outline, then stand where you want it."));
            return;
        }
        Location here = player.getLocation();
        ClaimArea area = square(here.getWorld().getUID(), here.getBlockX(), here.getBlockZ(), side);
        String problem = problem(here.getWorld(), area);
        if (problem != null) {
            player.sendMessage(MINI_MESSAGE.deserialize("<red>Not here: <reason>. Move and click"
                    + " <white>[Claim here]</white> again.", Placeholder.unparsed("reason", problem)));
            return;
        }
        placing.remove(id);
        outline.show(player, area, ClaimOutline.Kind.SELECTION);
        claimWithPaper(player, area);
    }

    /**
     * "Claim this area?" after the second corner. With a voucher or a paper and an area of at most
     * {@link #PAPER_MAX_AREA}, one button claims it at once; otherwise the prompt says what is missing.
     */
    static Component prompt(ClaimArea area, boolean voucher, boolean paper) {
        Component text = MINI_MESSAGE.deserialize("<gold>Claim this area?</gold> <white><w> × <l> = <a> blocks</white>",
                TagResolver.resolver(Placeholder.unparsed("w", Long.toString(area.width())),
                        Placeholder.unparsed("l", Long.toString(area.length())),
                        Placeholder.unparsed("a", Long.toString(area.area()))));
        Component cancel = button("[Cancel]", NamedTextColor.RED, "/claim cancel", "Clear this selection");
        if (area.area() > PAPER_MAX_AREA) {
            return text.appendNewline().append(cancel).appendNewline().append(MINI_MESSAGE.deserialize(
                    "<red>Too big: one Claim Paper covers up to " + PAPER_MAX_AREA + " blocks (32 × 32)."));
        }
        if (!voucher && !paper) {
            return text.appendNewline().append(cancel).appendNewline().append(needPaper());
        }
        String uses = voucher ? "your Starter Claim Voucher" : "one Claim Paper";
        return text.appendNewline()
                .append(button("[Claim it for 7 days]", NamedTextColor.GREEN, "/claim confirm", "Uses up " + uses + ". After 7 days, renew it with dollars."))
                .append(Component.space()).append(cancel)
                .appendNewline().append(MINI_MESSAGE.deserialize("<gray>Clicking claims the land at once and uses up "
                        + uses + ". Until you choose, the corners cannot be moved."));
    }

    /** "You need a Claim Paper" with a button that shows its price. */
    static Component needPaper() {
        return MINI_MESSAGE.deserialize("<yellow>Claiming land needs a Claim Paper. </yellow>")
                .append(button("[Buy a Claim Paper]", NamedTextColor.AQUA, "/claim paper", "See the price of a Claim Paper"));
    }

    private static Component button(String label, NamedTextColor color, String command, String hover) {
        return Component.text(label, color)
                .clickEvent(ClickEvent.runCommand(command))
                .hoverEvent(HoverEvent.showText(Component.text(hover)));
    }

    private void cancel(Player player) {
        UUID id = player.getUniqueId();
        boolean had = awaiting.remove(id) | selections.remove(id) != null | placing.remove(id) != null;
        outline.hide(id);
        player.sendMessage(MINI_MESSAGE.deserialize(had
                ? "<gray>Selection cleared. Type <white>/claim here</white> to place a new one."
                : "<gray>You have no selection."));
    }

    /** From now on new claims need the items {@code tickets} checks (GDD 2.3: claim papers). */
    void useTickets(ClaimTickets tickets) {
        this.tickets = Objects.requireNonNull(tickets, "tickets");
    }

    /**
     * A Claim Paper or Starter Claim Voucher was right-clicked: claim the selection if there is one,
     * or show the 32 × 32 outline that follows the player.
     */
    void usePaper(Player player) {
        Selection selection = selections.get(player.getUniqueId());
        if (selection != null && selection.area() != null) {
            claimWithPaper(player, selection.area());
            return;
        }
        startPlacing(player, DEFAULT_SIDE);
    }

    private Component prompt(Player player, ClaimArea area) {
        return prompt(area, tickets.hasStarterVoucher(player), tickets.hasPaper(player));
    }

    /** Called on the main thread with the owner whenever a starter claim is created. */
    void onStarterUsed(Consumer<UUID> hook) {
        starterUsed = Objects.requireNonNull(hook, "hook");
    }

    /** A Starter Claim Voucher was right-clicked: the same as a Claim Paper (GDD 2.3). */
    void useVoucher(Player player) {
        usePaper(player);
    }

    // A claim was made from the selection: it is used up, so the corners are free again.
    private void finish(UUID id) {
        awaiting.remove(id);
        selections.remove(id);
    }

    private Component rejected(UUID id, String reason) {
        String hint = awaiting.contains(id)
                ? "<newline><gray>Pick another option, or type <white>/claim cancel</white> to choose another area." : "";
        return MINI_MESSAGE.deserialize("<red>Not done: <reason>" + hint, Placeholder.unparsed("reason", reason));
    }

    // Outlines the active claim the player stands in: green if they have a role in it, red if not.
    private void show(Player player) {
        Location here = player.getLocation();
        UUID id = player.getUniqueId();
        java.util.Optional<ActiveClaim> active = claims.index().at(here.getWorld().getUID(), here.getBlockX(),
                here.getBlockZ(), System.currentTimeMillis());
        if (active.isEmpty()) {
            player.sendMessage(MINI_MESSAGE.deserialize("<gray>This land is not claimed."));
            return;
        }
        boolean own = active.get().roleOf(id) != ClaimRole.VISITOR;
        outline.show(player, active.get().claim().area(), own ? ClaimOutline.Kind.OWN_CLAIM : ClaimOutline.Kind.OTHER_CLAIM);
        player.sendMessage(MINI_MESSAGE.deserialize(own
                ? "<green>Showing this claim's edge for 10 seconds."
                : "<red>Showing the edge of this claim for 10 seconds."));
    }

    private void info(Player player) {
        Location here = player.getLocation();
        UUID id = player.getUniqueId();
        boolean admin = player.hasPermission(ADMIN_PERMISSION);
        reply(claims.claimAt(here.getWorld().getUID(), here.getBlockX(), here.getBlockZ()), id, found -> found
                .map(claim -> {
                    ActiveClaim active = claims.index().byId(claim.claimId()).orElse(null);
                    if (!seesDetails(active == null ? ClaimRole.VISITOR : active.roleOf(id), admin)) {
                        return PROTECTED_ONLY;
                    }
                    return describe("<gold>This land is claimed.", claim).append(members(active, id));
                })
                .orElse(MINI_MESSAGE.deserialize("<gray>This land is not claimed.")));
    }

    /**
     * GDD 1.3: anyone may learn that land is protected, but its owner, size, expiry and members are
     * shown only to the owner, its Managers and Members, and admins. Knowing the expiry would let a
     * visitor time a raid. A claim whose roles cannot be read counts as a visitor's.
     */
    static boolean seesDetails(ClaimRole role, boolean admin) {
        return admin || role != ClaimRole.VISITOR;
    }

    private Component members(ActiveClaim active, UUID viewer) {
        if (active == null) {
            return Component.empty();
        }
        StringBuilder text = new StringBuilder("\n<gray>Your role: <white>" + active.roleOf(viewer).code() + "</white>");
        if (!active.members().isEmpty()) {
            text.append("\n<gray>Members: <white>");
            List<String> names = new java.util.ArrayList<>();
            active.members().forEach((member, role) -> names.add(name(member) + " (" + role.code() + ")"));
            text.append(String.join(", ", names)).append("</white>");
        }
        return MINI_MESSAGE.deserialize(text.toString());
    }

    private void list(Player player) {
        long now = System.currentTimeMillis();
        reply(claims.claimsOf(player.getUniqueId()), player.getUniqueId(), owned -> claimList(active(owned, now)));
    }

    /** The owner's active claims, oldest first: the order {@code /claim list} numbers them in. */
    static List<Claim> active(List<Claim> owned, long now) {
        return owned.stream().filter(claim -> claim.isActiveAt(now))
                .sorted(java.util.Comparator.comparingLong(Claim::createdAt).thenComparing(Claim::claimId)).toList();
    }

    /** "Your active claims": one numbered line per claim with a [Teleport] button. */
    static Component claimList(List<Claim> active) {
        if (active.isEmpty()) {
            return MINI_MESSAGE.deserialize("<gray>You have no active claims.");
        }
        Component text = MINI_MESSAGE.deserialize("<gold>Your active claims (" + active.size() + "):");
        for (int i = 0; i < active.size(); i++) {
            Claim claim = active.get(i);
            ClaimArea area = claim.area();
            int number = i + 1;
            text = text.appendNewline()
                    .append(Component.text(number + ". " + area.minX() + "," + area.minZ() + " to " + area.maxX() + ","
                            + area.maxZ() + " (" + area.area() + " blocks), until "
                            + TIME.format(Instant.ofEpochMilli(claim.expiresAt())) + " ", NamedTextColor.GRAY))
                    .append(button("[Teleport]", NamedTextColor.AQUA, "/claim tp " + number, "Go to claim " + number));
        }
        return text;
    }

    // /claim tp [n]: one of the player's own claims, numbered as in /claim list.
    private void teleport(Player player, int number) {
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        claims.claimsOf(id).whenComplete((owned, failure) -> {
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    Player online = plugin.getServer().getPlayer(id);
                    if (online == null) {
                        return;
                    }
                    if (failure != null) {
                        plugin.getLogger().log(Level.WARNING, "/claim tp failed for " + id, failure);
                        online.sendMessage(FAILED);
                        return;
                    }
                    List<Claim> active = active(owned, now);
                    if (active.isEmpty()) {
                        online.sendMessage(MINI_MESSAGE.deserialize("<yellow>You have no active claims to go to."));
                        return;
                    }
                    int pick = number == 0 && active.size() == 1 ? 1 : number;
                    if (pick == 0) {
                        online.sendMessage(claimList(active));
                        return;
                    }
                    if (pick > active.size()) {
                        online.sendMessage(MINI_MESSAGE.deserialize("<yellow>You have " + active.size()
                                + (active.size() == 1 ? " claim" : " claims") + ". Type <white>/claim list</white> to see them."));
                        return;
                    }
                    ClaimArea area = active.get(pick - 1).area();
                    // On arrival, outline the claim so its edges are visible.
                    teleporter.teleport(online, area, "claim " + pick, () -> {
                        Player arrived = plugin.getServer().getPlayer(id);
                        if (arrived != null) {
                            outline.show(arrived, area, ClaimOutline.Kind.OWN_CLAIM);
                        }
                    });
                });
            } catch (RuntimeException ignored) {
                // The plugin is being disabled.
            }
        });
    }

    /** From now on {@code /claim tp} uses {@code teleporter}. */
    public void useTeleporter(ClaimTeleporter teleporter) {
        this.teleporter = Objects.requireNonNull(teleporter, "teleporter");
    }

    // /claim confirm: the selection, claimed with a paper.
    private void confirm(Player player) {
        Selection selection = selections.get(player.getUniqueId());
        ClaimArea area = selection == null ? null : selection.area();
        if (area == null) {
            player.sendMessage(NEED_SELECTION);
            return;
        }
        claimWithPaper(player, area);
    }

    /**
     * Claims {@code area} for {@link #PAPER_DURATION}; after that the owner renews it with dollars. The player's own Starter Claim
     * Voucher is used first (the free claim, once per account); otherwise one Claim Paper. The paper
     * is taken before the claim is written and given back if it is refused, so it cannot be dropped
     * in between and kept.
     */
    private void claimWithPaper(Player player, ClaimArea area) {
        UUID id = player.getUniqueId();
        if (outsideBorder(player, area)) {
            return;
        }
        if (area.area() > PAPER_MAX_AREA) {
            player.sendMessage(rejected(id, "one Claim Paper covers up to " + PAPER_MAX_AREA + " blocks (32 × 32)."));
            return;
        }
        if (tickets.hasStarterVoucher(player)) {
            reply(claims.useStarter(id, area), id, result -> switch (result) {
                case ClaimService.CreateResult.Created created -> {
                    finish(id);
                    starterUsed.accept(id);
                    yield describe("<green>Your land is claimed for 7 days. The voucher is used up.", created.claim());
                }
                case ClaimService.CreateResult.Rejected rejected -> {
                    if (rejected.reason() == ClaimService.Rejection.STARTER_USED) {
                        starterUsed.accept(id); // a stale voucher: take it, so a Claim Paper is used next time
                    }
                    yield rejected(id, explain(rejected.reason()));
                }
            });
            return;
        }
        if (!tickets.takePaper(player)) {
            player.sendMessage(needPaper());
            return;
        }
        claims.create(id, area, PAPER_DURATION).whenComplete((result, failure) -> {
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> paperClaimDone(id, result, failure));
            } catch (RuntimeException e) {
                if (!(result instanceof ClaimService.CreateResult.Created)) {
                    plugin.getLogger().severe("A Claim Paper of " + id + " was taken but no claim made while disabling; give one back by hand");
                }
            }
        });
    }

    // Main thread. A refused or failed claim gives the paper back.
    private void paperClaimDone(UUID id, ClaimService.CreateResult result, Throwable failure) {
        Player player = plugin.getServer().getPlayer(id);
        boolean created = failure == null && result instanceof ClaimService.CreateResult.Created;
        if (!created) {
            if (player == null) {
                plugin.getLogger().warning("A Claim Paper of " + id + " was taken but no claim made, and they left; give one back by hand");
            } else {
                tickets.returnPaper(player);
            }
        }
        if (failure != null) {
            plugin.getLogger().log(Level.WARNING, "/claim failed for " + id, failure);
        }
        if (player == null) {
            return;
        }
        if (failure != null) {
            player.sendMessage(FAILED);
            return;
        }
        switch (result) {
            case ClaimService.CreateResult.Created made -> {
                finish(id);
                player.sendMessage(describe("<green>Your land is claimed for 7 days. One Claim Paper is used up.", made.claim()));
            }
            case ClaimService.CreateResult.Rejected rejected ->
                    player.sendMessage(rejected(id, explain(rejected.reason()) + " Your Claim Paper was given back."));
        }
    }

    // /claim abandon: the claim the owner stands in, given up after they confirm.
    private void abandon(Player player, boolean confirm) {
        Location here = player.getLocation();
        UUID id = player.getUniqueId();
        ActiveClaim active = claims.index().at(here.getWorld().getUID(), here.getBlockX(), here.getBlockZ(),
                System.currentTimeMillis()).orElse(null);
        if (active == null || !active.claim().owner().equals(id)) {
            player.sendMessage(MINI_MESSAGE.deserialize("<yellow>Stand in a claim you own to abandon it."
                    + " <white>/claim list</white> and <white>/claim tp</white> take you to yours."));
            return;
        }
        ClaimArea area = active.claim().area();
        if (!confirm) {
            outline.show(player, area, ClaimOutline.Kind.OWN_CLAIM);
            player.sendMessage(abandonPrompt(area));
            return;
        }
        reply(claims.abandon(id, active.claim().claimId()), id, result -> switch (result) {
            case ABANDONED -> MINI_MESSAGE.deserialize("<green>Claim abandoned. This land is no longer protected."
                    + " <gray>Nobody can claim it for " + ClaimService.LOCKOUT.toMinutes() + " minutes.");
            case NOT_ACTIVE -> MINI_MESSAGE.deserialize("<yellow>This claim is no longer active.");
            case NOT_OWNER -> MINI_MESSAGE.deserialize("<red>Only the claim's owner can abandon it.");
        });
    }

    /** "Abandon this claim?" with what it costs and the confirm and keep buttons. */
    static Component abandonPrompt(ClaimArea area) {
        return MINI_MESSAGE.deserialize("<gold>Abandon this claim?</gold> <white>" + area.width() + " × " + area.length()
                        + " = " + area.area() + " blocks</white>"
                        + "<newline><gray>Protection ends at once and anyone may take what is here. Nothing is refunded,"
                        + " and nobody, you included, can claim this ground for " + ClaimService.LOCKOUT.toMinutes() + " minutes.")
                .appendNewline()
                .append(button("[Abandon it]", NamedTextColor.RED, "/claim abandon confirm", "Give this claim up now"))
                .append(Component.space())
                .append(button("[Keep it]", NamedTextColor.GREEN, "/claim info", "Do nothing"));
    }

    private void renew(Player player, int days, boolean confirm) {
        if (!ClaimPricing.DURATIONS.contains(days)) {
            player.sendMessage(MINI_MESSAGE.deserialize("<red>A claim is renewed for 3, 7 or 30 days."));
            return;
        }
        Location here = player.getLocation();
        ActiveClaim active = claims.index().at(here.getWorld().getUID(), here.getBlockX(), here.getBlockZ(),
                System.currentTimeMillis()).orElse(null);
        if (active == null) {
            player.sendMessage(MINI_MESSAGE.deserialize("<yellow>Stand in your claim to renew it."));
            return;
        }
        String price = ClaimPricing.price(active.claim().area().area(), days).display();
        if (!confirm) {
            player.sendMessage(MINI_MESSAGE.deserialize("<gold>Renew this claim for <d> more days: <white><p></white>."
                            + "\n<gray>It will run until <e>. Type <white>/claim renew <d> confirm</white> to pay.",
                    TagResolver.resolver(Placeholder.unparsed("d", Integer.toString(days)), Placeholder.unparsed("p", price),
                            Placeholder.unparsed("e", TIME.format(Instant.ofEpochMilli(active.claim().expiresAt())
                                    .plus(Duration.ofDays(days)))))));
            return;
        }
        reply(claims.renew(player.getUniqueId(), active.claim().claimId(), days), player.getUniqueId(), this::purchaseMessage);
    }

    private Component purchaseMessage(ClaimService.PurchaseResult result) {
        return switch (result) {
            case ClaimService.PurchaseResult.Paid paid -> describe("<green>Paid " + paid.price().display() + ".", paid.claim());
            case ClaimService.PurchaseResult.Rejected rejected -> MINI_MESSAGE.deserialize("<red>Not done: <reason>",
                    Placeholder.unparsed("reason", explain(rejected.reason())));
            case ClaimService.PurchaseResult.NotPaid notPaid -> MINI_MESSAGE.deserialize(
                    "<red>Not done: you need <p>. Check /balance.", Placeholder.unparsed("p", notPaid.price().display()));
        };
    }

    private void trust(Player owner, String name, String roleCode) {
        ClaimRole role = ClaimRole.grantable(roleCode).orElse(null);
        if (role == null) {
            owner.sendMessage(MINI_MESSAGE.deserialize("<red>The role is manager or member."));
            return;
        }
        changeMember(owner, name, (claim, target) -> claims.setMember(owner.getUniqueId(), claim, target, role),
                "<green><name> is now a " + role.code() + " of this claim.");
    }

    private void untrust(Player owner, String name) {
        changeMember(owner, name, (claim, target) -> claims.removeMember(owner.getUniqueId(), claim, target),
                "<green><name> no longer has a role in this claim.");
    }

    private void changeMember(Player owner, String name,
                              java.util.function.BiFunction<UUID, UUID, CompletableFuture<ClaimService.MemberChange>> change,
                              String done) {
        Location here = owner.getLocation();
        ActiveClaim active = claims.index().at(here.getWorld().getUID(), here.getBlockX(), here.getBlockZ(),
                System.currentTimeMillis()).orElse(null);
        if (active == null) {
            owner.sendMessage(MINI_MESSAGE.deserialize("<yellow>Stand in your claim to change who may use it."));
            return;
        }
        OfflinePlayer target = plugin.getServer().getOfflinePlayerIfCached(name);
        if (target == null) {
            owner.sendMessage(MINI_MESSAGE.deserialize("<red>No player with that name has played on this server."));
            return;
        }
        String shown = target.getName() == null ? name : target.getName();
        reply(change.apply(active.claim().claimId(), target.getUniqueId()), owner.getUniqueId(), result -> switch (result) {
            case CHANGED -> MINI_MESSAGE.deserialize(done, Placeholder.unparsed("name", shown));
            case NOT_OWNER -> MINI_MESSAGE.deserialize("<red>Only the claim's owner can change roles.");
            case OWNER_ITSELF -> MINI_MESSAGE.deserialize("<yellow>The owner already has every right.");
            case UNKNOWN_PLAYER -> MINI_MESSAGE.deserialize("<red>That player has no account here.");
            case NOT_A_MEMBER -> MINI_MESSAGE.deserialize("<yellow><name> had no role in this claim.",
                    Placeholder.unparsed("name", shown));
            case NO_CLAIM -> MINI_MESSAGE.deserialize("<yellow>This claim is no longer active.");
        });
    }

    private void adminCreate(Player admin, String ownerName, int days) {
        Selection selection = selections.get(admin.getUniqueId());
        ClaimArea area = selection == null ? null : selection.area();
        if (area == null) {
            admin.sendMessage(NEED_SELECTION);
            return;
        }
        if (outsideBorder(admin, area)) {
            return;
        }
        OfflinePlayer owner = plugin.getServer().getOfflinePlayerIfCached(ownerName);
        if (owner == null) {
            admin.sendMessage(MINI_MESSAGE.deserialize("<red>No player with that name has played on this server."));
            return;
        }
        reply(claims.create(owner.getUniqueId(), area, Duration.ofDays(days)), admin.getUniqueId(), result -> switch (result) {
            case ClaimService.CreateResult.Created created -> describe("<green>Claim created.", created.claim());
            case ClaimService.CreateResult.Rejected rejected -> MINI_MESSAGE.deserialize("<red>Not created: <reason>",
                    Placeholder.unparsed("reason", explain(rejected.reason())));
        });
    }

    private Component describe(String heading, Claim claim) {
        ClaimArea area = claim.area();
        return MINI_MESSAGE.deserialize(heading
                        + "\n<gray>Owner: <white><owner></white>"
                        + "\n<gray>Area: <white><x1>,<z1> to <x2>,<z2></white> (<size> blocks)"
                        + "\n<gray>Expires: <white><expires></white>",
                TagResolver.resolver(
                        Placeholder.unparsed("owner", name(claim.owner())),
                        Placeholder.unparsed("x1", Integer.toString(area.minX())),
                        Placeholder.unparsed("z1", Integer.toString(area.minZ())),
                        Placeholder.unparsed("x2", Integer.toString(area.maxX())),
                        Placeholder.unparsed("z2", Integer.toString(area.maxZ())),
                        Placeholder.unparsed("size", Long.toString(area.area())),
                        Placeholder.unparsed("expires", TIME.format(Instant.ofEpochMilli(claim.expiresAt())))));
    }

    static String explain(ClaimService.Rejection reason) {
        return switch (reason) {
            case OVERLAP -> "it overlaps an active claim.";
            case UNKNOWN_PLAYER -> "that player has no account here.";
            case INVALID_DURATION -> "a claim lasts 1 to " + ClaimService.MAX_DURATION.toDays() + " days.";
            case TOO_MANY_CLAIMS -> "that player already has " + ClaimService.MAX_ACTIVE_CLAIMS + " active claims.";
            case TOO_MUCH_AREA -> "that player's claims would cover more than " + ClaimService.MAX_TOTAL_AREA + " blocks.";
            case NOT_ACTIVE -> "this claim is not active.";
            case NOT_OWNER -> "only the claim's owner can do that.";
            case STARTER_USED -> "your free starter claim was used already.";
            case STARTER_TOO_LARGE -> "a starter claim covers at most " + ClaimService.STARTER_MAX_AREA + " blocks.";
            case LOCKED_OUT -> "a claim here expired less than " + ClaimService.LOCKOUT.toMinutes()
                    + " minutes ago; nobody can claim this ground yet.";
        };
    }

    private String name(UUID id) {
        String name = plugin.getServer().getOfflinePlayer(id).getName();
        return name == null ? id.toString() : name;
    }

    // Brings a database result back to the main thread and to the player who asked, if still online.
    private <T> void reply(CompletableFuture<T> future, UUID playerId, java.util.function.Function<T, Component> render) {
        future.whenComplete((value, failure) -> {
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    Player player = plugin.getServer().getPlayer(playerId);
                    if (player == null) {
                        return;
                    }
                    if (failure != null) {
                        plugin.getLogger().log(Level.WARNING, "/claim failed for " + playerId, failure);
                        player.sendMessage(FAILED);
                    } else {
                        player.sendMessage(render.apply(value));
                    }
                });
            } catch (RuntimeException ignored) {
                // The plugin is being disabled; nobody is waiting for the answer.
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        selections.remove(event.getPlayer().getUniqueId());
        awaiting.remove(event.getPlayer().getUniqueId());
        placing.remove(event.getPlayer().getUniqueId());
        outline.hide(event.getPlayer().getUniqueId());
    }

    /** One corner of a selection. */
    record Corner(UUID world, int x, int z) {
    }

    /** The two corners a player has marked; either may be missing. */
    record Selection(Corner first, Corner second) {

        /** The selected rectangle, or null until both corners are set in the same world. */
        ClaimArea area() {
            if (first == null || second == null || !first.world().equals(second.world())) {
                return null;
            }
            return ClaimArea.between(first.world(), first.x(), first.z(), second.x(), second.z());
        }
    }
}
