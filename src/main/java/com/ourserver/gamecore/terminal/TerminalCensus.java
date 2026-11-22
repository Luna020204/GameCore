package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.admin.AutoSellSwitch;
import com.ourserver.gamecore.claims.ClaimIndex;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Every 5 minutes, counts the loaded Auto-Sell Terminals by what the sell cycle would do with them,
 * with the chunk state and how many online owners are AFK (GDD 6.2). Writes one line to the server
 * log and one row to {@code census/terminals-<UTC date>.csv}, the file off the main thread.
 *
 * <p>Read-only: unlike the sell cycle it never records a claim binding on a terminal that has none;
 * it works out the binding the terminal would get instead.
 */
final class TerminalCensus implements Runnable {

    static final long INTERVAL_TICKS = 5 * 60 * 20L;
    /** An online player idle this long counts as AFK. */
    static final Duration AFK_AFTER = Duration.ofMinutes(5);
    static final String FOLDER = "census";

    private final Plugin plugin;
    private final TerminalBlocks blocks;
    private final ClaimIndex claims;
    private final AutoSellSwitch autoSell;
    private final Path folder;
    private final Object fileLock = new Object();

    TerminalCensus(Plugin plugin, TerminalBlocks blocks, ClaimIndex claims, AutoSellSwitch autoSell, Path dataFolder) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.autoSell = Objects.requireNonNull(autoSell, "autoSell");
        this.folder = Objects.requireNonNull(dataFolder, "dataFolder").resolve(FOLDER);
    }

    /** Starts the timer. GameCore cancels it with its other tasks in onDisable. */
    void start() {
        plugin.getServer().getScheduler().runTaskTimer(plugin, this, INTERVAL_TICKS, INTERVAL_TICKS);
    }

    @Override
    public void run() {
        CensusSnapshot snapshot = take(System.currentTimeMillis());
        plugin.getLogger().info(snapshot.summary());
        try {
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> write(snapshot));
        } catch (RuntimeException e) {
            // The plugin is disabling; this census is only in the log.
        }
    }

    /** Main thread only. */
    CensusSnapshot take(long now) {
        Set<UUID> online = new HashSet<>();
        Set<UUID> afk = new HashSet<>();
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            online.add(player.getUniqueId());
            if (isAfk(player.getIdleDuration())) {
                afk.add(player.getUniqueId());
            }
        }
        boolean autoSellAllowed = autoSell.allowsNewSales();
        Map<CensusSnapshot.TerminalState, Integer> states = new EnumMap<>(CensusSnapshot.TerminalState.class);
        int loaded = 0;
        int forced = 0;
        int terminalChunks = 0;
        int readyOwnersAfk = 0;
        for (World world : plugin.getServer().getWorlds()) {
            for (Chunk chunk : world.getLoadedChunks()) {
                loaded++;
                if (chunk.isForceLoaded()) {
                    forced++;
                }
                boolean hasTerminal = false;
                for (BlockState state : chunk.getTileEntities(block -> block.getType() == Material.BARREL, false)) {
                    if (!(state instanceof Barrel barrel)
                            || !(blocks.read(barrel) instanceof TerminalBlockData.Decoded.Terminal terminal)) {
                        continue;
                    }
                    hasTerminal = true;
                    UUID owner = terminal.data().registeredOwner();
                    CensusSnapshot.TerminalState found = CensusSnapshot.TerminalState.of(
                            barrel.getPersistentDataContainer().has(blocks.reservationKey), autoSellAllowed,
                            online.contains(owner), blocks.readStatus(barrel).paused(), claimAllows(barrel, now));
                    states.merge(found, 1, Integer::sum);
                    if (found == CensusSnapshot.TerminalState.READY && afk.contains(owner)) {
                        readyOwnersAfk++;
                    }
                }
                if (hasTerminal) {
                    terminalChunks++;
                }
            }
        }
        return new CensusSnapshot(now, online.size(), afk.size(), loaded, forced, terminalChunks, states, readyOwnersAfk);
    }

    static boolean isAfk(Duration idle) {
        return idle.compareTo(AFK_AFTER) >= 0;
    }

    // The sell cycle's claim check without its write: a terminal with no binding yet gets the claim it stands in.
    private boolean claimAllows(Barrel barrel, long now) {
        TerminalClaimBinding binding = blocks.readClaim(barrel).orElseGet(() -> TerminalClaimBinding.at(
                claims.at(barrel.getWorld().getUID(), barrel.getX(), barrel.getZ(), now)));
        UUID claimId = binding.claimId();
        return binding.allowsSelling(claimId == null ? Optional.empty() : claims.byId(claimId), now);
    }

    void write(CensusSnapshot snapshot) {
        Path file = file(folder, snapshot.at());
        synchronized (fileLock) {
            try {
                Files.createDirectories(folder);
                boolean fresh = Files.notExists(file);
                String text = (fresh ? CensusSnapshot.CSV_HEADER + "\n" : "") + snapshot.csvRow() + "\n";
                Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                plugin.getLogger().log(Level.WARNING, "Could not write the terminal census to " + file, e);
            }
        }
    }

    /** {@code census/terminals-2026-11-21.csv}: one file per UTC day. */
    static Path file(Path folder, long at) {
        LocalDate day = Instant.ofEpochMilli(at).atZone(ZoneOffset.UTC).toLocalDate();
        return folder.resolve("terminals-" + day + ".csv");
    }
}
