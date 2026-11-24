package com.ourserver.gamecore.compression;

import com.ourserver.gamecore.common.item.CustomItemIdentifier;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.block.Crafter;
import org.bukkit.block.Dropper;
import org.bukkit.block.Hopper;
import org.bukkit.block.ShulkerBox;
import org.bukkit.entity.Item;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

/**
 * Reads and writes Crafter Compression Mode on the Crafter itself, and finds where its result goes.
 *
 * <p>The mode is a string in the Crafter's persistent data: the ID of the claim it was turned on in.
 * It is part of the block entity, so it is saved with the chunk and survives chunk reloads and
 * restarts; breaking the Crafter removes it (a new Crafter starts without the mode). Every write
 * goes through a block state copy and one {@code update}, so the grid and the markers change
 * together or not at all.
 */
final class CrafterBlocks {

    final NamespacedKey modeKey;
    final NamespacedKey pendingKey;

    CrafterBlocks(Plugin plugin) {
        this(new NamespacedKey(plugin, "crafter_compression"), new NamespacedKey(plugin, "crafter_compression_pending"));
    }

    CrafterBlocks(NamespacedKey modeKey, NamespacedKey pendingKey) {
        this.modeKey = Objects.requireNonNull(modeKey, "modeKey");
        this.pendingKey = Objects.requireNonNull(pendingKey, "pendingKey");
    }

    // The persistent data, without Paper blocks, so it can be tested.

    boolean modeStored(PersistentDataContainer data) {
        return data.has(modeKey);
    }

    Optional<UUID> boundClaim(PersistentDataContainer data) {
        return CrafterCompression.parseClaim(data.get(modeKey, PersistentDataType.STRING));
    }

    boolean pending(PersistentDataContainer data) {
        return data.has(pendingKey);
    }

    Optional<String> pendingRecord(PersistentDataContainer data) {
        return Optional.ofNullable(data.get(pendingKey, PersistentDataType.STRING));
    }

    void writeMode(PersistentDataContainer data, UUID claimId) {
        data.set(modeKey, PersistentDataType.STRING, claimId.toString());
    }

    /** Removes the mode only. A pending marker stays: only an admin's resolve removes it. */
    void eraseMode(PersistentDataContainer data) {
        data.remove(modeKey);
    }

    /** Removes the marker, only if it is still the one the admin looked at. */
    boolean clearPending(PersistentDataContainer data, String expectedRecord) {
        if (expectedRecord == null || !expectedRecord.equals(data.get(pendingKey, PersistentDataType.STRING))) {
            return false;
        }
        data.remove(pendingKey);
        return true;
    }

    /** {@code resolve delivered}: the result is in the output; the marker goes, nothing else changes. */
    boolean resolveDelivered(Block block, String expectedRecord) {
        if (!(block.getState() instanceof Crafter copy) || !clearPending(copy.getPersistentDataContainer(), expectedRecord)) {
            return false;
        }
        return copy.update(false, false) && block.getState(false) instanceof Crafter live
                && !live.getPersistentDataContainer().has(pendingKey);
    }

    /**
     * {@code resolve refund}: the result never arrived; the raw items go back into the grid and the
     * marker goes, in one update. Only into an empty grid, so nothing in it is written over.
     */
    boolean resolveRefund(Block block, String expectedRecord, ItemStack[] refund) {
        if (!(block.getState() instanceof Crafter copy) || !copy.getSnapshotInventory().isEmpty()
                || refund.length != copy.getSnapshotInventory().getSize()
                || !clearPending(copy.getPersistentDataContainer(), expectedRecord)) {
            return false;
        }
        copy.getSnapshotInventory().setContents(refund);
        return copy.update(false, false) && block.getState(false) instanceof Crafter live
                && !live.getInventory().isEmpty() && !live.getPersistentDataContainer().has(pendingKey);
    }

    // Block writes: a state copy and one update.

    boolean turnOn(Block block, UUID claimId) {
        if (!(block.getState() instanceof Crafter copy) || pending(copy.getPersistentDataContainer())) {
            return false;
        }
        writeMode(copy.getPersistentDataContainer(), claimId);
        return copy.update(false, false);
    }

    boolean turnOff(Block block) {
        if (!(block.getState() instanceof Crafter copy) || pending(copy.getPersistentDataContainer())) {
            return false;
        }
        eraseMode(copy.getPersistentDataContainer());
        return copy.update(false, false);
    }

    static List<MatrixSlot> slots(ItemStack[] contents, CustomItemIdentifier identifier) {
        List<MatrixSlot> slots = new ArrayList<>(contents.length);
        for (ItemStack item : contents) {
            if (item == null || item.isEmpty()) {
                slots.add(MatrixSlot.EMPTY);
            } else {
                slots.add(CompressionCraftListener.slotOf(item.getType(), item.getAmount(), identifier.identify(item)));
            }
        }
        return slots;
    }

    /** The grid of a Crafter block for {@link CrafterCompressionCraft}. */
    CrafterCompressionCraft.Grid<ItemStack[]> grid(Block block, CustomItemIdentifier identifier, CondensedRecipe recipe,
                                                   String output) {
        return new CrafterCompressionCraft.Grid<>() {
            private final UUID craftId = UUID.randomUUID();

            @Override
            public List<MatrixSlot> slots() {
                return block.getState(false) instanceof Crafter crafter
                        ? CrafterBlocks.slots(crafter.getInventory().getContents(), identifier)
                        : List.of();
            }

            @Override
            public ItemStack[] snapshot() {
                if (!(block.getState(false) instanceof Crafter crafter)) {
                    return new ItemStack[0];
                }
                ItemStack[] contents = crafter.getInventory().getContents();
                ItemStack[] copy = new ItemStack[contents.length];
                for (int i = 0; i < contents.length; i++) {
                    copy[i] = contents[i] == null ? null : contents[i].clone();
                }
                return copy;
            }

            @Override
            public boolean clearAndMark(int outputBefore) {
                // The copy is what update() writes back: it must hold the 576 being consumed, nothing else.
                if (!(block.getState() instanceof Crafter copy) || copy.getPersistentDataContainer().has(pendingKey)
                        || !recipe.match(CrafterBlocks.slots(copy.getSnapshotInventory().getContents(), identifier)).matched()) {
                    return false;
                }
                copy.getSnapshotInventory().clear();
                copy.getPersistentDataContainer().set(pendingKey, PersistentDataType.STRING,
                        CrafterCompression.pendingRecord(craftId, System.currentTimeMillis(), output, outputBefore));
                if (!copy.update(false, false)) {
                    return false; // another block now: nothing written
                }
                // update() can report success without a block entity to write to; only the live Crafter counts.
                if (!(live() instanceof Crafter live && live.getInventory().isEmpty()
                        && live.getPersistentDataContainer().has(pendingKey))) {
                    throw new IllegalStateException("The Crafter did not take the emptied grid and marker");
                }
                return true;
            }

            @Override
            public boolean restore(ItemStack[] snapshot) {
                if (!(block.getState() instanceof Crafter copy) || !copy.getSnapshotInventory().isEmpty()
                        || snapshot.length != copy.getSnapshotInventory().getSize()) {
                    return false;
                }
                copy.getSnapshotInventory().setContents(snapshot);
                copy.getPersistentDataContainer().remove(pendingKey);
                return copy.update(false, false) && live() instanceof Crafter live
                        && !live.getInventory().isEmpty() && !live.getPersistentDataContainer().has(pendingKey);
            }

            @Override
            public boolean unmark() {
                if (!(block.getState() instanceof Crafter copy)) {
                    return false;
                }
                copy.getPersistentDataContainer().remove(pendingKey);
                return copy.update(false, false) && live() instanceof Crafter live
                        && !live.getPersistentDataContainer().has(pendingKey);
            }

            private BlockState live() {
                return block.getState(false);
            }
        };
    }

    /** Where a Crafter's result goes. */
    sealed interface Target {

        String describe();

        /** A storage container in front: the result goes in, or the craft waits for room. */
        record Store(Inventory inventory, String describe) implements Target {
        }

        /** No container in front: the result is dropped there, as vanilla does. */
        record Drop(Location location, String describe) implements Target {
        }

        /** Something GameCore does not fill (a furnace, another Crafter) or an unloaded chunk: it waits. */
        record Blocked(String describe) implements Target {
        }
    }

    static Target target(Block crafter) {
        if (!(crafter.getBlockData() instanceof org.bukkit.block.data.type.Crafter data)) {
            return new Target.Blocked("not a crafter");
        }
        BlockFace front = CrafterCompression.front(data.getOrientation().name());
        Block next = crafter.getRelative(front);
        String where = front.name().toLowerCase(java.util.Locale.ROOT) + " " + next.getX() + " " + next.getY() + " " + next.getZ();
        World world = crafter.getWorld();
        if (next.getY() < world.getMinHeight() || next.getY() >= world.getMaxHeight()
                || !world.isChunkLoaded(next.getX() >> 4, next.getZ() >> 4)) {
            return new Target.Blocked(where + " (not loaded)");
        }
        BlockState state = next.getState(false);
        if (state instanceof Container container) {
            if (isStorage(container)) {
                return new Target.Store(container.getInventory(), next.getType().getKey().getKey() + " " + where);
            }
            return new Target.Blocked(next.getType().getKey().getKey() + " " + where + " (not a storage container)");
        }
        return new Target.Drop(next.getLocation().add(0.5, 0.5, 0.5), "dropped " + where);
    }

    private static boolean isStorage(Container container) {
        return container instanceof Chest || container instanceof Barrel || container instanceof ShulkerBox
                || container instanceof Hopper || container instanceof Dropper;
    }

    /** One result into an inventory, counted by what GameCore identifies as the result. */
    static CrafterCompressionCraft.Output store(Inventory inventory, ItemStack result, Predicate<ItemStack> isResult) {
        return store(inventory::getContents, item -> !item.isEmpty() && isResult.test(item), ItemStack::getAmount,
                () -> hasRoom(inventory, result), () -> inventory.addItem(result.clone()));
    }

    static boolean hasRoom(Inventory inventory, ItemStack result) {
        if (inventory.firstEmpty() >= 0) {
            return true;
        }
        for (ItemStack item : inventory.getStorageContents()) {
            if (item != null && item.isSimilar(result) && item.getAmount() < item.getMaxStackSize()) {
                return true;
            }
        }
        return false;
    }

    /**
     * An output container, by its slots. The count is every result across all slots, so a result
     * that landed in any slot, or was split over two, is found; {@code add} may throw at any point.
     */
    static <T> CrafterCompressionCraft.Output store(Supplier<T[]> contents, Predicate<T> isResult,
                                                    ToIntFunction<T> amount, BooleanSupplier hasRoom, Runnable add) {
        return new CrafterCompressionCraft.Output() {
            @Override
            public boolean hasRoom() {
                return hasRoom.getAsBoolean();
            }

            @Override
            public int count() {
                int count = 0;
                for (T item : contents.get()) {
                    if (item != null && isResult.test(item)) {
                        count = Math.addExact(count, amount.applyAsInt(item));
                    }
                }
                return count;
            }

            @Override
            public void put() {
                add.run();
            }
        };
    }

    /** One result dropped as an item, as vanilla does with no container in front. */
    static CrafterCompressionCraft.Output drop(Location location, ItemStack result) {
        return drop(() -> location.getWorld().dropItem(location, result.clone()));
    }

    /**
     * It arrived only if the spawned item entity is in the world afterwards: a plugin that cancelled
     * the spawn leaves an invalid entity (nothing arrived), and a spawn that threw leaves it unknown.
     */
    static CrafterCompressionCraft.Output drop(Supplier<Item> spawn) {
        return new CrafterCompressionCraft.Output() {
            private boolean tried;
            private Item dropped;

            @Override
            public boolean hasRoom() {
                return true;
            }

            @Override
            public int count() {
                if (!tried) {
                    return 0;
                }
                if (dropped == null) {
                    throw new IllegalStateException("The drop failed; whether the item was spawned is unknown");
                }
                return dropped.isValid() ? 1 : 0;
            }

            @Override
            public void put() {
                if (tried) {
                    throw new IllegalStateException("One craft drops one item");
                }
                tried = true;
                dropped = spawn.get();
            }
        };
    }
}
