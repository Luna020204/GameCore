/**
 * Wallets, the transaction ledger, and the dynamic server market
 * (pricing engine and sell service).
 *
 * <p>So far it holds the shared types and contracts of wallets and the ledger (GC-201, MS-12) and
 * their SQLite storage (migration V2); see docs/economy.md. The wallet service, the login hook and
 * the audit follow in later pull requests.
 *
 * <p>Rules:
 * <ul>
 *   <li>Amounts are whole minor units in {@link com.ourserver.gamecore.economy.Money}; never
 *       {@code float} or {@code double}.</li>
 *   <li>Malformed input is refused when a value type is created, with
 *       {@link java.lang.IllegalArgumentException}. A well-formed request that cannot be done is a
 *       {@link com.ourserver.gamecore.economy.WalletResult.Rejected} result. Database failures fail
 *       the returned future and do not prove that nothing was applied.</li>
 *   <li>Only the wallet service writes the ledger, only with the
 *       {@link com.ourserver.gamecore.economy.LedgerEntryType} constants, and every balance change
 *       is written together with its ledger entry in one transaction.</li>
 *   <li>Dependencies point one way: economy may use identity and database; they never use economy.
 *       No Bukkit or Paper API is used here.</li>
 * </ul>
 */
package com.ourserver.gamecore.economy;
