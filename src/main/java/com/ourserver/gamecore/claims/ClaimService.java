package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.database.DatabaseManager;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.PaidWork;
import com.ourserver.gamecore.economy.Reason;
import com.ourserver.gamecore.economy.TransactionId;
import com.ourserver.gamecore.economy.WalletService;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Creating and finding claims (GC-101). All work runs on the database thread; results come back as
 * futures, like every other GameCore service.
 *
 * <p>Creating a claim is one {@code BEGIN IMMEDIATE} transaction that checks for overlapping active
 * claims and inserts, so two claims can never be created over the same ground at the same time.
 * The same transaction checks the owner's limits (GC-102, GDD 2.3): at most {@value #MAX_ACTIVE_CLAIMS}
 * active claims and {@value #MAX_TOTAL_AREA} blocks across all of them, the new one included. Expired
 * claims do not count. Payment (GC-104), the starter voucher (GC-105) and the 30-minute lockout after
 * an expiry (GC-106) are added on top of this by later stories.
 */
public final class ClaimService {

    /** GDD 2.3: one account has at most this many active claims. */
    public static final int MAX_ACTIVE_CLAIMS = 3;

    /** GDD 2.3: all of one account's active claims together cover at most this many blocks. */
    public static final long MAX_TOTAL_AREA = 32_768;

    /** GDD 2.3: the free starter claim covers at most this many blocks. */
    public static final long STARTER_MAX_AREA = 1_024;

    /** GDD 2.3: the free starter claim lasts this long. */
    public static final Duration STARTER_DURATION = Duration.ofDays(7);

    /**
     * GDD 2.5: after a claim expires, nobody, its old owner included, may claim any of its ground
     * for this long. The ground can be looted meanwhile.
     */
    public static final Duration LOCKOUT = Duration.ofMinutes(30);

    /** GDD 2.5: owners are warned this long before a claim expires. */
    public static final Duration EXPIRY_WARNING = Duration.ofHours(24);

    /** The longest a claim can last in one go; the GDD's longest rental is 30 days. */
    public static final Duration MAX_DURATION = Duration.ofDays(30);

    static final Reason PURCHASE = Reason.of("claim.purchase");
    static final Reason RENEWAL = Reason.of("claim.renewal");

    private final DatabaseManager database;
    private final ClaimRepository claims;
    private final Clock clock;
    private final WalletService wallets;
    private final ClaimIndex index = new ClaimIndex();

    /** Without payments: only free creation ({@link #create}) works. For tests and tools. */
    public ClaimService(DatabaseManager database, Clock clock) {
        this(database, new SqliteClaimRepository(), clock, null);
    }

    /** With payments for buying and renewing claims (GC-104). */
    public ClaimService(DatabaseManager database, Clock clock, WalletService wallets) {
        this(database, new SqliteClaimRepository(), clock, Objects.requireNonNull(wallets, "wallets"));
    }

    ClaimService(DatabaseManager database, ClaimRepository claims, Clock clock, WalletService wallets) {
        this.database = Objects.requireNonNull(database, "database");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.wallets = wallets;
    }

    /**
     * Creates a claim starting now and lasting {@code duration}.
     *
     * @return {@link CreateResult.Created}, or {@link CreateResult.Rejected} with nothing written
     */
    public CompletableFuture<CreateResult> create(UUID owner, ClaimArea area, Duration duration) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(area, "area");
        Objects.requireNonNull(duration, "duration");
        if (duration.isNegative() || duration.isZero() || duration.compareTo(MAX_DURATION) > 0) {
            return CompletableFuture.completedFuture(new CreateResult.Rejected(Rejection.INVALID_DURATION,
                    "A claim lasts more than zero and at most " + MAX_DURATION.toDays() + " days"));
        }
        long now = clock.millis();
        Claim claim = new Claim(UUID.randomUUID(), owner, area, now, now + duration.toMillis());
        return database.inTransaction(connection -> {
            insertChecked(connection, claim);
            return (CreateResult) new CreateResult.Created(claim);
        }).thenApply(result -> {
            if (result instanceof CreateResult.Created created) {
                index.put(new ActiveClaim(created.claim(), java.util.Map.of()));
            }
            return result;
        }).exceptionallyCompose(failure -> {
            Throwable cause = unwrap(failure);
            return cause instanceof Refused refused
                    ? CompletableFuture.completedFuture(refused.result)
                    : CompletableFuture.failedFuture(cause);
        });
    }

    // Every rule a new claim must pass, then the insert. A refusal throws Refused and rolls back.
    private void insertChecked(java.sql.Connection connection, Claim claim) throws java.sql.SQLException {
        UUID owner = claim.owner();
        ClaimArea area = claim.area();
        long now = claim.createdAt();
        if (!claims.playerExists(connection, owner)) {
            throw new Refused(new CreateResult.Rejected(Rejection.UNKNOWN_PLAYER, "No player account has UUID " + owner));
        }
        CreateResult.Rejected overLimit = checkLimits(claims.findActiveByOwner(connection, owner, now), area);
        if (overLimit != null) {
            throw new Refused(overLimit);
        }
        List<Claim> overlapping = claims.findActiveOverlapping(connection, area, now);
        if (!overlapping.isEmpty()) {
            throw new Refused(new CreateResult.Rejected(Rejection.OVERLAP,
                    "Overlaps " + overlapping.size() + " active claim(s), first " + overlapping.getFirst().claimId()));
        }
        List<Claim> lockedOut = claims.findRecentlyExpiredOverlapping(connection, area, now - LOCKOUT.toMillis(), now);
        if (!lockedOut.isEmpty()) {
            long freeAt = lockedOut.getFirst().expiresAt() + LOCKOUT.toMillis();
            throw new Refused(new CreateResult.Rejected(Rejection.LOCKED_OUT,
                    "Expired claim ground is locked until " + freeAt + " (" + lockoutMinutesLeft(freeAt, now) + " min)"));
        }
        claims.insert(connection, claim);
    }

    /**
     * Uses the owner's free starter voucher (GC-105, GDD 2.3): a claim of at most
     * {@value #STARTER_MAX_AREA} blocks for 7 days, once per account. It follows every other claim
     * rule, the limits included, and the voucher is marked used in the same transaction, so a refused
     * claim leaves the voucher unused.
     */
    public CompletableFuture<CreateResult> useStarter(UUID owner, ClaimArea area) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(area, "area");
        if (area.area() > STARTER_MAX_AREA) {
            return CompletableFuture.completedFuture(new CreateResult.Rejected(Rejection.STARTER_TOO_LARGE,
                    "A starter claim covers at most " + STARTER_MAX_AREA + " blocks, not " + area.area()));
        }
        long now = clock.millis();
        Claim claim = new Claim(UUID.randomUUID(), owner, area, now, now + STARTER_DURATION.toMillis());
        return database.inTransaction(connection -> {
            if (claims.starterUsed(connection, owner)) {
                throw new Refused(new CreateResult.Rejected(Rejection.STARTER_USED, "The starter voucher was used already"));
            }
            insertChecked(connection, claim);
            claims.useStarter(connection, owner, claim.claimId(), now);
            return (CreateResult) new CreateResult.Created(claim);
        }).thenApply(result -> {
            if (result instanceof CreateResult.Created created) {
                index.put(new ActiveClaim(created.claim(), java.util.Map.of()));
            }
            return result;
        }).exceptionallyCompose(failure -> {
            Throwable cause = unwrap(failure);
            return cause instanceof Refused refused
                    ? CompletableFuture.completedFuture(refused.result)
                    : CompletableFuture.failedFuture(cause);
        });
    }

    /** Whether an owner has used their starter voucher. */
    public CompletableFuture<Boolean> starterUsed(UUID owner) {
        Objects.requireNonNull(owner, "owner");
        return database.submit(connection -> claims.starterUsed(connection, owner));
    }

    /**
     * Buys a claim for {@code days} (3, 7 or 30): the same rules as {@link #create}, and the fee from
     * {@link ClaimPricing} charged to the owner in the same transaction (GC-104). Not enough money
     * means no claim and no charge.
     */
    public CompletableFuture<PurchaseResult> buy(UUID owner, ClaimArea area, int days) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(area, "area");
        requirePayments();
        if (ClaimPricing.percent(days).isEmpty()) {
            return CompletableFuture.completedFuture(new PurchaseResult.Rejected(Rejection.INVALID_DURATION,
                    "A claim is rented for 3, 7 or 30 days"));
        }
        Money price = ClaimPricing.price(area.area(), days);
        long now = clock.millis();
        Claim claim = new Claim(UUID.randomUUID(), owner, area, now, now + Duration.ofDays(days).toMillis());
        return paid(wallets.sinkWith(TransactionId.of("claim:" + claim.claimId()), owner, price, PURCHASE, connection -> {
            insertChecked(connection, claim);
            return claim;
        }), price, bought -> index.put(new ActiveClaim(bought, java.util.Map.of())));
    }

    /**
     * Renews an active claim for {@code days} (3, 7 or 30) from its current expiry, not from now (GDD
     * 2.4), charging its owner. Only the owner renews; an expired claim cannot be renewed.
     */
    public CompletableFuture<PurchaseResult> renew(UUID actor, UUID claimId, int days) {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(claimId, "claimId");
        requirePayments();
        long now = clock.millis();
        ActiveClaim active = index.byId(claimId).orElse(null);
        if (active == null || !active.claim().isActiveAt(now)) {
            return CompletableFuture.completedFuture(new PurchaseResult.Rejected(Rejection.NOT_ACTIVE, "No active claim " + claimId));
        }
        if (!active.claim().owner().equals(actor)) {
            return CompletableFuture.completedFuture(new PurchaseResult.Rejected(Rejection.NOT_OWNER, "Only the owner renews"));
        }
        if (ClaimPricing.percent(days).isEmpty()) {
            return CompletableFuture.completedFuture(new PurchaseResult.Rejected(Rejection.INVALID_DURATION,
                    "A claim is rented for 3, 7 or 30 days"));
        }
        Claim old = active.claim();
        Money price = ClaimPricing.price(old.area().area(), days);
        Claim renewed = new Claim(old.claimId(), old.owner(), old.area(), old.createdAt(),
                old.expiresAt() + Duration.ofDays(days).toMillis());
        return paid(wallets.sinkWith(TransactionId.of("claim-renew:" + UUID.randomUUID()), actor, price, RENEWAL, connection -> {
            if (!claims.extendExpiry(connection, claimId, renewed.expiresAt(), now)) {
                throw new Refused(new CreateResult.Rejected(Rejection.NOT_ACTIVE, "Claim " + claimId + " expired meanwhile"));
            }
            return renewed;
        }), price, claim -> index.byId(claimId).map(current -> new ActiveClaim(claim, current.members())).ifPresent(index::put));
    }

    /**
     * Admin test tool (GDD 6.2, 9.1 "가속 만료"): moves an active claim's expiry to {@code newExpiresAt},
     * free of charge, so the 24-hour warning, the moment of expiry and the 30-minute lockout can be
     * tried without waiting days. The new expiry must be in the future; the claim then expires on its
     * own, exactly as a real one would. Empty if the claim is not active (or expired meanwhile).
     */
    /** The outcome of {@link #abandon}. */
    public enum AbandonResult { ABANDONED, NOT_ACTIVE, NOT_OWNER }

    /**
     * The owner gives up an active claim: it expires now, exactly as if its time had run out. Nothing is
     * refunded, and the usual {@link #LOCKOUT} then keeps everyone, the owner too, from claiming the ground.
     */
    public CompletableFuture<AbandonResult> abandon(UUID actor, UUID claimId) {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(claimId, "claimId");
        long now = clock.millis();
        ActiveClaim active = index.byId(claimId).orElse(null);
        if (active == null || !active.claim().isActiveAt(now)) {
            return CompletableFuture.completedFuture(AbandonResult.NOT_ACTIVE);
        }
        Claim old = active.claim();
        if (!old.owner().equals(actor)) {
            return CompletableFuture.completedFuture(AbandonResult.NOT_OWNER);
        }
        long endsAt = Math.max(now, old.createdAt() + 1);
        Claim ended = new Claim(old.claimId(), old.owner(), old.area(), old.createdAt(), endsAt);
        return database.inTransaction(connection -> claims.extendExpiry(connection, claimId, endsAt, now))
                .thenApply(changed -> {
                    if (!changed) {
                        return AbandonResult.NOT_ACTIVE;
                    }
                    index.byId(claimId).map(current -> new ActiveClaim(ended, current.members())).ifPresent(index::put);
                    return AbandonResult.ABANDONED;
                });
    }

    public CompletableFuture<Optional<Claim>> adminSetExpiry(UUID claimId, long newExpiresAt) {
        Objects.requireNonNull(claimId, "claimId");
        long now = clock.millis();
        if (newExpiresAt <= now) {
            throw new IllegalArgumentException("The new expiry must be in the future");
        }
        ActiveClaim active = index.byId(claimId).orElse(null);
        if (active == null || !active.claim().isActiveAt(now)) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        Claim old = active.claim();
        Claim moved = new Claim(old.claimId(), old.owner(), old.area(), old.createdAt(), newExpiresAt);
        return database.inTransaction(connection -> claims.extendExpiry(connection, claimId, newExpiresAt, now))
                .thenApply(changed -> {
                    if (!changed) {
                        return Optional.<Claim>empty();
                    }
                    index.byId(claimId).map(current -> new ActiveClaim(moved, current.members())).ifPresent(index::put);
                    return Optional.of(moved);
                });
    }

    private CompletableFuture<PurchaseResult> paid(CompletableFuture<PaidWork<Claim>> charge, Money price,
                                                   java.util.function.Consumer<Claim> onPaid) {
        return charge.<PurchaseResult>thenApply(result -> switch (result) {
            case PaidWork.Paid<Claim> paid -> {
                onPaid.accept(paid.value());
                yield new PurchaseResult.Paid(paid.value(), price);
            }
            case PaidWork.Refused<Claim> refused ->
                    new PurchaseResult.NotPaid(price, refused.rejection().reason() + ": " + refused.rejection().detail());
        }).exceptionallyCompose(failure -> {
            Throwable cause = unwrap(failure);
            return cause instanceof Refused refused
                    ? CompletableFuture.completedFuture(new PurchaseResult.Rejected(refused.result.reason(), refused.result.detail()))
                    : CompletableFuture.failedFuture(cause);
        });
    }

    private void requirePayments() {
        if (wallets == null) {
            throw new IllegalStateException("This ClaimService was built without payments");
        }
    }

    /** The outcome of {@link #buy} and {@link #renew}. */
    public sealed interface PurchaseResult permits PurchaseResult.Paid, PurchaseResult.Rejected, PurchaseResult.NotPaid {

        /** The claim (new, or with its new expiry) and its fee were committed together. */
        record Paid(Claim claim, Money price) implements PurchaseResult {
        }

        /** A claim rule refused it; nothing was charged. */
        record Rejected(Rejection reason, String detail) implements PurchaseResult {
        }

        /** The wallet refused the fee (usually not enough money); no claim was created or extended. */
        record NotPaid(Money price, String detail) implements PurchaseResult {
        }
    }

    /** Whole minutes until a lockout that ends at {@code freeAt} is over, rounded up. */
    static long lockoutMinutesLeft(long freeAt, long now) {
        return Math.max(1, Math.ceilDiv(freeAt - now, Duration.ofMinutes(1).toMillis()));
    }

    /**
     * Whether an owner should be warned about a claim at {@code now}: it is still active and expires
     * within {@link #EXPIRY_WARNING}.
     */
    public static boolean needsExpiryWarning(Claim claim, long now) {
        return claim.isActiveAt(now) && claim.expiresAt() - now <= EXPIRY_WARNING.toMillis();
    }

    /** The refusal if adding {@code area} to an owner's active claims breaks a limit, otherwise null. */
    static CreateResult.Rejected checkLimits(List<Claim> activeOwned, ClaimArea area) {
        if (activeOwned.size() >= MAX_ACTIVE_CLAIMS) {
            return new CreateResult.Rejected(Rejection.TOO_MANY_CLAIMS,
                    "Already has " + activeOwned.size() + " active claims (limit " + MAX_ACTIVE_CLAIMS + ")");
        }
        long total = area.area();
        for (Claim claim : activeOwned) {
            total += claim.area().area();
        }
        if (total > MAX_TOTAL_AREA) {
            return new CreateResult.Rejected(Rejection.TOO_MUCH_AREA,
                    "Active claims would cover " + total + " blocks (limit " + MAX_TOTAL_AREA + ")");
        }
        return null;
    }

    /** The in-memory claims the protection checks read (GC-103). Filled by {@link #loadIndex}. */
    public ClaimIndex index() {
        return index;
    }

    /** Loads every active claim and its members into {@link #index()}. Called once at startup. */
    public CompletableFuture<Void> loadIndex() {
        long now = clock.millis();
        return database.submit(connection -> claims.loadActive(connection, now))
                .thenAccept(index::load);
    }

    /**
     * Gives {@code player} a role in the claim, as asked by {@code actor}. Only the claim's owner may
     * change roles, and only to {@link ClaimRole#MANAGER} or {@link ClaimRole#MEMBER}.
     */
    public CompletableFuture<MemberChange> setMember(UUID actor, UUID claimId, UUID player, ClaimRole role) {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(claimId, "claimId");
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(role, "role");
        if (role != ClaimRole.MANAGER && role != ClaimRole.MEMBER) {
            throw new IllegalArgumentException("Owners give the manager or member role, not " + role);
        }
        return changeMembers(actor, claimId, player, connection -> {
            claims.setMember(connection, claimId, player, role, clock.millis());
            return true;
        }, active -> active.withMember(player, role));
    }

    /** Removes {@code player} from the claim, as asked by {@code actor}, who must be its owner. */
    public CompletableFuture<MemberChange> removeMember(UUID actor, UUID claimId, UUID player) {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(claimId, "claimId");
        Objects.requireNonNull(player, "player");
        return changeMembers(actor, claimId, player, connection -> claims.removeMember(connection, claimId, player),
                active -> active.withoutMember(player));
    }

    private interface MemberWrite {
        boolean apply(java.sql.Connection connection) throws java.sql.SQLException;
    }

    private CompletableFuture<MemberChange> changeMembers(UUID actor, UUID claimId, UUID player, MemberWrite write,
                                                          java.util.function.UnaryOperator<ActiveClaim> update) {
        long now = clock.millis();
        ActiveClaim active = index.byId(claimId).orElse(null);
        if (active == null || !active.claim().isActiveAt(now)) {
            return CompletableFuture.completedFuture(MemberChange.NO_CLAIM);
        }
        if (!active.claim().owner().equals(actor)) {
            return CompletableFuture.completedFuture(MemberChange.NOT_OWNER);
        }
        if (active.claim().owner().equals(player)) {
            return CompletableFuture.completedFuture(MemberChange.OWNER_ITSELF);
        }
        return database.inTransaction(connection -> {
            if (!claims.playerExists(connection, player)) {
                return MemberChange.UNKNOWN_PLAYER;
            }
            return write.apply(connection) ? MemberChange.CHANGED : MemberChange.NOT_A_MEMBER;
        }).thenApply(change -> {
            if (change == MemberChange.CHANGED) {
                index.byId(claimId).map(update).ifPresent(index::put);
            }
            return change;
        });
    }

    /** The outcome of a member change. Only {@link #CHANGED} wrote anything. */
    public enum MemberChange {
        CHANGED,
        /** No active claim with that ID. */
        NO_CLAIM,
        /** Only the claim's owner changes roles. */
        NOT_OWNER,
        /** The owner already has every right. */
        OWNER_ITSELF,
        /** No account for that player. */
        UNKNOWN_PLAYER,
        /** Removing a player who had no role. */
        NOT_A_MEMBER
    }

    /** The claim active now over this block column, if any. */
    public CompletableFuture<Optional<Claim>> claimAt(UUID world, int x, int z) {
        Objects.requireNonNull(world, "world");
        long now = clock.millis();
        return database.submit(connection -> claims.findActiveAt(connection, world, x, z, now));
    }

    /** Every claim of an owner, active or expired, newest first. */
    public CompletableFuture<List<Claim>> claimsOf(UUID owner) {
        Objects.requireNonNull(owner, "owner");
        return database.submit(connection -> claims.findByOwner(connection, owner));
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    /** Why a claim was not created. */
    public enum Rejection {
        /** Shares ground with an active claim. */
        OVERLAP,
        /** The owner has no player account. */
        UNKNOWN_PLAYER,
        /** Zero, negative, or longer than {@link #MAX_DURATION}. */
        INVALID_DURATION,
        /** The owner already has {@link #MAX_ACTIVE_CLAIMS} active claims. */
        TOO_MANY_CLAIMS,
        /** With this one the owner's active claims would cover more than {@link #MAX_TOTAL_AREA} blocks. */
        TOO_MUCH_AREA,
        /** Renewing a claim that is not active (expired, or unknown). */
        NOT_ACTIVE,
        /** Renewing someone else's claim. */
        NOT_OWNER,
        /** The starter voucher was used already. */
        STARTER_USED,
        /** A starter claim larger than {@link #STARTER_MAX_AREA} blocks. */
        STARTER_TOO_LARGE,
        /** Overlaps ground of a claim that expired less than {@link #LOCKOUT} ago. */
        LOCKED_OUT
    }

    /** The outcome of {@link #create}. */
    public sealed interface CreateResult permits CreateResult.Created, CreateResult.Rejected {

        record Created(Claim claim) implements CreateResult {
            public Created {
                Objects.requireNonNull(claim, "claim");
            }
        }

        record Rejected(Rejection reason, String detail) implements CreateResult {
            public Rejected {
                Objects.requireNonNull(reason, "reason");
                Objects.requireNonNull(detail, "detail");
            }
        }
    }

    // Rolls the transaction back and carries the answer out of it.
    private static final class Refused extends RuntimeException {

        private final CreateResult.Rejected result;

        Refused(CreateResult.Rejected result) {
            super(result.detail(), null, false, false);
            this.result = result;
        }
    }
}
