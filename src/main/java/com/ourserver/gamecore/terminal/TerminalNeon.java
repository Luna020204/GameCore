package com.ourserver.gamecore.terminal;

import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.Predicate;

/**
 * What a terminal's neon screen says. No Paper calls; the inputs come from the terminal itself
 * ({@link TerminalNeonStatus}) and from the sell cycle's committed sales.
 *
 * <p>Priority: a sale paid in the last {@link #SOLD_TICKS} ticks, then a sale that can run, then stock the
 * server does not buy, then an empty terminal. A terminal with sellable stock that cannot sell now (owner
 * offline, paused, claim gone, sales stopped) is {@link State#BLOCKED}: it shows the idle screen, never
 * the working one.
 */
final class TerminalNeon {

    /** How long SOLD! stays up after a paid sale: two seconds. */
    static final long SOLD_TICKS = 40;

    private TerminalNeon() {
    }

    /** A screen the resource pack can draw, with its {@code custom_model_data} key and colour. */
    enum Display {
        SELL("slabbyte:sell_terminal_mk1_neon", "SELL", 0x66F5C5),
        WORK("slabbyte:sell_terminal_mk1_neon_work", "WORK", 0x59DFFF),
        SOLD("slabbyte:sell_terminal_mk1_neon_sold", "SOLD!", 0xFF4545),
        NO_PRICE("slabbyte:sell_terminal_mk1_neon_no_price", "NO $", 0xFFBF69);

        private final String modelKey;
        private final String text;
        private final int rgb;

        Display(String modelKey, String text, int rgb) {
            this.modelKey = modelKey;
            this.text = text;
            this.rgb = rgb;
        }

        String modelKey() {
            return modelKey;
        }

        String text() {
            return text;
        }

        int rgb() {
            return rgb;
        }
    }

    /** What the terminal is doing. BLOCKED is not a screen of its own: it shows {@link Display#SELL}. */
    enum State {
        IDLE(Display.SELL),
        PROCESSING(Display.WORK),
        SOLD(Display.SOLD),
        UNSELLABLE(Display.NO_PRICE),
        BLOCKED(Display.SELL);

        private final Display display;

        State(Display display) {
            this.display = display;
        }

        Display display() {
            return display;
        }
    }

    /** What is in the 27 slots. */
    enum Stock { EMPTY, SELLABLE, UNSELLABLE }

    /**
     * A terminal as it is now.
     *
     * @param stock        its slots
     * @param canSell      whether the sell cycle would sell now: sales on, owner online, not paused, claim valid
     * @param saleReserved a sale is reserved and waiting for the ledger
     */
    record Status(Stock stock, boolean canSell, boolean saleReserved) {
        Status {
            Objects.requireNonNull(stock, "stock");
        }

        static final Status EMPTY = new Status(Stock.EMPTY, false, false);
    }

    static State state(boolean soldRecently, Status status) {
        if (soldRecently) {
            return State.SOLD;
        }
        if (status.saleReserved()) {
            return State.PROCESSING;
        }
        return switch (status.stock()) {
            case SELLABLE -> status.canSell() ? State.PROCESSING : State.BLOCKED;
            case UNSELLABLE -> State.UNSELLABLE;
            case EMPTY -> State.IDLE;
        };
    }

    /** Sellable if any item is (mixed stock counts as sellable), unsellable if all are not, empty if none. */
    static <T> Stock stock(Iterable<T> items, Predicate<T> sellable) {
        boolean any = false;
        for (T item : items) {
            if (item == null) {
                continue;
            }
            if (sellable.test(item)) {
                return Stock.SELLABLE;
            }
            any = true;
        }
        return any ? Stock.UNSELLABLE : Stock.EMPTY;
    }

    /**
     * Whether a finished sale shows SOLD!: the ledger paid more than nothing and the barrel was saved
     * without the sold stock. A rejected or failed sale has no amount.
     */
    static boolean announcesSale(boolean barrelSaved, OptionalLong paidMinor) {
        return barrelSaved && paidMinor.isPresent() && paidMinor.getAsLong() > 0;
    }
}
