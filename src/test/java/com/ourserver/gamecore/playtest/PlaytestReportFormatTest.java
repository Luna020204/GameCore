package com.ourserver.gamecore.playtest;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlaytestReportFormatTest {

    private static final long JOIN = 1_700_000_000_000L; // 2023-11-14T22:13:20Z
    private static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");

    @Test
    void elapsedTimesReadNaturally() {
        assertEquals("+0s", PlaytestReportFormat.elapsed(-5));
        assertEquals("+59s", PlaytestReportFormat.elapsed(59_999));
        assertEquals("+1m", PlaytestReportFormat.elapsed(60_000));
        assertEquals("+59m", PlaytestReportFormat.elapsed(3_599_999));
        assertEquals("+1h 00m", PlaytestReportFormat.elapsed(3_600_000));
        assertEquals("+2h 05m", PlaytestReportFormat.elapsed(7_500_000));
        assertEquals("+1d 3h", PlaytestReportFormat.elapsed(27 * 3_600_000L));
    }

    @Test
    void csvHasOneColumnPerMilestoneInWholeMinutes() {
        PlaytestRow row = new PlaytestRow(ALICE, "Alice", JOIN, Map.of(
                PlaytestMilestone.FIRST_CLAIM, JOIN + 4 * 60_000 + 59_000,
                PlaytestMilestone.AUTO_SALE, JOIN + 70 * 60_000));

        assertEquals("player_uuid,name,first_join_utc,first_claim_min,condensed_bone_meal_min,terminal_crafted_min,"
                        + "terminal_placed_min,manual_sale_min,auto_sale_min,claim_renewal_min\n"
                        + ALICE + ",\"Alice\",2023-11-14T22:13:20Z,4,,,,,70,\n",
                PlaytestReportFormat.csv(List.of(row)));
    }

    @Test
    void csvCellsAreQuotedAndNeverFormulas() {
        assertEquals("\"a\"\"b\"", PlaytestReportFormat.cell("a\"b"));
        assertEquals("\"'=1+1\"", PlaytestReportFormat.cell("=1+1"));
        assertEquals("\"Steve_1\"", PlaytestReportFormat.cell("Steve_1"));
    }

    @Test
    void chatShowsReachedAndMissingStepsAndCutsLongLists() {
        PlaytestRow alice = new PlaytestRow(ALICE, "Alice", JOIN, Map.of(PlaytestMilestone.FIRST_CLAIM, JOIN + 4 * 60_000));
        String line = PlainTextComponentSerializer.plainText().serialize(PlaytestCommand.line(alice));
        assertEquals("Alice joined 11-14 22:13 UTC: claim +4m condensed bone meal - terminal crafted - terminal placed -"
                + " /sell - auto-sale - renewal -", line);

        List<PlaytestRow> many = new ArrayList<>();
        for (int i = 0; i < PlaytestCommand.CHAT_LIMIT + 3; i++) {
            many.add(new PlaytestRow(UUID.randomUUID(), "P" + i, JOIN + i, Map.of()));
        }
        String chat = PlainTextComponentSerializer.plainText().serialize(PlaytestCommand.chat(many));
        assertTrue(chat.contains("P14 joined"));
        assertTrue(!chat.contains("P15 joined") && chat.endsWith("... and 3 more. Use /playtest csv for everyone."));
        assertTrue(PlainTextComponentSerializer.plainText().serialize(PlaytestCommand.chat(List.of())).endsWith("No players yet."));
    }
}
