package net.runelite.client.plugins.custom.customvorkath;

import net.runelite.api.Actor;
import net.runelite.api.NPC;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.plugins.microbot.api.npc.models.Rs2NpcModel;
import net.runelite.client.plugins.microbot.util.magic.Rs2Magic;
import net.runelite.client.plugins.custom.customvorkath.enums.Teleport;
import net.runelite.client.plugins.skillcalculator.skills.MagicAction;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class CustomVorkathScriptTest {

    @Test
    void crumbleUndeadIsCastOnTheLegacyNpcModelOfTheSpawn() {
        NPC npc = mock(NPC.class);
        Rs2NpcModel spawn = mock(Rs2NpcModel.class);
        when(spawn.getNpc()).thenReturn(npc);

        try (MockedStatic<Rs2Magic> magic = mockStatic(Rs2Magic.class)) {
            magic.when(() -> Rs2Magic.castOn(eq(MagicAction.CRUMBLE_UNDEAD), argThat((Actor actor) ->
                    actor instanceof net.runelite.client.plugins.microbot.util.npc.Rs2NpcModel
                            && ((net.runelite.client.plugins.microbot.util.npc.Rs2NpcModel) actor).getRuneliteNpc() == npc)))
                    .thenReturn(true);

            assertTrue(CustomVorkathScript.castCrumbleUndead(spawn));
        }
    }

    @Test
    void crumbleUndeadIsNotCastWithoutAnNpc() {
        try (MockedStatic<Rs2Magic> magic = mockStatic(Rs2Magic.class)) {
            assertFalse(CustomVorkathScript.castCrumbleUndead(null));
            assertFalse(CustomVorkathScript.castCrumbleUndead(mock(Rs2NpcModel.class)));
            magic.verifyNoInteractions();
        }
    }

    @Test
    void deathDuringTheFightGoesToDeadWalk() {
        assertEquals(State.DEAD_WALK, CustomVorkathScript.stateAfterDeath(State.PREPARE_FIGHT));
        assertEquals(State.DEAD_WALK, CustomVorkathScript.stateAfterDeath(State.FIGHT_VORKATH));
        assertEquals(State.DEAD_WALK, CustomVorkathScript.stateAfterDeath(State.ZOMBIE_SPAWN));
        assertEquals(State.DEAD_WALK, CustomVorkathScript.stateAfterDeath(State.ACID));
        assertEquals(State.DEAD_WALK, CustomVorkathScript.stateAfterDeath(State.LOOT_ITEMS));
    }

    private static final WorldPoint VORKATH = new WorldPoint(2269, 4062, 0);

    @Test
    void wooxWalkFromTheLaneGoesToTheFarEndInsteadOfStandingStill() {
        CustomVorkathScript script = new CustomVorkathScript(null);

        assertEquals(new WorldPoint(2274, 4054, 0), script.wooxWalkTarget(VORKATH, new WorldPoint(2270, 4054, 0), null));
        assertEquals(new WorldPoint(2270, 4054, 0), script.wooxWalkTarget(VORKATH, new WorldPoint(2274, 4055, 0), null));
    }

    @Test
    void wooxWalkKeepsTheCurrentTargetWhileWalkingTheLane() {
        CustomVorkathScript script = new CustomVorkathScript(null);
        WorldPoint west = new WorldPoint(2270, 4054, 0);

        assertEquals(west, script.wooxWalkTarget(VORKATH, new WorldPoint(2272, 4054, 0), west));
    }

    @Test
    void wooxWalkNeverCrossesAcidInTheLane() {
        CustomVorkathScript script = new CustomVorkathScript(null);
        script.getAcidPools().add(new WorldPoint(2274, 4054, 0));

        assertEquals(new WorldPoint(2270, 4054, 0), script.wooxWalkTarget(VORKATH, new WorldPoint(2272, 4054, 0), new WorldPoint(2274, 4054, 0)));
    }

    @Test
    void acidPredictedBeforeThePhaseStartsStillSteersTheWalk() {
        CustomVorkathScript script = new CustomVorkathScript(null);
        script.getAcidPools().add(new WorldPoint(2274, 4054, 0));

        script.resetAcidWalk();

        assertTrue(script.getAcidPools().contains(new WorldPoint(2274, 4054, 0)));
        assertEquals(new WorldPoint(2270, 4054, 0), script.wooxWalkTarget(VORKATH, new WorldPoint(2272, 4054, 0), null));
    }

    @Test
    void standingOnAcidInTheLaneWalksToASafeTile() {
        CustomVorkathScript script = new CustomVorkathScript(null);
        script.getAcidPools().add(new WorldPoint(2270, 4054, 0));

        assertEquals(new WorldPoint(2271, 4054, 0), script.wooxWalkTarget(VORKATH, new WorldPoint(2270, 4054, 0), null));
    }

    @Test
    void standingOnAcidThatSplitsTheLaneWalksToALongerRunOffTheLane() {
        CustomVorkathScript script = new CustomVorkathScript(null);
        script.getAcidPools().add(new WorldPoint(2272, 4054, 0));
        script.getAcidPools().add(new WorldPoint(2271, 4055, 0));

        assertEquals(new WorldPoint(2272, 4056, 0), script.wooxWalkTarget(VORKATH, new WorldPoint(2272, 4054, 0), null));
    }

    @Test
    void shortSafeRunIsNotLeftByWalkingThroughAcid() {
        CustomVorkathScript script = new CustomVorkathScript(null);
        script.getAcidPools().add(new WorldPoint(2271, 4055, 0));
        script.getAcidPools().add(new WorldPoint(2270, 4056, 0));

        assertEquals(new WorldPoint(2270, 4054, 0), script.wooxWalkTarget(VORKATH, new WorldPoint(2270, 4054, 0), null));
    }

    @Test
    void shortSafeRunInTheLaneMovesToALongerRunInsteadOfCyclingThreeTiles() {
        CustomVorkathScript script = new CustomVorkathScript(null);
        script.getAcidPools().add(new WorldPoint(2273, 4054, 0));

        assertEquals(new WorldPoint(2272, 4056, 0), script.wooxWalkTarget(VORKATH, new WorldPoint(2272, 4054, 0), null));
        assertEquals(new WorldPoint(2271, 4056, 0), script.wooxWalkTarget(VORKATH, new WorldPoint(2271, 4055, 0), null));
    }

    @Test
    void wooxWalkKeepsWalkingTheLongerRunItMovedTo() {
        CustomVorkathScript script = new CustomVorkathScript(null);
        script.getAcidPools().add(new WorldPoint(2273, 4054, 0));

        assertEquals(new WorldPoint(2274, 4056, 0), script.wooxWalkTarget(VORKATH, new WorldPoint(2270, 4056, 0), null));
        assertEquals(new WorldPoint(2270, 4056, 0), script.wooxWalkTarget(VORKATH, new WorldPoint(2272, 4056, 0), new WorldPoint(2270, 4056, 0)));
    }

    @Test
    void shortSafeRunIsStillWalkedWhenNoLongerRunExists() {
        CustomVorkathScript script = new CustomVorkathScript(null);
        for (int y = 4054; y <= 4059; y++) {
            script.getAcidPools().add(new WorldPoint(2273, y, 0));
        }

        assertEquals(new WorldPoint(2270, 4054, 0), script.wooxWalkTarget(VORKATH, new WorldPoint(2272, 4054, 0), null));
    }

    @Test
    void acidPhaseAttacksOnlyFromALongSafeRunInTheLane() {
        CustomVorkathScript script = new CustomVorkathScript(null);

        assertTrue(script.canAttackDuringAcid(VORKATH, new WorldPoint(2270, 4054, 0)));
        assertFalse(script.canAttackDuringAcid(VORKATH, new WorldPoint(2270, 4056, 0)));

        script.getAcidPools().add(new WorldPoint(2273, 4054, 0));

        assertFalse(script.canAttackDuringAcid(VORKATH, new WorldPoint(2270, 4054, 0)));
        assertEquals(3, script.safeRunLength(VORKATH, new WorldPoint(2270, 4054, 0)));
    }

    @Test
    void teleportAwayNeedsTheConfiguredTeleportCarried() {
        assertFalse(CustomVorkathScript.canTeleportAway(Teleport.VARROCK_TAB, name -> false, true));
        assertTrue(CustomVorkathScript.canTeleportAway(Teleport.VARROCK_TAB, "Varrock teleport"::equals, false));
        assertFalse(CustomVorkathScript.canTeleportAway(Teleport.CRAFTING_CAPE, "Varrock teleport"::equals, true));
        assertTrue(CustomVorkathScript.canTeleportAway(Teleport.CRAFTING_CAPE, "crafting cape"::equals, false));
        assertTrue(CustomVorkathScript.canTeleportAway(Teleport.JEWELLERY_BOX, name -> false, true));
        assertTrue(CustomVorkathScript.canTeleportAway(Teleport.JEWELLERY_BOX, "Teleport to house"::equals, false));
        assertFalse(CustomVorkathScript.canTeleportAway(Teleport.JEWELLERY_BOX, name -> false, false));
    }

    @Test
    void missingTeleportMessageNamesTheSettingAndTheSetup() {
        String message = CustomVorkathScript.noTeleportAwayMessage(Teleport.VARROCK_TAB);

        assertTrue(message.contains("'Teleport' setting is Varrock teleport"));
        assertTrue(message.contains("Varrock teleport tabs"));
        assertTrue(message.contains("'vorkath' inventory setup"));
        assertTrue(CustomVorkathScript.noTeleportAwayMessage(Teleport.CRAFTING_CAPE).contains("but you do not have a crafting cape, so"));
        assertTrue(CustomVorkathScript.noTeleportAwayMessage(Teleport.JEWELLERY_BOX).contains("40 Magic to cast Teleport to House"));
    }

    @Test
    void missingTeleportMidFightMessageSaysTheScriptKeepsFighting() {
        String message = CustomVorkathScript.noTeleportMidFightMessage(Teleport.VARROCK_TAB);

        assertTrue(message.contains("you do not have Varrock teleport tabs"));
        assertTrue(message.contains("keep fighting"));
        assertTrue(message.contains("Do not stop the script now"));
        assertFalse(message.contains("start the script again"));
    }

    @Test
    void safeTileIsReachedWithoutWalkingThroughAcid() {
        CustomVorkathScript script = new CustomVorkathScript(null);
        script.getAcidPools().add(new WorldPoint(2272, 4056, 0));

        assertFalse(script.isPathSafe(new WorldPoint(2272, 4058, 0), new WorldPoint(2272, 4054, 0)));
        assertTrue(script.isPathSafe(new WorldPoint(2272, 4058, 0), new WorldPoint(2270, 4054, 0)));
        assertEquals(new WorldPoint(2271, 4054, 0), script.findSafeTile(VORKATH, new WorldPoint(2272, 4058, 0)));
    }

    @Test
    void deadWalkWithPohInRellekkaWithdrawsAHouseTabInsteadOfLoopingForRellekkaTabs() {
        assertEquals("Teleport to house", CustomVorkathScript.deadWalkTeleportItem(true, "Teleport to house"::equals));
        assertEquals("Teleport to house", CustomVorkathScript.deadWalkTeleportItem(true, name -> true));
    }

    @Test
    void deadWalkFallsBackToRellekkaTabs() {
        assertEquals("Rellekka teleport", CustomVorkathScript.deadWalkTeleportItem(true, "Rellekka teleport"::equals));
        assertEquals("Rellekka teleport", CustomVorkathScript.deadWalkTeleportItem(false, name -> true));
    }

    @Test
    void deadWalkWithoutAnyRellekkaTeleportInTheBankHasNothingToWithdraw() {
        assertNull(CustomVorkathScript.deadWalkTeleportItem(true, name -> false));
        assertNull(CustomVorkathScript.deadWalkTeleportItem(false, "Teleport to house"::equals));
    }

    @Test
    void noRellekkaTeleportStopMessageNamesThePohSettingAsThePanelShowsIt() throws NoSuchMethodException {
        String label = CustomVorkathConfig.class.getMethod("pohInRellekka").getAnnotation(ConfigItem.class).name();

        assertTrue(CustomVorkathScript.NO_RELLEKKA_TELEPORT_MESSAGE.contains("'" + label + "'"));
        assertTrue(CustomVorkathScript.NO_RELLEKKA_TELEPORT_MESSAGE.contains("start the script again at a bank"));
    }

    @Test
    void firebombSideStepGoesTwoTilesToTheChosenSide() {
        WorldPoint player = new WorldPoint(2273, 4057, 0);

        assertEquals(new WorldPoint(2271, 4057, 0), CustomVorkathScript.sideStepTile(player, true, tile -> true));
        assertEquals(new WorldPoint(2275, 4057, 0), CustomVorkathScript.sideStepTile(player, false, tile -> true));
    }

    @Test
    void firebombSideStepAvoidsABlockedTile() {
        WorldPoint player = new WorldPoint(2273, 4057, 0);
        WorldPoint west = new WorldPoint(2271, 4057, 0);

        assertEquals(new WorldPoint(2275, 4057, 0), CustomVorkathScript.sideStepTile(player, true, tile -> !tile.equals(west)));
        assertEquals(west, CustomVorkathScript.sideStepTile(player, true, tile -> false));
    }

    @Test
    void deathAwayFromVorkathKeepsTheCurrentState() {
        assertEquals(State.BANKING, CustomVorkathScript.stateAfterDeath(State.BANKING));
        assertEquals(State.DEAD_WALK, CustomVorkathScript.stateAfterDeath(State.DEAD_WALK));
        assertEquals(State.TELEPORT_AWAY, CustomVorkathScript.stateAfterDeath(State.TELEPORT_AWAY));
    }

    @Test
    void distanceToVorkathMeasuresToHisNearestTile() {
        WorldPoint vorkath = new WorldPoint(100, 100, 0);
        // The south row of the normal acid walk is SW y - 8
        assertEquals(8, CustomVorkathScript.distanceToVorkath(vorkath, new WorldPoint(103, 92, 0)));
        // Diagonal off his SE corner (106, 100): the larger axis counts
        assertEquals(8, CustomVorkathScript.distanceToVorkath(vorkath, new WorldPoint(109, 92, 0)));
        assertEquals(0, CustomVorkathScript.distanceToVorkath(vorkath, new WorldPoint(106, 106, 0)));
    }

    @Test
    public void sideStepNeverLandsNearTheFirebombTarget() {
        WorldPoint target = new WorldPoint(13057, 13561, 0);
        // Already dodged east: the west step would go back onto the target, so keep going east
        WorldPoint player = new WorldPoint(13059, 13561, 0);
        assertEquals(new WorldPoint(13061, 13561, 0), CustomVorkathScript.sideStepTile(player, target, true, tile -> true));
        WorldPoint fresh = new WorldPoint(13057, 13561, 0);
        assertEquals(new WorldPoint(13055, 13561, 0), CustomVorkathScript.sideStepTile(fresh, target, true, tile -> true));
    }
}
