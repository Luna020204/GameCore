package com.ourserver.gamecore.preflight;

import com.ourserver.gamecore.admin.AutoSellSwitch;
import com.ourserver.gamecore.economy.MarketSettings;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Reading the newest scheduled backup's age from the backup folder. */
class NewestBackupAgeTest {

    private static final long NOW = 1_800_000_000_000L;

    @TempDir
    Path folder;

    private PreflightCommand command() {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> null);
        return new PreflightCommand(plugin, MarketSettings.NONE, new AutoSellSwitch(false), Optional.empty(), folder, false);
    }

    private void file(String name, long ageMinutes) throws Exception {
        Path file = Files.writeString(folder.resolve(name), "x");
        Files.setLastModifiedTime(file, FileTime.fromMillis(NOW - ageMinutes * 60_000));
    }

    @Test
    void theNewestScheduledCopyCountsAndOthersAreIgnored() throws Exception {
        file("gamecore-20261121T220000Z.db", 90);
        file("gamecore-20261121T230000Z.db", 30);
        file("premigration-v7-20261121T235900Z.db", 1);
        file("notes.txt", 0);

        assertEquals(Optional.of(Duration.ofMinutes(30)), command().newestBackupAge(folder, NOW));
    }

    @Test
    void aMissingOrEmptyFolderHasNoCopy() throws Exception {
        assertEquals(Optional.empty(), command().newestBackupAge(folder, NOW));
        assertEquals(Optional.empty(), command().newestBackupAge(folder.resolve("missing"), NOW));
    }
}
