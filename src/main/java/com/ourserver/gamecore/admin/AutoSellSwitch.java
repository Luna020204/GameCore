package com.ourserver.gamecore.admin;

/**
 * The emergency auto-sell stop (GDD 6.2 "긴급 자동매입 중단 토글"). While it is on, Auto-Sell
 * Terminals start no new sales; a sale already reserved still finishes, so no stock is left
 * locked. Manual {@code /sell} is not affected.
 *
 * <p>Set from the main thread by {@code /gcadmin autosell}; read by the sell cycle on the main
 * thread. The persisted state is the latest stop or resume event in {@link AdminAudit}.
 */
public final class AutoSellSwitch {

    private volatile boolean stopped;

    public AutoSellSwitch(boolean stopped) {
        this.stopped = stopped;
    }

    /** Whether terminals may start new sales. */
    public boolean allowsNewSales() {
        return !stopped;
    }

    public boolean stopped() {
        return stopped;
    }

    public void set(boolean stopped) {
        this.stopped = stopped;
    }
}
