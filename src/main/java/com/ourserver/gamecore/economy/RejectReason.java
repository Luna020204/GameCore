package com.ourserver.gamecore.economy;

/**
 * Why the wallet service turned a well-formed request down. Nothing was changed. Malformed input
 * (a negative amount, a bad ID or reason) never gets this far: the value types refuse it with
 * {@link IllegalArgumentException} when they are created.
 */
public enum RejectReason {

    /** The payer's balance is smaller than the amount. */
    INSUFFICIENT_FUNDS,
    /** The amount is zero; transactions move at least 1 minor unit. */
    INVALID_AMOUNT,
    /** The receiver's balance would go above {@link Money#MAX_MINOR}. */
    BALANCE_LIMIT,
    /** A wallet was needed for a UUID that has no player account. */
    UNKNOWN_PLAYER,
    /**
     * A wallet was needed for a player who has an account but no wallet. Wallets are created only at
     * login, so the same request can succeed after the player's next login.
     */
    NO_WALLET,
    /** A transfer named the same wallet as payer and receiver. */
    SAME_ACCOUNT,
    /** The transaction ID was already used for a different request. */
    TRANSACTION_ID_CONFLICT
}
