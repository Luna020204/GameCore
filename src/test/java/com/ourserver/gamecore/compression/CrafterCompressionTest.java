package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.claims.ActiveClaim;
import com.ourserver.gamecore.claims.Claim;
import com.ourserver.gamecore.claims.ClaimArea;
import com.ourserver.gamecore.claims.ClaimIndex;
import com.ourserver.gamecore.claims.ClaimRole;
import com.ourserver.gamecore.common.item.CustomItemFactory;
import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import com.ourserver.gamecore.common.item.CustomItemKeys;
import com.ourserver.gamecore.common.item.TestRegistries;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Crafter;
import org.bukkit.block.Orientation;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrafterCompressionTest {

    private static final CondensedRecipe RECIPE = CondensedRecipe.CONDENSED_BONE_MEAL;
    private static final MatrixSlot FULL = MatrixSlot.vanilla(Material.BONE_MEAL, 64);
    private static final CondensedRecipe.Match READY = RECIPE.match(Collections.nCopies(9, FULL));
    private static final CondensedRecipe.Match NOT_READY = RECIPE.match(Collections.nCopies(9, MatrixSlot.EMPTY));

    // --- the feature flag

    @Test
    void theFeatureIsOffUnlessTurnedOn() {
        assertFalse(CrafterCompression.enabled(key -> null), "missing means off");
        assertFalse(CrafterCompression.enabled(Map.<String, Object>of(CrafterCompression.ENABLED_KEY, false)::get));
        assertTrue(CrafterCompression.enabled(Map.<String, Object>of(CrafterCompression.ENABLED_KEY, true)::get));
        assertThrows(IllegalArgumentException.class,
                () -> CrafterCompression.enabled(Map.<String, Object>of(CrafterCompression.ENABLED_KEY, "yes")::get));
    }

    @Test
    void theShippedConfigKeepsItOff() throws Exception {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("config.yml")) {
            assertNotNull(in);
            YamlConfiguration config = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            assertTrue(config.contains(CrafterCompression.ENABLED_KEY));
            assertFalse(CrafterCompression.enabled(config::get));
        }
    }

    @Test
    void everyPlayerMayTryTheCommandButItChecksTheClaim() throws Exception {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("plugin.yml")) {
            assertNotNull(in);
            YamlConfiguration descriptor = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            assertTrue(descriptor.getBoolean("permissions." + CrafterCommand.PERMISSION + ".default"));
            assertEquals("gamecore.admin", CrafterCommand.ADMIN_PERMISSION);
        }
    }

    // --- the decision

    @Test
    void onlyACrafterWithTheModeIsTouched() {
        for (boolean applies : new boolean[] {true, false}) {
            for (boolean pending : new boolean[] {true, false}) {
                assertEquals(CrafterCompression.Decision.VANILLA, CrafterCompression.decide(false, applies, pending, READY));
                assertEquals(CrafterCompression.Decision.VANILLA, CrafterCompression.decide(false, applies, pending, NOT_READY));
            }
        }
    }

    @Test
    void aCrafterWithTheModeCompressesOnlyAFullGridAndOtherwiseWaits() {
        assertEquals(CrafterCompression.Decision.COMPRESS, CrafterCompression.decide(true, true, false, READY));
        assertEquals(CrafterCompression.Decision.WAIT, CrafterCompression.decide(true, true, false, NOT_READY));
        assertEquals(CrafterCompression.Decision.WAIT, CrafterCompression.decide(true, false, false, READY), "claim not active");
        assertEquals(CrafterCompression.Decision.WAIT, CrafterCompression.decide(true, true, true, READY), "unconfirmed craft");
        List<MatrixSlot> almost = new ArrayList<>(Collections.nCopies(9, FULL));
        almost.set(8, MatrixSlot.vanilla(Material.BONE_MEAL, 63));
        assertEquals(CrafterCompression.Decision.WAIT, CrafterCompression.decide(true, true, false, RECIPE.match(almost)), "575");
    }

    @Test
    void theModeBelongsToTheClaimItWasTurnedOnIn() {
        UUID claim = UUID.randomUUID();
        assertTrue(CrafterCompression.claimApplies(Optional.of(claim), Optional.of(claim)));
        assertFalse(CrafterCompression.claimApplies(Optional.of(claim), Optional.empty()), "expired");
        assertFalse(CrafterCompression.claimApplies(Optional.of(claim), Optional.of(UUID.randomUUID())), "another claim");
        assertFalse(CrafterCompression.claimApplies(Optional.empty(), Optional.of(claim)), "damaged value");
        assertEquals(Optional.of(claim), CrafterCompression.parseClaim(claim.toString()));
        assertEquals(Optional.empty(), CrafterCompression.parseClaim("not-a-uuid"));
        assertEquals(Optional.empty(), CrafterCompression.parseClaim(null));
    }

    // --- the command

    @Test
    void ownersManagersAndAdminsMayUseTheCommandButMembersAndOthersMayNot() {
        assertTrue(CrafterCompression.mayUse(Optional.of(ClaimRole.OWNER), false));
        assertTrue(CrafterCompression.mayUse(Optional.of(ClaimRole.MANAGER), false));
        assertFalse(CrafterCompression.mayUse(Optional.of(ClaimRole.MEMBER), false));
        assertFalse(CrafterCompression.mayUse(Optional.of(ClaimRole.VISITOR), false));
        assertFalse(CrafterCompression.mayUse(Optional.empty(), false), "no claim: admins only");
        assertTrue(CrafterCompression.mayUse(Optional.empty(), true));
        assertTrue(CrafterCompression.mayUse(Optional.of(ClaimRole.VISITOR), true));
        assertTrue(CrafterCompression.mayUse(Optional.of(ClaimRole.MEMBER), true));
    }

    @Test
    void theRoleComesFromTheClaimItself() {
        UUID owner = UUID.randomUUID();
        UUID manager = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        UUID outsider = UUID.randomUUID();
        ActiveClaim claim = new ActiveClaim(
                new Claim(UUID.randomUUID(), owner, new ClaimArea(UUID.randomUUID(), 0, 0, 15, 15), 1L, Long.MAX_VALUE),
                Map.of(manager, ClaimRole.MANAGER, member, ClaimRole.MEMBER));
        Optional<ActiveClaim> here = Optional.of(claim);

        assertTrue(CrafterCompression.mayUse(here, owner, false), "owner");
        assertTrue(CrafterCompression.mayUse(here, manager, false), "manager");
        assertFalse(CrafterCompression.mayUse(here, member, false), "member");
        assertFalse(CrafterCompression.mayUse(here, outsider, false), "outside player");
        assertTrue(CrafterCompression.mayUse(here, outsider, true), "gamecore.admin");
        assertFalse(CrafterCompression.mayUse(Optional.empty(), owner, false), "no claim over the Crafter");
        assertTrue(CrafterCompression.mayUse(Optional.empty(), outsider, true));

        // A manager removed by the owner loses it at once: the index holds the new snapshot.
        assertFalse(CrafterCompression.mayUse(Optional.of(claim.withoutMember(manager)), manager, false));
        assertTrue(CrafterCompression.mayUse(Optional.of(claim.withMember(member, ClaimRole.MANAGER)), member, false));
    }

    @Test
    void theStatusShowsTheModeAndTheCount() {
        assertTrue(CrafterCommand.modeText(false, false, false).contains("off"));
        assertTrue(CrafterCommand.modeText(true, true, false).contains("on"));
        assertTrue(CrafterCommand.modeText(true, false, false).contains("paused"));
        assertTrue(CrafterCommand.modeText(true, true, true).contains("unconfirmed"));

        List<MatrixSlot> slots = new ArrayList<>(Collections.nCopies(9, MatrixSlot.EMPTY));
        slots.set(0, FULL);
        slots.set(1, MatrixSlot.vanilla(Material.BONE_MEAL, 12));
        slots.set(4, new MatrixSlot(Material.BONE_MEAL, 64, true));
        slots.set(5, MatrixSlot.vanilla(Material.DIRT, 3));
        assertEquals(76, CrafterCompression.rawTotal(RECIPE, slots), "custom and other items do not count");
        assertEquals("64 12 0 / 0 x x / 0 0 0", CrafterCompression.gridRows(RECIPE, slots));
        assertEquals(576, CrafterCompression.rawTotal(RECIPE, Collections.nCopies(9, FULL)));
    }

    // --- the Crafter's front

    @Test
    void theOutputIsOnTheSideTheCrafterFaces() {
        for (Orientation orientation : Orientation.values()) {
            BlockFace front = CrafterCompression.front(orientation.name());
            assertEquals(orientation.name().substring(0, orientation.name().indexOf('_')), front.name());
        }
        assertEquals(BlockFace.NORTH, CrafterCompression.front("NORTH_UP"));
        assertEquals(BlockFace.DOWN, CrafterCompression.front("DOWN_EAST"));
        assertThrows(IllegalArgumentException.class, () -> CrafterCompression.front("NORTH"));
        assertThrows(IllegalArgumentException.class, () -> CrafterCompression.front("NORTH_WEST_UP".substring(5)));
    }

    @Test
    void thePendingRecordNamesTheCraft() {
        UUID craft = UUID.randomUUID();
        String record = CrafterCompression.pendingRecord(craft, 1234L, "chest north 1 2 3", 7);
        assertTrue(record.contains(craft.toString()));
        assertTrue(record.contains("before=7"));
        assertTrue(record.contains("chest north 1 2 3"));
        assertTrue(record.contains("input=576"));
    }

    // --- the mode on the block

    private static final NamespacedKey MODE = new NamespacedKey("gamecore", "crafter_compression");
    private static final NamespacedKey PENDING = new NamespacedKey("gamecore", "crafter_compression_pending");
    private final CrafterBlocks blocks = new CrafterBlocks(MODE, PENDING);

    @Test
    void theModeIsStoredOnTheCrafterAndReadBackAfterAReload() {
        Map<NamespacedKey, Object> saved = new HashMap<>();
        UUID claim = UUID.randomUUID();
        blocks.writeMode(pdc(saved), claim);

        // A chunk reload or restart reads the block entity's saved data into a new container.
        PersistentDataContainer reloaded = pdc(new HashMap<>(saved));
        assertTrue(blocks.modeStored(reloaded));
        assertEquals(Optional.of(claim), blocks.boundClaim(reloaded));
        assertFalse(blocks.pending(reloaded));
        assertEquals(claim.toString(), saved.get(MODE), "a plain string, readable by an admin");
    }

    @Test
    void erasingTheModeNeverErasesAnUnconfirmedCraft() {
        Map<NamespacedKey, Object> saved = new HashMap<>();
        saved.put(MODE, UUID.randomUUID().toString());
        saved.put(PENDING, "craft=...");
        PersistentDataContainer data = pdc(saved);
        assertTrue(blocks.pending(data));
        assertEquals(Optional.of("craft=..."), blocks.pendingRecord(data));

        blocks.eraseMode(data);

        assertFalse(blocks.modeStored(data));
        assertTrue(blocks.pending(data), "only an admin's resolve removes it");
    }

    // --- unconfirmed crafts

    private static final String RECORD = CrafterCompression.pendingRecord(
            UUID.fromString("1a2b3c4d-0000-4000-8000-000000000001"), 1L, "chest north 0 64 0", 3);

    @Test
    void anUnconfirmedCraftBlocksNormalModeChanges() {
        assertTrue(CrafterCompression.mayChangeMode(false));
        assertFalse(CrafterCompression.mayChangeMode(true), "on and off are refused while a craft is unconfirmed");
    }

    @Test
    void onlyTheExactMarkerTheAdminLookedAtIsCleared() {
        Map<NamespacedKey, Object> saved = new HashMap<>();
        saved.put(MODE, UUID.randomUUID().toString());
        saved.put(PENDING, RECORD);
        PersistentDataContainer data = pdc(saved);

        assertFalse(blocks.clearPending(data, RECORD.replace("before=3", "before=4")), "a newer marker meanwhile");
        assertFalse(blocks.clearPending(data, null));
        assertTrue(blocks.pending(data));

        assertTrue(blocks.clearPending(data, RECORD));
        assertFalse(blocks.pending(data));
        assertTrue(blocks.modeStored(data), "the mode stays on: it compresses again after the resolve");
        assertFalse(blocks.clearPending(data, RECORD), "nothing left to clear");
    }

    @Test
    void theAdminMustTypeTheCraftIdShownInTheStatus() {
        assertEquals(Optional.of(UUID.fromString("1a2b3c4d-0000-4000-8000-000000000001")),
                CrafterCompression.pendingCraftId(RECORD));
        assertEquals("1a2b3c4d", CrafterCompression.shortCraftId(RECORD));
        assertTrue(CrafterCompression.sameCraft(RECORD, "1a2b3c4d"));
        assertTrue(CrafterCompression.sameCraft(RECORD, "1A2B3C4D-0000"));
        assertFalse(CrafterCompression.sameCraft(RECORD, "1a2b3c4"), "too short to be deliberate");
        assertFalse(CrafterCompression.sameCraft(RECORD, "ffffffff"));
        assertFalse(CrafterCompression.sameCraft(RECORD, "damaged"));

        assertEquals("damaged", CrafterCompression.shortCraftId("garbage"));
        assertTrue(CrafterCompression.sameCraft("garbage", "damaged"), "a damaged marker can still be resolved");
        assertFalse(CrafterCompression.sameCraft(null, "damaged"));
    }

    @Test
    void anAdminResolvesAsDeliveredOrRefund() {
        assertEquals(Optional.of(CrafterCompression.Resolution.DELIVERED), CrafterCompression.Resolution.parse("delivered"));
        assertEquals(Optional.of(CrafterCompression.Resolution.REFUND), CrafterCompression.Resolution.parse("REFUND"));
        assertEquals(Optional.empty(), CrafterCompression.Resolution.parse("retry"), "no retry: that could duplicate");
        assertEquals(Optional.empty(), CrafterCompression.Resolution.parse("clear"));
    }

    @Test
    void onlyAdminsSeeTheResolveCommand() {
        CrafterCommand command = new CrafterCommand(enabledPlugin(), blocks, new ClaimIndex(), RECIPE, IDENTIFIER);
        var compress = command.build().getChild("compress");
        var resolve = compress.getChild("resolve");
        assertNotNull(resolve);

        assertFalse(resolve.canUse(source(Set.of(CrafterCommand.PERMISSION))), "owners and managers cannot");
        assertTrue(resolve.canUse(source(Set.of(CrafterCommand.PERMISSION, CrafterCommand.ADMIN_PERMISSION))));
        assertTrue(compress.getChild("off").canUse(source(Set.of(CrafterCommand.PERMISSION))));
    }

    private static Plugin enabledPlugin() {
        return (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[] {Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isEnabled" -> true;
                    case "getLogger" -> Logger.getLogger("CrafterCompressionTest");
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static io.papermc.paper.command.brigadier.CommandSourceStack source(Set<String> permissions) {
        org.bukkit.command.CommandSender sender = proxy(org.bukkit.command.CommandSender.class, (method, args) -> switch (method) {
            case "hasPermission" -> permissions.contains(String.valueOf(args[0]));
            default -> throw new UnsupportedOperationException(method);
        });
        return proxy(io.papermc.paper.command.brigadier.CommandSourceStack.class, (method, args) -> switch (method) {
            case "getSender" -> sender;
            default -> throw new UnsupportedOperationException(method);
        });
    }

    @Test
    void aDamagedModeStillHoldsTheCrafterBack() {
        Map<NamespacedKey, Object> saved = new HashMap<>();
        saved.put(MODE, "garbage");
        PersistentDataContainer data = pdc(saved);

        assertTrue(blocks.modeStored(data), "it was turned on, so it does not fall back to vanilla");
        assertEquals(Optional.empty(), blocks.boundClaim(data));
        assertEquals(CrafterCompression.Decision.WAIT, CrafterCompression.decide(blocks.modeStored(data),
                CrafterCompression.claimApplies(blocks.boundClaim(data), Optional.of(UUID.randomUUID())), false, READY));
    }

    // --- the listener on the event

    private static final CustomItemIdentifier IDENTIFIER = new CustomItemIdentifier(
            TestRegistries.builderWithoutMaterialCheck().build(),
            new CustomItemKeys(new NamespacedKey("gamecore", CustomItemKeys.ITEM_ID),
                    new NamespacedKey("gamecore", CustomItemKeys.ITEM_VERSION)));

    // No scheduler: a test that schedules a task fails.
    private static final Plugin PLUGIN = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(),
            new Class<?>[] {Plugin.class}, (proxy, method, args) -> switch (method.getName()) {
                case "getLogger" -> Logger.getLogger("CrafterCompressionTest");
                default -> throw new UnsupportedOperationException(method.getName());
            });

    private final CrafterCompressionListener listener = new CrafterCompressionListener(PLUGIN, blocks, new ClaimIndex(),
            RECIPE, IDENTIFIER, new CustomItemFactory(IDENTIFIER));

    @Test
    void aCrafterWithoutTheModeIsLeftToVanilla() {
        CrafterCraftEvent event = new CrafterCraftEvent(crafterBlock(new HashMap<>()), null, null);

        listener.onCraft(event);
        listener.onCraftMonitor(event);

        assertFalse(event.isCancelled());
    }

    @Test
    void aCrafterWithTheModeIsCancelledAtHighAndMonitorChangesNothing() {
        Map<NamespacedKey, Object> saved = new HashMap<>();
        saved.put(MODE, UUID.randomUUID().toString());
        CrafterCraftEvent event = new CrafterCraftEvent(crafterBlock(saved), null, null);

        listener.onCraft(event);
        assertTrue(event.isCancelled(), "an empty grid: no bone block");

        listener.onCraftMonitor(event);
        assertTrue(event.isCancelled(), "MONITOR only reads");
        assertEquals(1, saved.size(), "nothing written to the block either");
    }

    @Test
    void theHandlersRunAtHighAndMonitorAndHighSkipsCancelledCrafts() throws Exception {
        Method high = CrafterCompressionListener.class.getDeclaredMethod("onCraft", CrafterCraftEvent.class);
        Method monitor = CrafterCompressionListener.class.getDeclaredMethod("onCraftMonitor", CrafterCraftEvent.class);
        assertEquals(EventPriority.HIGH, high.getAnnotation(EventHandler.class).priority());
        assertTrue(high.getAnnotation(EventHandler.class).ignoreCancelled(), "a craft the guard cancelled is never queued");
        assertEquals(EventPriority.MONITOR, monitor.getAnnotation(EventHandler.class).priority());

        Method guard = CompressionItemGuard.class.getDeclaredMethod("onCrafterCraft", CrafterCraftEvent.class);
        assertEquals(EventPriority.LOW, guard.getAnnotation(EventHandler.class).priority(), "the guard runs first");
    }

    @Test
    void aCancelledCraftIsQueuedOnlyIfHighFoundItReady() {
        CrafterCraftQueue queue = new CrafterCraftQueue();
        CrafterCraftQueue.Position at = new CrafterCraftQueue.Position(UUID.randomUUID(), 1, 2, 3);

        assertFalse(queue.onHigh(at, CrafterCompression.Decision.VANILLA), "not cancelled");
        assertFalse(queue.onMonitor(at, true), "cancelled by someone else: not ours to craft");

        assertTrue(queue.onHigh(at, CrafterCompression.Decision.WAIT));
        assertFalse(queue.onMonitor(at, true));

        assertTrue(queue.onHigh(at, CrafterCompression.Decision.COMPRESS));
        assertTrue(queue.onMonitor(at, true));
        assertTrue(queue.onHigh(at, CrafterCompression.Decision.COMPRESS));
        assertFalse(queue.onMonitor(at, true), "already queued");
        assertEquals(1, queue.size());

        CrafterCraftQueue.Position other = new CrafterCraftQueue.Position(at.world(), 17, 2, 3);
        assertTrue(queue.onHigh(other, CrafterCompression.Decision.COMPRESS));
        assertTrue(queue.onMonitor(other, true));
        queue.dropChunk(at.world(), 0, 0);
        assertFalse(queue.take(at), "its chunk unloaded");
        assertTrue(queue.take(other), "a neighbouring chunk is untouched");
    }

    // --- fakes

    @SuppressWarnings("unchecked")
    private static PersistentDataContainer pdc(Map<NamespacedKey, Object> values) {
        return (PersistentDataContainer) Proxy.newProxyInstance(PersistentDataContainer.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "has" -> values.containsKey((NamespacedKey) args[0]);
                    case "get" -> values.get((NamespacedKey) args[0]);
                    case "set" -> {
                        values.put((NamespacedKey) args[0], args[2]);
                        yield null;
                    }
                    case "remove" -> {
                        values.remove((NamespacedKey) args[0]);
                        yield null;
                    }
                    case "isEmpty" -> values.isEmpty();
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static Block crafterBlock(Map<NamespacedKey, Object> data) {
        UUID worldId = UUID.randomUUID();
        World world = proxy(World.class, (method, args) -> switch (method) {
            case "getUID" -> worldId;
            case "getName" -> "world";
            default -> throw new UnsupportedOperationException(method);
        });
        Inventory inventory = proxy(Inventory.class, (method, args) -> switch (method) {
            case "getContents" -> new ItemStack[9];
            default -> throw new UnsupportedOperationException(method);
        });
        Crafter crafter = proxy(Crafter.class, (method, args) -> switch (method) {
            case "getPersistentDataContainer" -> pdc(data);
            case "getInventory" -> inventory;
            default -> throw new UnsupportedOperationException(method);
        });
        return proxy(Block.class, (method, args) -> switch (method) {
            case "getState" -> crafter;
            case "getWorld" -> world;
            case "getX" -> 10;
            case "getY" -> 64;
            case "getZ" -> -5;
            default -> throw new UnsupportedOperationException(method);
        });
    }

    private interface Handler {
        Object handle(String method, Object[] args);
    }

    private static <T> T proxy(Class<T> type, Handler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> type.getSimpleName();
                    default -> handler.handle(method.getName(), args);
                }));
    }
}
