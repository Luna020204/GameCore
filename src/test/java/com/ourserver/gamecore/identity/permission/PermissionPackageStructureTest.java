package com.ourserver.gamecore.identity.permission;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keeps the permission check synchronous and free of database and account dependencies. */
class PermissionPackageStructureTest {

    private static final Path SOURCES = Path.of("src/main/java/com/ourserver/gamecore/identity/permission");

    private static final List<Class<?>> PUBLIC_API = List.of(PermissionService.class, PermissionPolicy.class,
            PermissionRegistry.class, PermissionRegistry.Builder.class, PermissionAction.class, PermissionTarget.class,
            PermissionContext.class, PermissionDecision.class, PermissionDecision.Allow.class,
            PermissionDecision.Deny.class, DenialReason.class, PermissionPolicyProvider.class);

    @Test
    void publicApiNeitherReturnsNorTakesFutures() {
        for (Class<?> type : PUBLIC_API) {
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                assertFalse(isAsync(method.getReturnType()), method + " returns an asynchronous type");
                for (Class<?> parameter : method.getParameterTypes()) {
                    assertFalse(isAsync(parameter), method + " takes an asynchronous type");
                }
                for (Type generic : method.getGenericParameterTypes()) {
                    assertFalse(generic.getTypeName().contains("Future") || generic.getTypeName().contains("CompletionStage"),
                            method + " takes " + generic);
                }
            }
        }
    }

    @Test
    void sourcesDoNotUseTheDatabaseOrAccounts() throws IOException {
        assertTrue(Files.isDirectory(SOURCES), "run from the project root: " + SOURCES.toAbsolutePath());
        try (Stream<Path> files = Files.list(SOURCES)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String forbidden = forbiddenUse(Files.readString(file));
                assertTrue(forbidden == null, file.getFileName() + " uses " + forbidden);
            }
        }
    }

    @Test
    void theSourceCheckSeesCodeButNotDocumentation() {
        assertTrue(forbiddenUse("/** Never call DatabaseManager.submit here. */ class A {} // CompletableFuture") == null);
        assertTrue("com.ourserver.gamecore.database".equals(
                forbiddenUse("import com.ourserver.gamecore.database.DatabaseManager;")));
        assertTrue("CompletableFuture".equals(forbiddenUse("class A { CompletableFuture<Void> f; }")));
    }

    // The first forbidden name used in code, ignoring comments; the documentation may name them.
    private static String forbiddenUse(String source) {
        String code = source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
        for (String forbidden : List.of("com.ourserver.gamecore.database", "PlayerAccountService",
                "DatabaseManager", "CompletableFuture", "CompletionStage", "java.util.concurrent.Future",
                "org.bukkit.Bukkit", "org.bukkit.World", "org.bukkit.entity.Player")) {
            if (code.contains(forbidden)) {
                return forbidden;
            }
        }
        return null;
    }

    private static boolean isAsync(Class<?> type) {
        return Future.class.isAssignableFrom(type) || CompletionStage.class.isAssignableFrom(type);
    }
}
