package com.ourserver.gamecore.economy;

/** Why a sale was refused. Nothing is paid or recorded for a refused sale. */
public enum SaleRejection {
    /** No resource with a quantity above zero. */
    NOTHING_TO_SELL,
    /** The server does not buy one of the resources (no price curve is configured). */
    NOT_BOUGHT,
    /** The sale pays less than one minor unit. */
    TOO_SMALL,
    /** The sale pays more than {@value Money#MAX_MINOR} minor in one go. */
    TOO_LARGE,
    /** The recipient's wallet refused the payout; the detail names the {@link RejectReason}. */
    WALLET
}
