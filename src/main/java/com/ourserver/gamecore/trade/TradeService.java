package com.ourserver.gamecore.trade;

import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.PaidWork;
import com.ourserver.gamecore.economy.Reason;
import com.ourserver.gamecore.economy.TransactionId;
import com.ourserver.gamecore.economy.WalletService;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * The player market ({@code /ah}) without a server: listings, purchases, cancellations, expiry and
 * collecting items. Items are opaque bytes here; the command turns them into item stacks.
 *
 * <p>A purchase is one database transaction: the listing turns {@code bought}, the buyer pays, the
 * seller receives the price less the fee, and the fee leaves the economy. Two buyers can never both
 * get the same listing. Bought and returned items wait in the database until their owner collects
 * them, so nothing is lost if a player is offline or their inventory is full.
 */
public final class TradeService {

    public static final Reason PURCHASE = Reason.of("trade.purchase");
    public static final Reason FEE = Reason.of("trade.fee");

    private static final String COLUMNS = "listing_id, seller_uuid, item, item_name, amount, price_minor, listed_at,"
            + " expires_at, state, buyer_uuid";

    private final DatabaseManager database;
    private final WalletService wallets;
    private final TradeSettings settings;
    private final Clock clock;

    public TradeService(DatabaseManager database, WalletService wallets, TradeSettings settings, Clock clock) {
        this.database = Objects.requireNonNull(database, "database");
        this.wallets = Objects.requireNonNull(wallets, "wallets");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public TradeSettings settings() {
        return settings;
    }

    /** One listing. {@code item} is the stack's serialized bytes. */
    public record Listing(long id, UUID seller, byte[] item, String itemName, int amount, Money price, long listedAt,
                          long expiresAt, String state, UUID buyer) {
        public Listing {
            Objects.requireNonNull(seller, "seller");
            Objects.requireNonNull(item, "item");
            Objects.requireNonNull(itemName, "itemName");
            Objects.requireNonNull(price, "price");
            Objects.requireNonNull(state, "state");
        }
    }

    /** The outcome of {@link #list}. */
    public sealed interface ListResult permits ListResult.Listed, ListResult.TooMany {
        record Listed(long id) implements ListResult {
        }

        record TooMany(int max) implements ListResult {
        }
    }

    /** The outcome of {@link #buy}. */
    public sealed interface BuyResult permits BuyResult.Bought, BuyResult.Gone, BuyResult.OwnListing,
            BuyResult.NotEnoughMoney, BuyResult.Refused {
        record Bought(Listing listing, Money sellerGot) implements BuyResult {
        }

        /** Sold to someone else, cancelled or expired. */
        record Gone() implements BuyResult {
        }

        record OwnListing() implements BuyResult {
        }

        record NotEnoughMoney(Money price) implements BuyResult {
        }

        record Refused(String detail) implements BuyResult {
        }
    }

    /** A page of active listings, newest first, and how many there are in all. */
    public record Page(List<Listing> listings, int total) {
    }

    /** What the server keeps of a sale at {@code price}: the fee percentage, rounded down. */
    public static Money fee(Money price, int percent) {
        return Money.ofMinor(Math.multiplyExact(price.minor(), percent) / 100);
    }

    /** Puts an item up for sale. The caller has already taken it from the seller. */
    public CompletableFuture<ListResult> list(UUID seller, byte[] item, String itemName, int amount, Money price) {
        Objects.requireNonNull(seller, "seller");
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(itemName, "itemName");
        Objects.requireNonNull(price, "price");
        long now = clock.millis();
        long expires = now + settings.listingDuration().toMillis();
        String name = itemName.length() > 128 ? itemName.substring(0, 128) : itemName;
        return database.inTransaction(connection -> {
            int active = count(connection, "SELECT COUNT(*) FROM market_listings WHERE seller_uuid = ? AND state = 'active'",
                    seller.toString());
            if (active >= settings.maxListings()) {
                return new ListResult.TooMany(settings.maxListings());
            }
            try (PreparedStatement insert = connection.prepareStatement("INSERT INTO market_listings (seller_uuid, item,"
                    + " item_name, amount, price_minor, listed_at, expires_at) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                insert.setString(1, seller.toString());
                insert.setBytes(2, item);
                insert.setString(3, name.isEmpty() ? "item" : name);
                insert.setInt(4, amount);
                insert.setLong(5, price.minor());
                insert.setLong(6, now);
                insert.setLong(7, expires);
                insert.executeUpdate();
            }
            try (PreparedStatement last = connection.prepareStatement("SELECT last_insert_rowid()");
                 ResultSet key = last.executeQuery()) {
                key.next();
                return new ListResult.Listed(key.getLong(1));
            }
        });
    }

    /** Active listings, newest first: page {@code page} of {@code size}. */
    public CompletableFuture<Page> page(int page, int size) {
        long now = clock.millis();
        return database.submit(connection -> {
            List<Listing> listings = query(connection, "SELECT " + COLUMNS + " FROM market_listings WHERE state = 'active'"
                    + " AND expires_at > ? ORDER BY listed_at DESC, listing_id DESC LIMIT ? OFFSET ?",
                    now, size, (long) page * size);
            int total = count(connection, "SELECT COUNT(*) FROM market_listings WHERE state = 'active' AND expires_at > ?", now);
            return new Page(listings, total);
        });
    }

    /** A seller's active listings, newest first. */
    public CompletableFuture<List<Listing>> activeOf(UUID seller) {
        return database.submit(connection -> query(connection, "SELECT " + COLUMNS + " FROM market_listings"
                + " WHERE seller_uuid = ? AND state = 'active' ORDER BY listed_at DESC", seller.toString()));
    }

    /** Buys a listing for {@code buyer}; the item then waits for them to collect it. */
    public CompletableFuture<BuyResult> buy(UUID buyer, long listingId) {
        Objects.requireNonNull(buyer, "buyer");
        long now = clock.millis();
        // Off the database thread before paying: payWith submits its own transaction.
        return database.submit(connection -> find(connection, listingId)).thenComposeAsync(found -> {
            if (found == null || !found.state().equals("active") || found.expiresAt() <= now) {
                return CompletableFuture.completedFuture(new BuyResult.Gone());
            }
            if (found.seller().equals(buyer)) {
                return CompletableFuture.completedFuture(new BuyResult.OwnListing());
            }
            Money fee = fee(found.price(), settings.feePercent());
            return wallets.payWith(TransactionId.of("trade:" + listingId), buyer, found.seller(), found.price(), fee,
                    PURCHASE, FEE, connection -> {
                        try (PreparedStatement update = connection.prepareStatement("UPDATE market_listings"
                                + " SET state = 'bought', buyer_uuid = ?, closed_at = ? WHERE listing_id = ?"
                                + " AND state = 'active' AND expires_at > ? AND price_minor = ? AND seller_uuid = ?")) {
                            update.setString(1, buyer.toString());
                            update.setLong(2, now);
                            update.setLong(3, listingId);
                            update.setLong(4, now);
                            update.setLong(5, found.price().minor());
                            update.setString(6, found.seller().toString());
                            if (update.executeUpdate() != 1) {
                                throw new ListingGone();
                            }
                        }
                        return found;
                    }).handle((paid, failure) -> {
                        if (failure != null) {
                            Throwable cause = failure instanceof CompletionException && failure.getCause() != null
                                    ? failure.getCause() : failure;
                            if (cause instanceof ListingGone) {
                                return new BuyResult.Gone();
                            }
                            throw new CompletionException(cause);
                        }
                        return switch (paid) {
                            case PaidWork.Paid<Listing> done -> new BuyResult.Bought(done.value(), found.price().minus(fee));
                            case PaidWork.Refused<Listing> refused -> switch (refused.rejection().reason()) {
                                case INSUFFICIENT_FUNDS -> new BuyResult.NotEnoughMoney(found.price());
                                case TRANSACTION_ID_CONFLICT -> new BuyResult.Gone();
                                default -> new BuyResult.Refused(refused.rejection().reason() + ": "
                                        + refused.rejection().detail());
                            };
                        };
                    });
        });
    }

    /** Takes a seller's own active listing off the market; the item then waits for them to collect it. */
    public CompletableFuture<Boolean> cancel(UUID seller, long listingId) {
        long now = clock.millis();
        return database.submit(connection -> {
            try (PreparedStatement update = connection.prepareStatement("UPDATE market_listings SET state = 'returned',"
                    + " closed_at = ? WHERE listing_id = ? AND seller_uuid = ? AND state = 'active'")) {
                update.setLong(1, now);
                update.setLong(2, listingId);
                update.setString(3, seller.toString());
                return update.executeUpdate() == 1;
            }
        });
    }

    /**
     * Everything waiting for {@code player}: items they bought and their own returned listings. They are
     * marked collected in the same transaction, so each item is handed out once.
     */
    public CompletableFuture<List<Listing>> collect(UUID player) {
        long now = clock.millis();
        String id = player.toString();
        return database.inTransaction(connection -> {
            List<Listing> waiting = query(connection, "SELECT " + COLUMNS + " FROM market_listings WHERE (state = 'bought'"
                    + " AND buyer_uuid = ?) OR (state = 'returned' AND seller_uuid = ?) ORDER BY listing_id", id, id);
            try (PreparedStatement update = connection.prepareStatement("UPDATE market_listings SET state = 'collected',"
                    + " closed_at = ? WHERE listing_id = ?")) {
                for (Listing listing : waiting) {
                    update.setLong(1, now);
                    update.setLong(2, listing.id());
                    update.addBatch();
                }
                update.executeBatch();
            }
            return waiting;
        });
    }

    /** How many items wait for {@code player} to collect. */
    public CompletableFuture<Integer> waiting(UUID player) {
        String id = player.toString();
        return database.submit(connection -> count(connection, "SELECT COUNT(*) FROM market_listings WHERE (state = 'bought'"
                + " AND buyer_uuid = ?) OR (state = 'returned' AND seller_uuid = ?)", id, id));
    }

    /** Returns every listing whose time is up to its seller; the sellers, once each. */
    public CompletableFuture<List<UUID>> expire() {
        long now = clock.millis();
        return database.inTransaction(connection -> {
            List<UUID> sellers = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement("SELECT DISTINCT seller_uuid FROM market_listings"
                    + " WHERE state = 'active' AND expires_at <= ?")) {
                select.setLong(1, now);
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        sellers.add(UUID.fromString(rows.getString(1)));
                    }
                }
            }
            try (PreparedStatement update = connection.prepareStatement("UPDATE market_listings SET state = 'returned',"
                    + " closed_at = ? WHERE state = 'active' AND expires_at <= ?")) {
                update.setLong(1, now);
                update.setLong(2, now);
                update.executeUpdate();
            }
            return sellers;
        });
    }

    private static Listing find(Connection connection, long listingId) throws SQLException {
        List<Listing> found = query(connection, "SELECT " + COLUMNS + " FROM market_listings WHERE listing_id = ?", listingId);
        return found.isEmpty() ? null : found.getFirst();
    }

    private static List<Listing> query(Connection connection, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, parameters);
            try (ResultSet rows = statement.executeQuery()) {
                List<Listing> listings = new ArrayList<>();
                while (rows.next()) {
                    String buyer = rows.getString(10);
                    listings.add(new Listing(rows.getLong(1), UUID.fromString(rows.getString(2)), rows.getBytes(3),
                            rows.getString(4), rows.getInt(5), Money.ofMinor(rows.getLong(6)), rows.getLong(7),
                            rows.getLong(8), rows.getString(9), buyer == null ? null : UUID.fromString(buyer)));
                }
                return listings;
            }
        }
    }

    private static int count(Connection connection, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, parameters);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getInt(1) : 0;
            }
        }
    }

    private static void bind(PreparedStatement statement, Object... parameters) throws SQLException {
        for (int i = 0; i < parameters.length; i++) {
            Object value = parameters[i];
            if (value instanceof Long number) {
                statement.setLong(i + 1, number);
            } else if (value instanceof Integer number) {
                statement.setInt(i + 1, number);
            } else {
                statement.setString(i + 1, String.valueOf(value));
            }
        }
    }

    // The listing was bought, cancelled or expired between reading it and paying; rolls the payment back.
    private static final class ListingGone extends RuntimeException {
        ListingGone() {
            super("listing gone", null, false, false);
        }
    }
}
