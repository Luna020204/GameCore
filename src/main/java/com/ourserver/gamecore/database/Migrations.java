package com.ourserver.gamecore.database;

import java.util.List;

/**
 * The schema migrations GameCore applies at startup, in version order.
 *
 * <p>Append new migrations to the end with the next version number. Never change or remove
 * one that has been released.
 */
public final class Migrations {

    private static final String HEX = "[0-9a-f]";

    // A UUID in the form UUID.toString() writes: 8-4-4-4-12 lowercase hex digits. GLOB is
    // case-sensitive and matches the whole value, so this also fixes the length at 36.
    // Any UUID version and variant is accepted.
    private static final String UUID_PATTERN = HEX.repeat(8) + "-" + HEX.repeat(4) + "-" + HEX.repeat(4)
            + "-" + HEX.repeat(4) + "-" + HEX.repeat(12);

    /** GC-003 (MS-10): player accounts keyed by UUID. */
    static final Migration V1_PLAYERS = Migration.ofStatements(1, "Create players table",
            "CREATE TABLE players ("
                    + " player_uuid TEXT NOT NULL PRIMARY KEY,"
                    + " last_known_name TEXT NOT NULL,"
                    + " first_seen_at INTEGER NOT NULL,"
                    + " last_seen_at INTEGER NOT NULL,"
                    + " CHECK (typeof(player_uuid) = 'text' AND player_uuid GLOB '" + UUID_PATTERN + "'),"
                    + " CHECK (typeof(last_known_name) = 'text'"
                    + " AND length(last_known_name) BETWEEN 1 AND 64 AND trim(last_known_name) <> ''),"
                    + " CHECK (typeof(first_seen_at) = 'integer' AND typeof(last_seen_at) = 'integer'),"
                    + " CHECK (last_seen_at >= first_seen_at)"
                    + ")");

    // Largest amount or balance in minor units. It must equal economy.Money.MAX_MINOR; this package
    // cannot depend on economy, so a test in economy checks the two stay equal.
    static final long MAX_MINOR = 1_000_000_000_000_000L;

    private static final String RAISE_IMMUTABLE = " BEGIN SELECT RAISE(ABORT, 'ledger entries are immutable'); END";
    private static final String RAISE_TYPES_IMMUTABLE =
            " BEGIN SELECT RAISE(ABORT, 'ledger entry types are immutable'); END";

    /**
     * GC-201 (MS-12): wallets and the append-only ledger, in one migration so both appear together.
     *
     * <p>Which sides an entry type has is data in {@code ledger_entry_types}, checked by a trigger,
     * so a later migration can add a type with one INSERT instead of rebuilding a table. Types,
     * like ledger entries, can never be changed or deleted, so the meaning of stored entries never
     * changes.
     */
    static final Migration V2_WALLETS_AND_LEDGER = Migration.ofStatements(2, "Create wallets and ledger",
            "CREATE TABLE ledger_entry_types ("
                    + " type TEXT NOT NULL PRIMARY KEY,"
                    + " has_from INTEGER NOT NULL,"
                    + " has_to INTEGER NOT NULL,"
                    + " CHECK (typeof(type) = 'text' AND length(type) BETWEEN 1 AND 32 AND type NOT GLOB '*[^A-Z_]*'),"
                    + " CHECK (has_from IN (0, 1) AND has_to IN (0, 1) AND (has_from = 1 OR has_to = 1))"
                    + ")",
            "INSERT INTO ledger_entry_types (type, has_from, has_to) VALUES ('MINT', 0, 1), ('SINK', 1, 0), ('TRANSFER', 1, 1)",
            "CREATE TRIGGER ledger_entry_types_no_update BEFORE UPDATE ON ledger_entry_types" + RAISE_TYPES_IMMUTABLE,
            "CREATE TRIGGER ledger_entry_types_no_delete BEFORE DELETE ON ledger_entry_types" + RAISE_TYPES_IMMUTABLE,
            "CREATE TABLE wallets ("
                    + " player_uuid TEXT NOT NULL PRIMARY KEY REFERENCES players(player_uuid),"
                    + " balance_minor INTEGER NOT NULL,"
                    + " created_at INTEGER NOT NULL,"
                    + " updated_at INTEGER NOT NULL,"
                    + " CHECK (typeof(player_uuid) = 'text' AND player_uuid GLOB '" + UUID_PATTERN + "'),"
                    + " CHECK (typeof(balance_minor) = 'integer' AND balance_minor BETWEEN 0 AND " + MAX_MINOR + "),"
                    + " CHECK (typeof(created_at) = 'integer' AND typeof(updated_at) = 'integer'"
                    + " AND updated_at >= created_at)"
                    + ")",
            "CREATE TABLE ledger_entries ("
                    + " entry_id INTEGER PRIMARY KEY,"
                    + " transaction_id TEXT NOT NULL UNIQUE,"
                    + " type TEXT NOT NULL REFERENCES ledger_entry_types(type),"
                    + " from_uuid TEXT REFERENCES wallets(player_uuid),"
                    + " to_uuid TEXT REFERENCES wallets(player_uuid),"
                    + " amount_minor INTEGER NOT NULL,"
                    + " reason TEXT NOT NULL,"
                    + " from_balance_after INTEGER,"
                    + " to_balance_after INTEGER,"
                    + " created_at INTEGER NOT NULL,"
                    + " CHECK (typeof(amount_minor) = 'integer' AND amount_minor BETWEEN 1 AND " + MAX_MINOR + "),"
                    + " CHECK (from_uuid IS NOT NULL OR to_uuid IS NOT NULL),"
                    + " CHECK (from_uuid IS NULL OR to_uuid IS NULL OR from_uuid <> to_uuid),"
                    + " CHECK ((from_uuid IS NULL) = (from_balance_after IS NULL)),"
                    + " CHECK ((to_uuid IS NULL) = (to_balance_after IS NULL)),"
                    + " CHECK (from_balance_after IS NULL OR (typeof(from_balance_after) = 'integer'"
                    + " AND from_balance_after BETWEEN 0 AND " + MAX_MINOR + ")),"
                    + " CHECK (to_balance_after IS NULL OR (typeof(to_balance_after) = 'integer'"
                    + " AND to_balance_after BETWEEN 0 AND " + MAX_MINOR + ")),"
                    + " CHECK (typeof(transaction_id) = 'text' AND length(transaction_id) BETWEEN 1 AND 64),"
                    + " CHECK (typeof(reason) = 'text' AND length(reason) BETWEEN 1 AND 64),"
                    + " CHECK (typeof(created_at) = 'integer')"
                    + ")",
            "CREATE INDEX ledger_entries_from ON ledger_entries(from_uuid)",
            "CREATE INDEX ledger_entries_to ON ledger_entries(to_uuid)",
            "CREATE TRIGGER ledger_entries_shape BEFORE INSERT ON ledger_entries"
                    + " WHEN NOT EXISTS (SELECT 1 FROM ledger_entry_types t WHERE t.type = NEW.type"
                    + " AND t.has_from = (NEW.from_uuid IS NOT NULL) AND t.has_to = (NEW.to_uuid IS NOT NULL))"
                    + " BEGIN SELECT RAISE(ABORT, 'ledger entry does not match its type'); END",
            "CREATE TRIGGER ledger_entries_no_update BEFORE UPDATE ON ledger_entries" + RAISE_IMMUTABLE,
            "CREATE TRIGGER ledger_entries_no_delete BEFORE DELETE ON ledger_entries" + RAISE_IMMUTABLE);

    // Largest raw quantity one sale may record. It must equal economy.MarketSale.MAX_RAW_QUANTITY;
    // SqliteMarketSupplyRepositoryTest stores that value and checks one more is refused. Far above any real sale, and small enough that
    // summing millions of rows stays inside a long.
    static final long MAX_RAW_QUANTITY = 1_000_000_000_000L;

    /**
     * GC-202 (MS-70): completed server purchases, for the price input V (raw items the server
     * bought per resource in the last 24 hours).
     *
     * <p>Each row is one resource of one sale and names the sale's ledger entry, so supply can only
     * be recorded for a sale that was paid, in the same transaction. A sale of several resources
     * has one row per resource. Rows are never updated; deleting rows older than the window is
     * allowed for later cleanup.
     */
    static final Migration V3_MARKET_SALES = Migration.ofStatements(3, "Create market sales",
            "CREATE TABLE market_sales ("
                    + " sale_id INTEGER PRIMARY KEY,"
                    + " transaction_id TEXT NOT NULL REFERENCES ledger_entries(transaction_id),"
                    + " resource TEXT NOT NULL,"
                    + " raw_quantity INTEGER NOT NULL,"
                    + " sold_at INTEGER NOT NULL,"
                    + " UNIQUE (transaction_id, resource),"
                    + " CHECK (typeof(resource) = 'text' AND length(resource) BETWEEN 1 AND 32"
                    + " AND resource NOT GLOB '*[^a-z_]*'),"
                    + " CHECK (typeof(raw_quantity) = 'integer' AND raw_quantity BETWEEN 1 AND " + MAX_RAW_QUANTITY + "),"
                    + " CHECK (typeof(sold_at) = 'integer' AND sold_at >= 0)"
                    + ")",
            "CREATE INDEX market_sales_resource_time ON market_sales(resource, sold_at)",
            "CREATE TRIGGER market_sales_no_update BEFORE UPDATE ON market_sales"
                    + " BEGIN SELECT RAISE(ABORT, 'market sales are immutable'); END");

    // Must equal claims.ClaimArea.MAX_COORDINATE; ClaimsMigrationTest checks both.
    static final int MAX_CLAIM_COORDINATE = 30_000_000;

    /**
     * GC-101 (MS-73): claims, rectangles on the XZ plane of one world covering the full height, with
     * UTC creation and expiry times. Expired claims are kept: the 30-minute lockout after an expiry
     * (GC-106) needs their footprint.
     */
    static final Migration V4_CLAIMS = Migration.ofStatements(4, "Create claims",
            "CREATE TABLE claims ("
                    + " claim_id TEXT NOT NULL PRIMARY KEY,"
                    + " owner_uuid TEXT NOT NULL REFERENCES players(player_uuid),"
                    + " world_uuid TEXT NOT NULL,"
                    + " min_x INTEGER NOT NULL,"
                    + " min_z INTEGER NOT NULL,"
                    + " max_x INTEGER NOT NULL,"
                    + " max_z INTEGER NOT NULL,"
                    + " created_at INTEGER NOT NULL,"
                    + " expires_at INTEGER NOT NULL,"
                    + " CHECK (typeof(claim_id) = 'text' AND claim_id GLOB '" + UUID_PATTERN + "'),"
                    + " CHECK (typeof(owner_uuid) = 'text' AND owner_uuid GLOB '" + UUID_PATTERN + "'),"
                    + " CHECK (typeof(world_uuid) = 'text' AND world_uuid GLOB '" + UUID_PATTERN + "'),"
                    + " CHECK (typeof(min_x) = 'integer' AND typeof(min_z) = 'integer'"
                    + " AND typeof(max_x) = 'integer' AND typeof(max_z) = 'integer'),"
                    + " CHECK (min_x <= max_x AND min_z <= max_z),"
                    + " CHECK (min_x >= -" + MAX_CLAIM_COORDINATE + " AND max_x <= " + MAX_CLAIM_COORDINATE
                    + " AND min_z >= -" + MAX_CLAIM_COORDINATE + " AND max_z <= " + MAX_CLAIM_COORDINATE + "),"
                    + " CHECK (typeof(created_at) = 'integer' AND typeof(expires_at) = 'integer'"
                    + " AND created_at >= 0 AND expires_at > created_at)"
                    + ")",
            "CREATE INDEX claims_world_x ON claims(world_uuid, min_x, max_x)",
            "CREATE INDEX claims_owner ON claims(owner_uuid)");

    /**
     * GC-103 (MS-75): the Managers and Members an owner adds to a claim. The owner is the claim's
     * owner and is never stored here. Removing a member deletes the row.
     */
    static final Migration V5_CLAIM_MEMBERS = Migration.ofStatements(5, "Create claim members",
            "CREATE TABLE claim_members ("
                    + " claim_id TEXT NOT NULL REFERENCES claims(claim_id),"
                    + " player_uuid TEXT NOT NULL REFERENCES players(player_uuid),"
                    + " role TEXT NOT NULL,"
                    + " added_at INTEGER NOT NULL,"
                    + " PRIMARY KEY (claim_id, player_uuid),"
                    + " CHECK (role IN ('manager', 'member')),"
                    + " CHECK (typeof(added_at) = 'integer' AND added_at >= 0)"
                    + ")",
            "CREATE INDEX claim_members_player ON claim_members(player_uuid)");

    /**
     * GC-105 (MS-77): the free starter claim voucher, used at most once per account. The primary key
     * on the player makes a second use impossible even if two requests race.
     */
    static final Migration V6_STARTER_VOUCHERS = Migration.ofStatements(6, "Create starter claim vouchers",
            "CREATE TABLE starter_vouchers ("
                    + " player_uuid TEXT NOT NULL PRIMARY KEY REFERENCES players(player_uuid),"
                    + " claim_id TEXT NOT NULL REFERENCES claims(claim_id),"
                    + " used_at INTEGER NOT NULL,"
                    + " CHECK (typeof(used_at) = 'integer' AND used_at >= 0)"
                    + ")");

    /**
     * GDD 6.2 admin tools: an append-only log of admin actions (test grants, wallet resets, the
     * emergency auto-sell stop), kept apart from player economy activity. The actor is null for the
     * console. The emergency stop's current state is its latest event, so it survives restarts.
     */
    static final Migration V7_ADMIN_EVENTS = Migration.ofStatements(7, "Create admin events",
            "CREATE TABLE admin_events ("
                    + " event_id INTEGER PRIMARY KEY,"
                    + " actor_uuid TEXT,"
                    + " action TEXT NOT NULL,"
                    + " detail TEXT NOT NULL,"
                    + " created_at INTEGER NOT NULL,"
                    + " CHECK (actor_uuid IS NULL OR (typeof(actor_uuid) = 'text' AND actor_uuid GLOB '" + UUID_PATTERN + "')),"
                    + " CHECK (typeof(action) = 'text' AND length(action) BETWEEN 1 AND 64"
                    + " AND action NOT GLOB '*[^a-z0-9_.]*'),"
                    + " CHECK (typeof(detail) = 'text' AND length(detail) <= 1000),"
                    + " CHECK (typeof(created_at) = 'integer' AND created_at >= 0)"
                    + ")",
            "CREATE INDEX admin_events_action ON admin_events(action, event_id)",
            "CREATE TRIGGER admin_events_no_update BEFORE UPDATE ON admin_events"
                    + " BEGIN SELECT RAISE(ABORT, 'admin events are immutable'); END",
            "CREATE TRIGGER admin_events_no_delete BEFORE DELETE ON admin_events"
                    + " BEGIN SELECT RAISE(ABORT, 'admin events are immutable'); END");

    /**
     * GDD 9.5 playtest metrics: the first time each player reached a milestone that no other table
     * records (crafting a Condensed Bone Meal or an Auto-Sell Terminal, placing a terminal). The
     * primary key keeps only the first time.
     */
    static final Migration V8_PLAYTEST_MILESTONES = Migration.ofStatements(8, "Create playtest milestones",
            "CREATE TABLE playtest_milestones ("
                    + " player_uuid TEXT NOT NULL REFERENCES players(player_uuid),"
                    + " milestone TEXT NOT NULL,"
                    + " reached_at INTEGER NOT NULL,"
                    + " PRIMARY KEY (player_uuid, milestone),"
                    + " CHECK (typeof(milestone) = 'text' AND length(milestone) BETWEEN 1 AND 64"
                    + " AND milestone NOT GLOB '*[^a-z0-9_]*'),"
                    + " CHECK (typeof(reached_at) = 'integer' AND reached_at >= 0)"
                    + ")");

    /**
     * GDD 7.2 beta minimum DB {@code market_price_history}: the server's buy price per resource,
     * sampled every few minutes, with the supply V behind it. Lets admins see how far prices fell
     * (GDD 9.5) and lets the board show "-" until it has watched a full day (GDD 3.4). The price is
     * exact decimal text in minor units, like the price function returns it. Old rows may be deleted.
     */
    static final Migration V9_MARKET_PRICE_HISTORY = Migration.ofStatements(9, "Create market price history",
            "CREATE TABLE market_price_history ("
                    + " resource TEXT NOT NULL,"
                    + " recorded_at INTEGER NOT NULL,"
                    + " price_minor TEXT NOT NULL,"
                    + " volume INTEGER NOT NULL,"
                    + " PRIMARY KEY (resource, recorded_at),"
                    + " CHECK (typeof(resource) = 'text' AND length(resource) BETWEEN 1 AND 32"
                    + " AND resource NOT GLOB '*[^a-z_]*'),"
                    + " CHECK (typeof(recorded_at) = 'integer' AND recorded_at >= 0),"
                    + " CHECK (typeof(price_minor) = 'text' AND length(price_minor) BETWEEN 1 AND 64),"
                    + " CHECK (typeof(volume) = 'integer' AND volume >= 0)"
                    + ")");

    /**
     * MS-107: per-player settings kept across logins. A player without a row has every default.
     * {@code claim_borders} is 1 when {@code /claim border on} shows nearby claim edges all the time.
     */
    static final Migration V10_PLAYER_SETTINGS = Migration.ofStatements(10, "Create player settings",
            "CREATE TABLE player_settings ("
                    + " player_uuid TEXT NOT NULL PRIMARY KEY REFERENCES players(player_uuid),"
                    + " claim_borders INTEGER NOT NULL DEFAULT 0,"
                    + " updated_at INTEGER NOT NULL,"
                    + " CHECK (typeof(claim_borders) = 'integer' AND claim_borders IN (0, 1)),"
                    + " CHECK (typeof(updated_at) = 'integer' AND updated_at >= 0)"
                    + ")");

    /**
     * The player market ({@code /ah}): one row per listing. {@code item} is the stack as Paper's
     * serialized bytes. A listing is {@code active} until it is bought ({@code bought}, waiting for the
     * buyer to collect it), cancelled or expired ({@code returned}, waiting for the seller), and then
     * {@code collected}.
     */
    static final Migration V11_PLAYER_MARKET = Migration.ofStatements(11, "Create player market listings",
            "CREATE TABLE market_listings ("
                    + " listing_id INTEGER PRIMARY KEY,"
                    + " seller_uuid TEXT NOT NULL REFERENCES players(player_uuid),"
                    + " item BLOB NOT NULL,"
                    + " item_name TEXT NOT NULL,"
                    + " amount INTEGER NOT NULL,"
                    + " price_minor INTEGER NOT NULL,"
                    + " listed_at INTEGER NOT NULL,"
                    + " expires_at INTEGER NOT NULL,"
                    + " state TEXT NOT NULL DEFAULT 'active',"
                    + " buyer_uuid TEXT REFERENCES players(player_uuid),"
                    + " closed_at INTEGER,"
                    + " CHECK (typeof(item) = 'blob' AND length(item) BETWEEN 1 AND 65536),"
                    + " CHECK (typeof(item_name) = 'text' AND length(item_name) BETWEEN 1 AND 128),"
                    + " CHECK (typeof(amount) = 'integer' AND amount BETWEEN 1 AND 99),"
                    + " CHECK (typeof(price_minor) = 'integer' AND price_minor BETWEEN 1 AND 10000000000),"
                    + " CHECK (typeof(listed_at) = 'integer' AND listed_at >= 0),"
                    + " CHECK (typeof(expires_at) = 'integer' AND expires_at > listed_at),"
                    + " CHECK (state IN ('active', 'bought', 'returned', 'collected')),"
                    + " CHECK (state <> 'bought' OR buyer_uuid IS NOT NULL)"
                    + ")",
            "CREATE INDEX market_listings_active ON market_listings(state, listed_at)",
            "CREATE INDEX market_listings_seller ON market_listings(seller_uuid, state)",
            "CREATE INDEX market_listings_buyer ON market_listings(buyer_uuid, state)");

    private Migrations() {
    }

    public static List<Migration> all() {
        return List.of(V1_PLAYERS, V2_WALLETS_AND_LEDGER, V3_MARKET_SALES, V4_CLAIMS, V5_CLAIM_MEMBERS,
                V6_STARTER_VOUCHERS, V7_ADMIN_EVENTS, V8_PLAYTEST_MILESTONES, V9_MARKET_PRICE_HISTORY,
                V10_PLAYER_SETTINGS, V11_PLAYER_MARKET);
    }
}
