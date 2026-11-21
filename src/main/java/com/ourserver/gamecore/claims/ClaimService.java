package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.database.DatabaseManager;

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

    /** The longest a claim can last in one go; the GDD's longest rental is 30 days. */
    public static final Duration MAX_DURATION = Duration.ofDays(30);

    private final DatabaseManager database;
    private final ClaimRepository claims;
    private final Clock clock;
    private final ClaimIndex index = new ClaimIndex();

    public ClaimService(DatabaseManager database, Clock clock) {
        this(database, new SqliteClaimRepository(), clock);
    }

    ClaimService(DatabaseManager database, ClaimRepository claims, Clock clock) {
        this.database = Objects.requireNonNull(database, "database");
        this.claims = Objects.requireNonNull(claims, "claims");
        this.clock = Objects.requireNonNull(clock, "clock");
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
            if (!claims.playerExists(connection, owner)) {
                throw new Refused(new CreateResult.Rejected(Rejection.UNKNOWN_PLAYER, "No player account has UUID " + owner));
            }
            List<Claim> owned = claims.findActiveByOwner(connection, owner, now);
            CreateResult.Rejected overLimit = checkLimits(owned, area);
            if (overLimit != null) {
                throw new Refused(overLimit);
            }
            List<Claim> overlapping = claims.findActiveOverlapping(connection, area, now);
            if (!overlapping.isEmpty()) {
                throw new Refused(new CreateResult.Rejected(Rejection.OVERLAP,
                        "Overlaps " + overlapping.size() + " active claim(s), first " + overlapping.getFirst().claimId()));
            }
            claims.insert(connection, claim);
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
        TOO_MUCH_AREA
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
