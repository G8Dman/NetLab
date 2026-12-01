package dev.netlab.cyberarena;

import dev.netlab.NetLab;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(NetLab.ID)
@PrefixGameTestTemplate(false)
public final class ArenaMatchSmokeGameTests {
    private ArenaMatchSmokeGameTests() {}

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void preparationWallAttackCrossingAndReset(GameTestHelper h) {
        var level = h.getLevel();
        var origin = h.absolutePos(new BlockPos(1, 1, 1));
        int sx = Math.floorDiv(origin.getX(), 16) * 16;
        int sy = Math.floorDiv(origin.getY(), 16) * 16;
        int sz = Math.floorDiv(origin.getZ(), 16) * 16;
        int minX = sx + 2, maxX = sx + 10, y = origin.getY(), z = sz + 3;
        for (int x = minX; x <= maxX; x++) level.setBlock(new BlockPos(x, y - 1, z), Blocks.STONE.defaultBlockState(), 3);
        var min = new BlockPos(minX, y, sz + 2);
        var max = new BlockPos(maxX, y + 2, sz + 4);
        var map = ArenaMaps.ArenaMap.of("motion", level.dimension().location(), min, max, ArenaRegion.Axis.X);

        var first = h.makeMockServerPlayerInLevel();
        var second = h.makeMockServerPlayerInLevel();
        double returnAX = sx - 3.5, returnAZ = sz + 3.5;
        double returnBX = sx - 2.5, returnBZ = sz + 4.5;
        level.getChunk(BlockPos.containing(returnAX, y, returnAZ));
        level.getChunk(BlockPos.containing(returnBX, y, returnBZ));
        first.setPos(returnAX, y, returnAZ);
        second.setPos(returnBX, y, returnBZ);
        first.setOnGround(true);
        second.setOnGround(true);

        var match = ArenaMatchStore.get(level.getServer());
        expectIllegalState(match::pause, "pause rejected before a match");
        expectIllegalState(match::resume, "resume rejected before a match");
        match.create("motion", map);
        match.teamCreate("Red");
        match.teamCreate("Blue");
        match.size(1);
        match.enroll("Red", first);
        match.enroll("Blue", second);

        int redX = sx + 4, blueX = sx + 8;
        first.setPos(redX + .5, y, z + .5);
        second.setPos(blueX + .5, y, z + .5);
        match.spawn("Red", first);
        match.spawn("Blue", second);
        first.setPos(returnAX, y, returnAZ);
        second.setPos(returnBX, y, returnBZ);
        match.start();
        awaitPreparation(h, match, first, redX, blueX, y, z, returnAX, returnAZ, second, returnBX, returnBZ);
    }

    private static void awaitPreparation(GameTestHelper h, ArenaMatchStore match,
                                         net.minecraft.server.level.ServerPlayer first,
                                         int redX, int blueX, int y, int z,
                                         double returnAX, double returnAZ,
                                         net.minecraft.server.level.ServerPlayer second,
                                         double returnBX, double returnBZ) {
        h.runAfterDelay(1, () -> {
            if (match.state() != MatchClock.State.PREPARATION) {
                if (match.status().contains("Запуск прерван"))
                    throw new GameTestAssertException("match capture failed: " + match.status());
                awaitPreparation(h, match, first, redX, blueX, y, z, returnAX, returnAZ, second, returnBX, returnBZ);
                return;
            }
            require(first.blockPosition().getX() == redX && second.blockPosition().getX() == blueX,
                    "successful start moves both registered test players to their team spawns");
            first.setPos(blueX + .5, y, z + .5);
            match.playerTick(first);
            require(first.blockPosition().getX() == redX,
                    "PREPARATION returns a player who crosses the virtual wall to the last legal point");

            match.next();
            first.setPos(blueX + .5, y, z + .5);
            match.playerTick(first);
            require(first.blockPosition().getX() == blueX,
                    "ATTACK allows crossing the former team wall while inside arena bounds");

            match.reset();
            awaitReset(h, match, first, second, returnAX, returnAZ, returnBX, returnBZ);
        });
    }

    private static void awaitReset(GameTestHelper h, ArenaMatchStore match,
                                   net.minecraft.server.level.ServerPlayer first,
                                   net.minecraft.server.level.ServerPlayer second,
                                   double returnAX, double returnAZ, double returnBX, double returnBZ) {
        h.runAfterDelay(1, () -> {
            if (match.state() != MatchClock.State.IDLE) {
                if (match.status().contains("Восстановление приостановлено"))
                    throw new GameTestAssertException("match reset failed: " + match.status());
                awaitReset(h, match, first, second, returnAX, returnAZ, returnBX, returnBZ);
                return;
            }
            require(Math.abs(first.getX() - returnAX) < .01 && Math.abs(first.getZ() - returnAZ) < .01,
                    "reset returns the first participant to their pre-match position");
            require(Math.abs(second.getX() - returnBX) < .01 && Math.abs(second.getZ() - returnBZ) < .01,
                    "reset returns the second participant to their pre-match position");
            h.succeed();
        });
    }

    private static void expectIllegalState(Runnable action, String label) {
        try { action.run(); }
        catch (IllegalStateException expected) { return; }
        throw new GameTestAssertException(label);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new GameTestAssertException(message);
    }
}
