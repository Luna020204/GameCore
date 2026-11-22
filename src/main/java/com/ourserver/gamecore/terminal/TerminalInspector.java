package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.claims.ClaimIndex;
import com.ourserver.gamecore.economy.Money;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Everything an admin may want to know about one placed terminal (GDD 6.2 "자동판매 터미널 소유 ·
 * 수령 · 상태 · 입력재고 확인"), for {@code /gcadmin terminal}. Read-only; main thread only.
 */
public final class TerminalInspector {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final Server server;
    private final TerminalBlocks blocks;
    private final ClaimIndex claims;

    TerminalInspector(Server server, TerminalBlocks blocks, ClaimIndex claims) {
        this.server = Objects.requireNonNull(server, "server");
        this.blocks = Objects.requireNonNull(blocks, "blocks");
        this.claims = Objects.requireNonNull(claims, "claims");
    }

    /** A description of the terminal at {@code block}, or a short note when it is not one. */
    public Component describe(Block block) {
        TerminalBlockData.Decoded decoded = blocks.read(block);
        if (decoded instanceof TerminalBlockData.Decoded.NotTerminal) {
            return MINI_MESSAGE.deserialize("<yellow>That block is not an Auto-Sell Terminal.");
        }
        if (decoded instanceof TerminalBlockData.Decoded.Corrupt corrupt) {
            return MINI_MESSAGE.deserialize("<red>Damaged terminal data: <reason>",
                    Placeholder.unparsed("reason", corrupt.reason()));
        }
        TerminalBlockData data = ((TerminalBlockData.Decoded.Terminal) decoded).data();
        if (!(block.getState(false) instanceof Barrel barrel)) {
            return MINI_MESSAGE.deserialize("<yellow>That block is not an Auto-Sell Terminal.");
        }
        TerminalStatus status = blocks.readStatus(barrel);
        long now = System.currentTimeMillis();
        String claim = blocks.readClaim(barrel)
                .map(binding -> binding.claimId() == null
                        ? "outside any claim"
                        : binding.claimId() + (binding.allowsSelling(claims.byId(binding.claimId()), now) ? " (active)" : " (expired)"))
                .orElse("not recorded yet");
        boolean reserved = barrel.getPersistentDataContainer().has(blocks.reservationKey);
        return MINI_MESSAGE.deserialize(
                "<gold>Auto-Sell Terminal</gold> <dark_gray><id>"
                        + "\n<gray>At: <white><at></white>  Placed: <white><placed></white>"
                        + "\n<gray>Registered owner: <white><owner></white> <ownerstate>"
                        + "\n<gray>Payout recipient: <white><recipient></white>"
                        + "\n<gray>Paused: <white><paused></white>  Reserved sale: <white><reserved></white>"
                        + "\n<gray>Claim: <white><claim></white>"
                        + "\n<gray>Last sale: <white><last></white>"
                        + "\n<gray>Stock: <white><stock></white>",
                Placeholder.unparsed("id", data.terminalId().toString()),
                Placeholder.unparsed("at", block.getWorld().getName() + " " + block.getX() + "," + block.getY() + "," + block.getZ()),
                Placeholder.unparsed("placed", Instant.ofEpochMilli(data.placedAt()).toString()),
                Placeholder.unparsed("owner", name(data.registeredOwner())),
                Placeholder.parsed("ownerstate", server.getPlayer(data.registeredOwner()) != null ? "<green>(online)" : "<gray>(offline)"),
                Placeholder.unparsed("recipient", name(data.payoutRecipient())),
                Placeholder.unparsed("paused", Boolean.toString(status.paused())),
                Placeholder.unparsed("reserved", reserved ? "yes" : "no"),
                Placeholder.unparsed("claim", claim),
                Placeholder.unparsed("last", status.lastSaleMinor().isPresent() && status.lastSaleAt().isPresent()
                        ? Money.ofMinor(status.lastSaleMinor().getAsLong()).format() + " coins at " + Instant.ofEpochMilli(status.lastSaleAt().getAsLong())
                        : "none"),
                Placeholder.unparsed("stock", stock(barrel.getInventory().getContents())));
    }

    /** {@code IRON_INGOT x64, DIRT x5} in material order, or {@code empty}. */
    static String stock(ItemStack[] contents) {
        Map<Material, Integer> totals = new TreeMap<>();
        for (ItemStack item : contents) {
            if (item != null && !item.isEmpty()) {
                totals.merge(item.getType(), item.getAmount(), Integer::sum);
            }
        }
        if (totals.isEmpty()) {
            return "empty";
        }
        return totals.entrySet().stream().map(e -> e.getKey().name() + " x" + e.getValue()).collect(Collectors.joining(", "));
    }

    private String name(UUID id) {
        String name = server.getOfflinePlayer(id).getName();
        return name == null ? id.toString() : name + " (" + id + ")";
    }
}
