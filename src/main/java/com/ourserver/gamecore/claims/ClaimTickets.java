package com.ourserver.gamecore.claims;

import org.bukkit.entity.Player;

/**
 * The items a player needs to claim new land: their own Starter Claim Voucher (the free claim) or a
 * Claim Paper. Renewing needs neither. Main thread only.
 */
interface ClaimTickets {

    /** No items needed: every claim is allowed. For tests and tools without custom items. */
    ClaimTickets NONE = new ClaimTickets() {
        @Override
        public boolean hasStarterVoucher(Player player) {
            return true;
        }

        @Override
        public boolean hasPaper(Player player) {
            return true;
        }

        @Override
        public boolean takePaper(Player player) {
            return true;
        }

        @Override
        public void returnPaper(Player player) {
        }

        @Override
        public void buyPaper(Player player, boolean confirm) {
        }
    };

    boolean hasStarterVoucher(Player player);

    boolean hasPaper(Player player);

    /** Removes one Claim Paper from the player's inventory; false if they have none. */
    boolean takePaper(Player player);

    /** Gives back one Claim Paper taken for a claim that was refused. */
    void returnPaper(Player player);

    /** {@code /claim paper}: shows the price, or with {@code confirm} charges it and gives one paper. */
    void buyPaper(Player player, boolean confirm);
}
