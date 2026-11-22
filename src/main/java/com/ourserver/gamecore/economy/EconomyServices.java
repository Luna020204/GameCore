package com.ourserver.gamecore.economy;

import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.identity.LoginParticipant;

import java.time.Clock;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/**
 * The economy's runtime objects, built once when GameCore starts. One wallet provisioner is shared:
 * the login participant creates wallets and pays the initial grant through it, and the wallet
 * service only reads existing wallets through it.
 *
 * <p>Only {@link WalletService} and the {@link LoginParticipant} interface are handed out; the
 * provisioner, the participant's class and the repositories stay inside this package.
 */
public final class EconomyServices {

    private final DatabaseManager database;
    private final Logger logger;
    private final WalletService wallets;
    private final LoginParticipant loginParticipant;
    private final MarketSupply marketSupply;
    private final PricingEngine pricing;
    private final SellService sales;
    private final MarketBoard board;
    private final MarketPriceHistory priceHistory;

    private EconomyServices(DatabaseManager database, Logger logger, WalletService wallets,
                            LoginParticipant loginParticipant, MarketSupply marketSupply, PricingEngine pricing,
                            Clock clock) {
        this.database = database;
        this.logger = logger;
        this.wallets = wallets;
        this.loginParticipant = loginParticipant;
        this.marketSupply = marketSupply;
        this.pricing = pricing;
        this.sales = new SellService(database, wallets, marketSupply, pricing, clock);
        this.board = new MarketBoard(database, marketSupply, pricing, clock);
        this.priceHistory = new MarketPriceHistory(database, marketSupply, pricing, clock);
    }

    /**
     * Builds the services. Touches no database and starts nothing; call {@link #verifyLedgerTypes}
     * before letting anything use them.
     *
     * @throws NullPointerException if an argument is null
     */
    public static EconomyServices create(DatabaseManager database, EconomySettings settings, Clock clock,
                                         Logger logger) {
        return create(database, settings, MarketSettings.NONE, clock, logger);
    }

    /**
     * Builds the services with the server's price curves. Touches no database and starts nothing;
     * call {@link #verifyLedgerTypes} before letting anything use them.
     *
     * @throws NullPointerException if an argument is null
     */
    public static EconomyServices create(DatabaseManager database, EconomySettings settings,
                                         MarketSettings marketSettings, Clock clock, Logger logger) {
        Objects.requireNonNull(database, "database");
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(marketSettings, "marketSettings");
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(logger, "logger");
        WalletProvisioner provisioner = new WalletProvisioner(settings);
        return new EconomyServices(database, logger, new WalletService(database, provisioner, clock),
                new WalletLoginParticipant(provisioner),
                new MarketSupply(database, new SqliteMarketSupplyRepository(), clock),
                new PricingEngine(marketSettings), clock);
    }

    /** Wallet balances and transactions. Always the same instance. */
    public WalletService wallets() {
        return wallets;
    }

    /** The 24-hour supply per resource that drives prices. Always the same instance. */
    public MarketSupply marketSupply() {
        return marketSupply;
    }

    /** Server buy prices from the configured curves. Always the same instance. */
    public PricingEngine pricing() {
        return pricing;
    }

    /** Every server purchase: manual /sell and the auto-sell terminals. Always the same instance. */
    public SellService sales() {
        return sales;
    }

    /** The public price board behind /market. Always the same instance. */
    public MarketBoard marketBoard() {
        return board;
    }

    /** Price samples per resource (GDD 7.2); GameCore samples every {@link MarketPriceHistory#INTERVAL}. */
    public MarketPriceHistory priceHistory() {
        return priceHistory;
    }

    /** Creates wallets at login; hand it to the account service. Always the same instance. */
    public LoginParticipant loginParticipant() {
        return loginParticipant;
    }

    /**
     * Queues the startup check that the database's ledger entry types match this version's
     * {@link LedgerEntryType} constants. Read-only, on the database thread. Types only the database
     * knows are logged as warnings. Waiting for the result, and how long, is up to the caller; do
     * not call this from the database thread.
     *
     * @return completes normally if the types match. Fails with {@link IllegalStateException} if a
     *     constant is missing or has other sides in the database, and with the database's
     *     exceptions (for example {@code DatabaseException} if the table cannot be read) otherwise
     */
    public CompletableFuture<Void> verifyLedgerTypes() {
        return database.submit(connection -> {
            LedgerTypeCheck.check(connection, logger);
            return null;
        });
    }
}
