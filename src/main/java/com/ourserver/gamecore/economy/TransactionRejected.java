package com.ourserver.gamecore.economy;

import java.util.Objects;

/**
 * A business refusal raised inside a wallet transaction. Throwing it makes the database roll the
 * whole transaction back, including a wallet and initial grant created earlier in it; the wallet
 * service then turns it into {@link WalletResult.Rejected}. It never leaves this package and is
 * never a database failure.
 */
final class TransactionRejected extends RuntimeException {

    private final RejectReason reason;

    TransactionRejected(RejectReason reason, String detail) {
        // A normal control-flow outcome: no stack trace is needed.
        super(Objects.requireNonNull(detail, "detail"), null, false, false);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    WalletResult.Rejected toResult() {
        return new WalletResult.Rejected(reason, getMessage());
    }
}
