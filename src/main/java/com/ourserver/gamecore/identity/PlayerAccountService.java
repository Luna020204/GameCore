package com.ourserver.gamecore.identity;

import com.ourserver.gamecore.database.DatabaseManager;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Player accounts keyed by UUID: records logins and looks accounts up, online or offline.
 *
 * <p>Every method returns at once and completes its future on the database thread. Nothing here
 * calls the Paper API; callers that change game state with a result switch to the main thread
 * first (see docs/database.md).
 */
public final class PlayerAccountService {

    private final DatabaseManager database;
    private final PlayerRepository players;
    private final Clock clock;
    private final List<LoginParticipant> participants;

    public PlayerAccountService(DatabaseManager database, Clock clock) {
        this(database, clock, List.of());
    }

    /**
     * @param participants called in this order for every login, in its transaction; copied here
     * @throws NullPointerException if the list or an element is null
     */
    public PlayerAccountService(DatabaseManager database, Clock clock, List<LoginParticipant> participants) {
        this(database, new SqlitePlayerRepository(), clock, participants);
    }

    PlayerAccountService(DatabaseManager database, PlayerRepository players, Clock clock) {
        this(database, players, clock, List.of());
    }

    private PlayerAccountService(DatabaseManager database, PlayerRepository players, Clock clock,
                                 List<LoginParticipant> participants) {
        this.database = Objects.requireNonNull(database, "database");
        this.players = Objects.requireNonNull(players, "players");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.participants = List.copyOf(Objects.requireNonNull(participants, "participants"));
    }

    /**
     * Records a login: creates the account on the first one, otherwise updates the name and
     * {@code lastSeenAt}. The login time is taken now, when this is called, not when the
     * database gets to the work. Insert, update, read and every {@link LoginParticipant} run in one
     * transaction: if a participant throws, nothing of this login is stored and the future fails.
     *
     * <p>Cancelling the returned future only stops waiting: the database work still runs.
     *
     * @return the account after the login, and whether it was created by this call. Fails with
     *     {@link IllegalArgumentException} for an invalid name (nothing is queued), and with the
     *     database's exceptions otherwise
     */
    public CompletableFuture<LoginRecord> recordLogin(UUID id, String name) {
        return startLogin(id, name).result();
    }

    /**
     * Like {@link #recordLogin}, but also returns the database's own future for the work, so a
     * caller can tell when the work has really ended.
     */
    LoginWork startLogin(UUID id, String name) {
        Objects.requireNonNull(id, "id");
        try {
            PlayerAccount.checkName(name);
        } catch (IllegalArgumentException | NullPointerException e) {
            CompletableFuture<LoginRecord> refused = CompletableFuture.failedFuture(e);
            return new LoginWork(refused.copy(), refused);
        }
        long seenAt = clock.millis();
        CompletableFuture<LoginRecord> work = database.inTransaction(connection -> {
            boolean newAccount = players.insertIfAbsent(connection, PlayerAccount.firstSeen(id, name, seenAt));
            if (!newAccount) {
                players.recordSeen(connection, id, name, seenAt);
            }
            LoginRecord record = new LoginRecord(players.find(connection, id).orElseThrow(), newAccount);
            for (LoginParticipant participant : participants) {
                participant.onLogin(connection, record.account(), record.newAccount());
            }
            return record;
        });
        return new LoginWork(work.copy(), work);
    }

    /** The account with this UUID, whether or not the player is online; empty if never recorded. */
    public CompletableFuture<Optional<PlayerAccount>> find(UUID id) {
        Objects.requireNonNull(id, "id");
        return database.submit(connection -> players.find(connection, id));
    }

    /**
     * A login record in progress.
     *
     * <p>{@code finished} is the future {@link DatabaseManager} returned for the work. The manager
     * completes it only when the work has run to its end (after the commit or rollback and the
     * connection check), or when the work was dropped before it started and will never run. It
     * is never handed to anyone else, so nothing can complete or cancel it early. {@code result}
     * is a copy for waiting: cancelling or timing out on it leaves {@code finished} alone.
     *
     * @param result   completes with the login record; safe to cancel
     * @param finished completes when the database work has ended or will never run; never complete it
     */
    record LoginWork(CompletableFuture<LoginRecord> result, CompletableFuture<?> finished) {

        LoginWork {
            Objects.requireNonNull(result, "result");
            Objects.requireNonNull(finished, "finished");
        }
    }

    /**
     * The result of {@link #recordLogin}.
     *
     * @param account    the account as stored after the login
     * @param newAccount true if this login created the account
     */
    public record LoginRecord(PlayerAccount account, boolean newAccount) {

        public LoginRecord {
            Objects.requireNonNull(account, "account");
        }
    }
}
