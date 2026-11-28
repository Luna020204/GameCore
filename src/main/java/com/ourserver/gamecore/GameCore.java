package com.ourserver.gamecore;

import com.ourserver.gamecore.admin.AdminCommand;
import com.ourserver.gamecore.claims.ClaimBorderSettings;
import com.ourserver.gamecore.claims.ClaimBorders;
import com.ourserver.gamecore.claims.ClaimCommand;
import com.ourserver.gamecore.claims.ClaimExpiryNotifier;
import com.ourserver.gamecore.claims.ClaimPolicies;
import com.ourserver.gamecore.claims.ClaimProtectionListener;
import com.ourserver.gamecore.claims.ClaimPaper;
import com.ourserver.gamecore.claims.StarterVoucher;
import com.ourserver.gamecore.command.BackupCommand;
import com.ourserver.gamecore.command.BalanceCommand;
import com.ourserver.gamecore.command.MarketCommand;
import com.ourserver.gamecore.command.SellCommand;
import com.ourserver.gamecore.command.SellableItems;
import com.ourserver.gamecore.common.item.CustomItemKeys;
import com.ourserver.gamecore.common.item.CustomItemProvider;
import com.ourserver.gamecore.common.item.CustomItemTestCommand;
import com.ourserver.gamecore.common.item.CustomItems;
import com.ourserver.gamecore.common.item.TestCustomItems;
import com.ourserver.gamecore.compression.CompressionItems;
import com.ourserver.gamecore.compression.CompressionModule;
import com.ourserver.gamecore.compression.CondensedTools;
import com.ourserver.gamecore.compression.CompressionRegistry;
import com.ourserver.gamecore.compression.CrafterCompressionFeature;
import com.ourserver.gamecore.database.BackupSettings;
import com.ourserver.gamecore.database.DatabaseBackups;
import com.ourserver.gamecore.database.DatabaseException;
import com.ourserver.gamecore.economy.LedgerAudit;
import com.ourserver.gamecore.economy.MarketPriceHistory;
import com.ourserver.gamecore.economy.WalletService;
import com.ourserver.gamecore.guide.GuideCommand;
import com.ourserver.gamecore.identity.PlayerAccountService;
import com.ourserver.gamecore.identity.PlayerLoginListener;
import com.ourserver.gamecore.identity.permission.PermissionPolicyProvider;
import com.ourserver.gamecore.identity.permission.PermissionRegistry;
import com.ourserver.gamecore.identity.permission.PermissionService;
import com.ourserver.gamecore.performance.PerformanceCommand;
import com.ourserver.gamecore.performance.PerformanceSettings;
import com.ourserver.gamecore.performance.TickMonitor;
import com.ourserver.gamecore.playtest.PlaytestCommand;
import com.ourserver.gamecore.playtest.PlaytestListener;
import com.ourserver.gamecore.playtest.PlaytestLog;
import com.ourserver.gamecore.preflight.PreflightCommand;
import com.ourserver.gamecore.report.EconomyReportCommand;
import com.ourserver.gamecore.report.LedgerAuditCommand;
import com.ourserver.gamecore.rtp.RtpCommand;
import com.ourserver.gamecore.rtp.RtpSettings;
import com.ourserver.gamecore.sidebar.BalanceSidebar;
import com.ourserver.gamecore.sidebar.SidebarSettings;
import com.ourserver.gamecore.tab.TabDashboard;
import com.ourserver.gamecore.tab.TabSettings;
import com.ourserver.gamecore.travel.BorderSettings;
import com.ourserver.gamecore.market.ShopCommand;
import com.ourserver.gamecore.quarry.QuarryGems;
import com.ourserver.gamecore.quarry.QuarryModule;
import com.ourserver.gamecore.quarry.QuarrySettings;
import com.ourserver.gamecore.market.ShopPrices;
import com.ourserver.gamecore.trade.TradeCommand;
import com.ourserver.gamecore.trade.TradeService;
import com.ourserver.gamecore.trade.TradeSettings;
import com.ourserver.gamecore.travel.CombatTags;
import com.ourserver.gamecore.travel.HomeCommand;
import com.ourserver.gamecore.travel.HomeSettings;
import com.ourserver.gamecore.travel.WorldBorders;
import com.ourserver.gamecore.terminal.TerminalItems;
import com.ourserver.gamecore.terminal.TerminalModule;
import com.ourserver.gamecore.welcome.WelcomeChat;
import com.ourserver.gamecore.welcome.WelcomeCommand;
import com.ourserver.gamecore.welcome.WelcomeSettings;
import com.ourserver.gamecore.world.FarmlandTrampleListener;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.plugin.java.JavaPlugin;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.logging.Level;

public final class GameCore extends JavaPlugin {

    private GameCoreServices services;
    private PermissionRegistry permissions;
    private CustomItems customItems;
    private TerminalModule terminal;
    private BalanceSidebar sidebar;
    private TabDashboard tab;
    private WelcomeChat welcome;
    private CrafterCompressionFeature crafter;
    private QuarryModule quarry;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!startServices()) {
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        try {
            services.startModulesOrClose(getLogger(), this::startModules);
        } catch (RuntimeException | Error e) {
            // The database is already closed. Drop what was half set up so nothing can use it.
            customItems = null;
            permissions = null;
            services = null;
            if (e instanceof Error error) {
                throw error;
            }
            getLogger().log(Level.SEVERE, "GameCore failed to start and will be disabled. Its database was closed.", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        getLogger().info("GameCore " + getPluginMeta().getVersion() + " enabled");
    }

    // Everything that starts after the core services. If any of it throws, startup is undone.
    private void startModules() {
        // Every module that owns permission actions adds its provider here, before the registry is
        // built. Actions without a policy are denied with no_policy.
        List<PermissionPolicyProvider> policyProviders = new ArrayList<>();
        policyProviders.add(ClaimPolicies.provider());
        permissions = PermissionRegistry.create(getLogger(), policyProviders);

        boolean itemTestCommands = TestCustomItems.isEnabled(getConfig());

        // Every module that owns custom items adds its provider here, before the
        // registry is frozen. Order matters only for getAll().
        List<CustomItemProvider> itemProviders = new ArrayList<>();
        itemProviders.add(CompressionItems::registerItems);
        itemProviders.add(CondensedTools::registerItems);
        itemProviders.add(TerminalItems::registerItems);
        itemProviders.add(StarterVoucher::registerItems);
        itemProviders.add(ClaimPaper::registerItems);
        itemProviders.add(QuarryGems::registerItems);
        if (itemTestCommands) {
            itemProviders.add(TestCustomItems::registerAll);
        }
        customItems = CustomItems.create(CustomItemKeys.forPlugin(this), itemProviders);

        // Feature modules register their listeners, commands and tasks here,
        // receiving customItems through their constructors.
        new CompressionModule(this, customItems).enable();
        // GC-301: Crafter Compression Mode, off unless compression.crafter.enabled is true. stop() in onDisable.
        if (CrafterCompressionFeature.enabled(getConfig()::get)) {
            CrafterCompressionFeature crafterFeature = new CrafterCompressionFeature(this, customItems,
                    services.claims().index(), permissions);
            crafter = crafterFeature;
            crafterFeature.start();
            getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS,
                    event -> crafterFeature.register(event.registrar()));
        }
        SellableItems sellable = new SellableItems(CompressionRegistry.ofEnabled(), services.blockPrices(),
                QuarryGems::resourceOf);
        // Kept even if a later step fails, so onDisable removes its recipes and stops its sell cycle.
        terminal = new TerminalModule(this, customItems, services.sales(), sellable, services.claims().index(),
                services.autoSell());
        terminal.enable();
        if (itemTestCommands) {
            CustomItemTestCommand command = new CustomItemTestCommand(customItems);
            getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS,
                    event -> event.registrar().register(command.build(), CustomItemTestCommand.DESCRIPTION));
            getLogger().warning("Item test commands are enabled (" + TestCustomItems.CONFIG_PATH
                    + "). Development only: turn this off on production servers.");
        }
        BalanceCommand balance = new BalanceCommand(services.wallets(), this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> balance.register(event.registrar()));
        getServer().getPluginManager().registerEvents(balance, this);
        SellCommand sell = new SellCommand(services.sales(), customItems.identifier(), sellable, this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> sell.register(event.registrar()));
        getServer().getPluginManager().registerEvents(sell, this);
        AdminCommand admin = new AdminCommand(this, services.database(), services.wallets(), services.adminAudit(),
                services.autoSell(), services.marketSettings(), services.marketSupply(), services.claims(),
                terminal.inspector());
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> admin.register(event.registrar()));
        MarketCommand market = new MarketCommand(services.marketBoard(), this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> market.register(event.registrar()));
        getServer().getPluginManager().registerEvents(market.menuListener(), this);
        // The quarry (/quarry): a stone world where condensed pickaxes mine gems. stop() in onDisable.
        QuarrySettings quarrySettings = QuarrySettings.parse(getConfig()::get);
        if (quarrySettings.enabled()) {
            QuarryModule quarryModule = new QuarryModule(this, customItems, quarrySettings);
            quarryModule.enable();
            quarry = quarryModule;
            getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> quarryModule.register(event.registrar()));
            getServer().getPluginManager().registerEvents(quarryModule, this);
        }
        // The server shop (/shop): basic blocks at fixed prices.
        ShopCommand shop = new ShopCommand(this, services.wallets(), ShopPrices.from(getConfig()::get));
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> shop.register(event.registrar()));
        getServer().getPluginManager().registerEvents(shop, this);
        // The player market (/ah). Its expiry timer is cancelled with every other task in onDisable.
        TradeService tradeService = new TradeService(services.database(), services.wallets(),
                TradeSettings.parse(getConfig()::get), Clock.systemUTC());
        TradeCommand trade = new TradeCommand(this, tradeService, customItems.identifier());
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> trade.register(event.registrar()));
        getServer().getPluginManager().registerEvents(trade, this);
        getServer().getScheduler().runTaskTimer(this, trade::expire, TradeCommand.EXPIRY_TICKS, TradeCommand.EXPIRY_TICKS);
        // MS-107: /claim border on|off. Its timer is cancelled with every other task in onDisable.
        ClaimBorders borders = new ClaimBorders(this, services.database(), services.claims().index(),
                ClaimBorderSettings.parse(getConfig()::get));
        ClaimCommand claim = new ClaimCommand(services.claims(), this, borders);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> claim.register(event.registrar()));
        getServer().getPluginManager().registerEvents(claim, this);
        getServer().getPluginManager().registerEvents(borders, this);
        borders.start();
        // GDD 2.3: the Starter Claim Voucher item, given once and used by right-clicking.
        StarterVoucher vouchers = new StarterVoucher(this, customItems, services.claims(), claim);
        getServer().getPluginManager().registerEvents(vouchers, this);
        // New claims need a voucher (the free starter) or a Claim Paper bought with dollars.
        getServer().getPluginManager().registerEvents(new ClaimPaper(this, customItems, services.wallets(), vouchers, claim,
                ClaimPaper.price(getConfig()::get)), this);
        getServer().getPluginManager().registerEvents(new ClaimProtectionListener(services.claims().index(), permissions), this);
        // Farmland is never trampled to dirt, in claims or the wild; drying out and blocks on top stay vanilla.
        getServer().getPluginManager().registerEvents(new FarmlandTrampleListener(), this);
        // Its timer is cancelled with every other task in onDisable.
        ClaimExpiryNotifier expiryNotifier = new ClaimExpiryNotifier(services.claims().index(), this);
        getServer().getPluginManager().registerEvents(expiryNotifier, this);
        expiryNotifier.start();

        // GDD 7.2/3.4: sample every bought resource's price now and every 10 minutes. Cancelled in onDisable.
        long sampleTicks = MarketPriceHistory.INTERVAL.toSeconds() * 20;
        getServer().getScheduler().runTaskTimer(this, () -> services.priceHistory().recordNow().whenComplete((rows, failure) -> {
            if (failure != null) {
                getLogger().log(Level.WARNING, "Could not record market prices", failure);
            }
        }), 1L, sampleTicks);
        EconomyReportCommand economyReport = new EconomyReportCommand(services.database(), services.priceHistory(), this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> economyReport.register(event.registrar()));
        LedgerAuditCommand ledgerAudit = new LedgerAuditCommand(new LedgerAudit(services.database()), this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> ledgerAudit.register(event.registrar()));

        GuideCommand guide = new GuideCommand(this, getConfig().getString(GuideCommand.SERVER_NAME_KEY, ""));
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> guide.register(event.registrar()));
        // The chat welcome on a player's first join. It points to /guide itself, so while it is on the
        // first-join hint is left out and nobody is welcomed twice. stopAll() in onDisable.
        welcome = new WelcomeChat(this, WelcomeSettings.parse(getConfig()::get));
        getServer().getPluginManager().registerEvents(welcome, this);
        if (!welcome.settings().enabled()) {
            getServer().getPluginManager().registerEvents(guide, this);
        }
        WelcomeCommand welcomeCommand = new WelcomeCommand(this, welcome);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> welcomeCommand.register(event.registrar()));

        TickMonitor ticks = new TickMonitor(this, getDataFolder().toPath(),
                PerformanceSettings.parse(getConfig().get(PerformanceSettings.STALL_KEY)));
        getServer().getPluginManager().registerEvents(ticks, this);
        PerformanceCommand perf = new PerformanceCommand(ticks, this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> perf.register(event.registrar()));

        // GDD 9.5: first-time milestones for the playtest report.
        PlaytestLog playtest = new PlaytestLog(services.database(), Clock.systemUTC());
        getServer().getPluginManager().registerEvents(
                new PlaytestListener(playtest, customItems.identifier(), getLogger()), this);
        PlaytestCommand playtestCommand = new PlaytestCommand(playtest, this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS,
                event -> playtestCommand.register(event.registrar()));

        // GDD 10.3: scheduled database copies, and /gcbackup for one now.
        BackupSettings backupSettings = BackupSettings.parse(getConfig().get("database.backup.interval-minutes"),
                getConfig().get("database.backup.keep"));
        BackupCommand backup = new BackupCommand(
                new DatabaseBackups(services.database(), backupSettings.keep(), Clock.systemUTC(), getLogger()), this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> backup.register(event.registrar()));
        if (backupSettings.scheduled()) {
            backup.schedule(backupSettings.intervalMinutes());
        } else {
            getLogger().warning("Scheduled database backups are off (database.backup.interval-minutes: 0)");
        }

        // GDD 10.1: warn in the log when the server is not set up for the beta; /gccheck shows it all.
        PreflightCommand preflight = new PreflightCommand(this, services.marketSettings(), services.autoSell(),
                backupSettings.scheduled() ? Optional.of(Duration.ofMinutes(backupSettings.intervalMinutes())) : Optional.empty(),
                DatabaseBackups.folderFor(services.database().file()), itemTestCommands);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> preflight.register(event.registrar()));
        preflight.checkAfterStartup();

        // The beta map is limited by a world border; /rtp, claims and /sethome stay inside it.
        new WorldBorders(getServer(), BorderSettings.parse(getConfig()::get)).apply(getLogger());
        CombatTags combat = new CombatTags();
        getServer().getPluginManager().registerEvents(combat, this);
        RtpCommand rtp = new RtpCommand(this, services.claims().index(), RtpSettings.parse(getConfig()::get), combat);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> rtp.register(event.registrar()));
        HomeCommand home = new HomeCommand(this, HomeSettings.parse(getConfig()::get), combat);
        claim.useTeleporter(home::toClaim);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> home.register(event.registrar()));

        // MS-108: balance and claims on the right of the screen. stop() in onDisable gives players
        // the main scoreboard back.
        sidebar = new BalanceSidebar(this, SidebarSettings.parse(getConfig()::get), services.wallets(),
                services.claims().index());
        sidebar.start();

        // The TAB list's header and footer: the viewer's own profile and the server. stop() in onDisable.
        // It never touches scoreboards, so the sidebar above is unaffected.
        tab = new TabDashboard(this, TabSettings.parse(getConfig()::get), services.wallets(),
                services.claims().index());
        tab.start();

        // Last, so logins are only recorded once everything else has started.
        getServer().getPluginManager().registerEvents(new PlayerLoginListener(services.loginHandler()), this);
    }

    @Override
    public void onDisable() {
        if (quarry != null) {
            quarry.stop();
            quarry = null;
        }
        getServer().getScheduler().cancelTasks(this);
        if (crafter != null) {
            crafter.stop();
            crafter = null;
        }
        if (welcome != null) {
            welcome.stopAll();
            welcome = null;
        }
        if (tab != null) {
            tab.stop();
            tab = null;
        }
        if (sidebar != null) {
            sidebar.stop();
            sidebar = null;
        }
        if (terminal != null) {
            terminal.disable();
        }
        customItems = null;
        permissions = null;
        try {
            closeServices();
        } finally {
            if (terminal != null) {
                terminal.finishShutdown();
                terminal = null;
            }
        }
        getLogger().info("GameCore disabled");
    }

    /** The frozen custom item services. Only available while the plugin is enabled. */
    public CustomItems customItems() {
        if (customItems == null) {
            throw new IllegalStateException("GameCore is not enabled");
        }
        return customItems;
    }

    /** The shared permission check. Only available while the plugin is enabled. */
    public PermissionService permissions() {
        if (permissions == null) {
            throw new IllegalStateException("GameCore is not enabled");
        }
        return permissions;
    }

    /** Player accounts keyed by UUID. Only available while the plugin is enabled. */
    public PlayerAccountService accounts() {
        if (services == null) {
            throw new IllegalStateException("GameCore is not enabled");
        }
        return services.accounts();
    }

    /** Wallet balances and transactions. Only available while the plugin is enabled. */
    public WalletService wallets() {
        if (services == null) {
            throw new IllegalStateException("GameCore is not enabled");
        }
        return services.wallets();
    }

    // Blocks the main thread until the database is open and migrated and the ledger types are checked,
    // or a startup timeout passes; each of the two steps has the full timeout.
    private boolean startServices() {
        try {
            services = GameCoreServices.start(getDataFolder().toPath(), getConfig(), getLogger(), Clock.systemUTC());
            return true;
        } catch (IllegalArgumentException e) {
            getLogger().severe("Invalid settings in config.yml: " + e.getMessage() + ". GameCore will be disabled.");
            return false;
        } catch (DatabaseException e) {
            getLogger().log(Level.SEVERE, "GameCore could not start its database and will be disabled", e);
            return false;
        }
    }

    private void closeServices() {
        if (services == null) {
            return;
        }
        services.close(getLogger());
        services = null;
    }
}
