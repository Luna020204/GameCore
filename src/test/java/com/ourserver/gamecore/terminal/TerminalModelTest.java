package com.ourserver.gamecore.terminal;

import org.bukkit.block.BlockFace;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalModelTest {

    private static final Map<BlockFace, Vector3f> DIRECTION = Map.of(
            BlockFace.NORTH, new Vector3f(0, 0, -1), BlockFace.SOUTH, new Vector3f(0, 0, 1),
            BlockFace.EAST, new Vector3f(1, 0, 0), BlockFace.WEST, new Vector3f(-1, 0, 0));

    @ParameterizedTest
    @EnumSource(value = BlockFace.class, names = {"NORTH", "EAST", "SOUTH", "WEST"})
    void theModelsFrontEndsUpFacingTheTerminalsFront(BlockFace front) {
        // How the 26.3 client draws an item display at yaw 0 (DisplayRenderer): the entity turns by
        // (180 - yaw) degrees about Y, then the transformation, then the item renderer turns by 180 degrees.
        Quaternionf client = new Quaternionf().rotationY((float) Math.toRadians(180 - 0))
                .mul(TerminalModel.rotation(front))
                .mul(new Quaternionf().rotationY((float) Math.PI));

        Vector3f modelFront = client.transform(new Vector3f(0, 0, 1));

        assertEquals(DIRECTION.get(front).x, modelFront.x, 1e-5, front.name());
        assertEquals(DIRECTION.get(front).z, modelFront.z, 1e-5, front.name());
        assertEquals(0, modelFront.y, 1e-5);
    }

    @Test
    void theTransformationOnlyTurnsAndScales() {
        Transformation transformation = TerminalModel.transformation(BlockFace.EAST);

        assertEquals(new Vector3f(), transformation.getTranslation(), "centred on the barrel");
        assertEquals(new Vector3f(TerminalModel.SCALE, TerminalModel.SCALE, TerminalModel.SCALE), transformation.getScale());
        assertTrue(TerminalModel.SCALE > 1f && TerminalModel.SCALE < 1.01f, "just outside the barrel, not visibly bigger");
        assertThrows(IllegalArgumentException.class, () -> TerminalModel.rotation(BlockFace.UP));
    }

    @Test
    void aPlacedTerminalFacesThePlayer() {
        assertEquals(BlockFace.SOUTH, TerminalModel.placedFront(BlockFace.NORTH), "a player looking north stands south of it");
        assertEquals(BlockFace.WEST, TerminalModel.placedFront(BlockFace.EAST));
        assertEquals(BlockFace.NORTH, TerminalModel.placedFront(BlockFace.SOUTH));
        assertEquals(BlockFace.EAST, TerminalModel.placedFront(BlockFace.WEST));
    }

    @Test
    void theFrontComesFromTheStoredValueThenTheBarrelThenADefault() {
        assertEquals(BlockFace.WEST, TerminalModel.front(Optional.of("WEST"), BlockFace.NORTH), "stored front wins");
        assertEquals(BlockFace.EAST, TerminalModel.front(Optional.of("east"), BlockFace.UP));
        assertEquals(BlockFace.NORTH, TerminalModel.front(Optional.empty(), BlockFace.NORTH), "an old terminal: its barrel facing");
        assertEquals(TerminalModel.DEFAULT_FRONT, TerminalModel.front(Optional.empty(), BlockFace.UP), "a barrel facing up");
        assertEquals(TerminalModel.DEFAULT_FRONT, TerminalModel.front(Optional.empty(), BlockFace.DOWN));
        assertEquals(BlockFace.NORTH, TerminalModel.front(Optional.of("UP"), BlockFace.NORTH), "a bad stored value is ignored");
        assertEquals(BlockFace.NORTH, TerminalModel.front(Optional.of("sideways"), BlockFace.NORTH));
    }

    @Test
    void theModelTakesTheBrightestOpenNeighbourBecauseTheBarrelInsideIsDark() {
        assertEquals(new TerminalModel.Light(12, 15), TerminalModel.light(List.of(
                new TerminalModel.Neighbour(false, 12, 4),
                new TerminalModel.Neighbour(false, 3, 15),
                new TerminalModel.Neighbour(true, 15, 15))), "a solid neighbour reports no light of its own");
        assertEquals(new TerminalModel.Light(0, 0), TerminalModel.light(List.of(new TerminalModel.Neighbour(true, 15, 15))));
        assertEquals(new TerminalModel.Light(0, 0), TerminalModel.light(List.of()));
        assertEquals(BlockFace.WEST, TerminalModel.lightSides(BlockFace.WEST).getFirst(), "the front is checked first");
    }

    @Test
    void onlyPlayersWithThePackLoadedSeeTheNeonLayer() {
        for (org.bukkit.event.player.PlayerResourcePackStatusEvent.Status status
                : org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.values()) {
            boolean loaded = status == org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED;
            assertEquals(loaded, TerminalModel.showsNeon(status), status.name());
            assertFalse(TerminalModel.showsNeon(status) && TerminalModel.hidesNeon(status), status.name());
        }
        assertTrue(TerminalModel.hidesNeon(org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.DECLINED));
        assertTrue(TerminalModel.hidesNeon(org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.FAILED_DOWNLOAD));
        assertTrue(TerminalModel.hidesNeon(org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.DISCARDED));
        assertFalse(TerminalModel.hidesNeon(org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.ACCEPTED),
                "still downloading: no change yet");
        assertFalse(TerminalModel.showsNeon(null), "no answer yet");
    }

    @Test
    void onJoinTheStoredStatusOnlyCountsWhenTheServerSendsAPack() {
        java.util.UUID pack = java.util.UUID.randomUUID();
        var loaded = org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED;

        assertTrue(TerminalModel.seesNeonOnJoin(Optional.of(pack), loaded), "accepted while joining, no event fired");
        assertFalse(TerminalModel.seesNeonOnJoin(Optional.empty(), loaded),
                "no server pack: a loaded status is some other plugin's pack, without the terminal models");
        assertFalse(TerminalModel.seesNeonOnJoin(Optional.of(pack),
                org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.DECLINED));
        assertFalse(TerminalModel.seesNeonOnJoin(Optional.of(pack), null), "no answer yet");
    }

    @Test
    void duringPlayOnlyAnswersAboutTheServerPackChangeTheNeonLayer() {
        java.util.UUID server = java.util.UUID.randomUUID();
        java.util.UUID other = java.util.UUID.randomUUID();
        var loaded = org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED;
        var declined = org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.DECLINED;
        var accepted = org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.ACCEPTED;

        assertEquals(TerminalModel.NeonAnswer.SHOW, TerminalModel.neonAnswer(Optional.of(server), server, loaded));
        assertEquals(TerminalModel.NeonAnswer.HIDE, TerminalModel.neonAnswer(Optional.of(server), server, declined));
        assertEquals(TerminalModel.NeonAnswer.IGNORE, TerminalModel.neonAnswer(Optional.of(server), server, accepted), "still downloading");
        assertEquals(TerminalModel.NeonAnswer.IGNORE, TerminalModel.neonAnswer(Optional.of(server), other, loaded),
                "another plugin's pack loading does not bring the models");
        assertEquals(TerminalModel.NeonAnswer.IGNORE, TerminalModel.neonAnswer(Optional.of(server), other, declined),
                "nor does declining another pack take them away");
        assertEquals(TerminalModel.NeonAnswer.IGNORE, TerminalModel.neonAnswer(Optional.empty(), other, loaded));
    }

    @Test
    void theNeonLayerHasAFixedFullBrightness() {
        assertEquals(new TerminalModel.Light(15, 15), TerminalModel.NEON_LIGHT, "the same by day and by night, no flicker");
        assertFalse(TerminalModel.NEON_KEY.equals(TerminalModel.MODEL_KEY));
    }

    @Test
    void theModelCanBeTurnedOff() {
        assertTrue(TerminalModel.enabled(key -> null));
        assertFalse(TerminalModel.enabled(Map.<String, Object>of(TerminalModel.ENABLED_KEY, false)::get));
        assertThrows(IllegalArgumentException.class, () -> TerminalModel.enabled(Map.<String, Object>of(TerminalModel.ENABLED_KEY, "no")::get));
    }
}
