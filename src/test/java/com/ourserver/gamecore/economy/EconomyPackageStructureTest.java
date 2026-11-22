package com.ourserver.gamecore.economy;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keeps the economy contracts' boundaries: dependency direction, what is public, and no JDBC in the public API. */
class EconomyPackageStructureTest {

    private static final Path MAIN = Path.of("src/main/java/com/ourserver/gamecore");
    private static final Path ECONOMY = MAIN.resolve("economy");

    private static final List<Class<?>> PUBLIC_API = List.of(Money.class, TransactionId.class, Reason.class,
            LedgerEntryType.class, LedgerTypeCode.class, Wallet.class, LedgerEntry.class, WalletResult.class,
            WalletResult.Applied.class, WalletResult.AlreadyApplied.class, WalletResult.Rejected.class,
            RejectReason.class, WalletService.class, EconomySettings.class, EconomyServices.class,
            LedgerAudit.class, AuditReport.class, AuditReport.Result.class, AuditReport.WalletMismatch.class,
            AuditReport.BalanceAfterMismatch.class, AuditReport.Supply.class, AuditReport.InitialGrants.class,
            MarketResource.class, MarketSale.class, MarketSupply.class,
            PriceCurve.class, PricingEngine.class, MarketSettings.class, SellService.class, SaleQuote.class,
            SaleResult.class, SaleResult.Sold.class, SaleResult.AlreadySold.class, SaleResult.Rejected.class,
            SaleRejection.class, MarketBoard.class, MarketPrice.class, MarketPrice.Trend.class,
            PaidWork.class, PaidWork.Paid.class, PaidWork.Refused.class);

    @Test
    void economyUsesNoServerApiAndNoFloatingPoint() throws IOException {
        for (Path file : javaFiles(ECONOMY)) {
            String forbidden = forbiddenUse(Files.readString(file), List.of(
                    Pattern.compile("org\\.bukkit"), Pattern.compile("io\\.papermc"), Pattern.compile("net\\.kyori"),
                    Pattern.compile("\\bdouble\\b"), Pattern.compile("\\bfloat\\b"), Pattern.compile("\\bDouble\\b"),
                    Pattern.compile("\\bFloat\\b")));
            assertNull(forbidden, file.getFileName() + " uses " + forbidden);
        }
    }

    @Test
    void identityAndDatabaseDoNotDependOnEconomy() throws IOException {
        for (Path folder : List.of(MAIN.resolve("identity"), MAIN.resolve("database"))) {
            for (Path file : javaFiles(folder)) {
                String forbidden = forbiddenUse(Files.readString(file),
                        List.of(Pattern.compile("gamecore\\.economy")));
                assertNull(forbidden, file + " uses " + forbidden);
            }
        }
    }

    @Test
    void storageAndWriteTypesAreNotPublic() {
        for (Class<?> type : List.of(WalletRepository.class, LedgerRepository.class, NewLedgerEntry.class,
                SqliteWalletRepository.class, SqliteLedgerRepository.class, LedgerTypeCheck.class,
                WalletProvisioning.class, TransactionRejected.class, WalletProvisioner.class,
                WalletLoginParticipant.class, MarketSupplyRepository.class, SqliteMarketSupplyRepository.class,
                DecimalMath.class)) {
            assertFalse(Modifier.isPublic(type.getModifiers()), type + " must stay package-private");
        }
    }

    @Test
    void onlyTheLoginParticipantCreatesWallets() throws IOException {
        Pattern creates = Pattern.compile("\\.ensureWallet\\(");
        for (Path file : javaFiles(MAIN)) {
            if (!file.getFileName().toString().equals("WalletLoginParticipant.java")) {
                assertNull(forbiddenUse(Files.readString(file), List.of(creates)), file + " creates wallets");
            }
        }
        assertEquals(creates.pattern(), forbiddenUse(Files.readString(ECONOMY.resolve("WalletLoginParticipant.java")), List.of(creates)));
    }

    @Test
    void theWalletServiceCannotCreateAWalletOrPayTheGrant() throws IOException {
        String forbidden = forbiddenUse(Files.readString(ECONOMY.resolve("WalletService.java")), List.of(
                Pattern.compile("ensureWallet"), Pattern.compile("insertIfAbsent"), Pattern.compile("walletInit"),
                Pattern.compile("WALLET_INITIAL")));

        assertNull(forbidden, "WalletService uses " + forbidden);
    }

    @Test
    void onlyTheRepositoryAndTheProvisionerInsertWallets() throws IOException {
        Pattern inserts = Pattern.compile("insertIfAbsent\\(");
        for (Path file : javaFiles(ECONOMY)) {
            String name = file.getFileName().toString();
            if (!List.of("WalletRepository.java", "SqliteWalletRepository.java", "WalletProvisioner.java").contains(name)) {
                assertNull(forbiddenUse(Files.readString(file), List.of(inserts)), file + " inserts wallets");
            }
        }
    }

    @Test
    void reservedAndRelaxedFactoriesAreNotPublic() throws NoSuchMethodException {
        assertNotPublic(TransactionId.class.getDeclaredMethod("walletInit", UUID.class));
        assertNotPublic(TransactionId.class.getDeclaredMethod("stored", String.class));
        assertNotPublic(Reason.class.getDeclaredMethod("stored", String.class));
        for (Class<?> type : List.of(TransactionId.class, Reason.class)) {
            for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                assertTrue(Modifier.isPrivate(constructor.getModifiers()), constructor + " must be private");
            }
        }
    }

    @Test
    void thePublicApiDoesNotExposeJdbc() {
        for (Class<?> type : PUBLIC_API) {
            assertTrue(Modifier.isPublic(type.getModifiers()), type + " is listed as public API");
            for (Method method : type.getDeclaredMethods()) {
                if (Modifier.isPublic(method.getModifiers())) {
                    assertNoJdbc(method, method.getGenericReturnType());
                    assertNoJdbc(method, method.getGenericParameterTypes());
                }
            }
            for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                if (Modifier.isPublic(constructor.getModifiers())) {
                    assertNoJdbc(constructor, constructor.getGenericParameterTypes());
                }
            }
        }
    }

    @Test
    void theSourceCheckSeesCodeButNotComments() {
        List<Pattern> doubles = List.of(Pattern.compile("\\bdouble\\b"));
        assertNull(forbiddenUse("/** Never a {@code double}. */ class A {} // double", doubles));
        assertEquals("\\bdouble\\b", forbiddenUse("class A { double d; }", doubles));
        assertNull(forbiddenUse("class A { long doubled; }", doubles));
    }

    private static void assertNotPublic(Method method) {
        assertFalse(Modifier.isPublic(method.getModifiers()), method + " must not be public");
    }

    private static void assertNoJdbc(Executable where, Type... types) {
        for (Type type : types) {
            assertFalse(type.getTypeName().contains("java.sql."), where + " exposes " + type.getTypeName());
        }
    }

    // The first forbidden pattern found in code, ignoring comments; the documentation may name them.
    private static String forbiddenUse(String source, List<Pattern> forbidden) {
        String code = source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
        for (Pattern pattern : forbidden) {
            if (pattern.matcher(code).find()) {
                return pattern.pattern();
            }
        }
        return null;
    }

    private static List<Path> javaFiles(Path folder) throws IOException {
        assertTrue(Files.isDirectory(folder), "run from the project root: " + folder.toAbsolutePath());
        try (Stream<Path> files = Files.walk(folder)) {
            return files.filter(f -> f.toString().endsWith(".java")).toList();
        }
    }
}
