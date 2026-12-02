package dev.netlab.cyberarena;

import dev.netlab.NetLab;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.core.Direction;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.util.UUID;

@GameTestHolder(NetLab.ID)
@PrefixGameTestTemplate(false)
public final class ArenaTerrainSmokeGameTests {
    private ArenaTerrainSmokeGameTests() {}

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void oneAndTwoBatchTerrainRoundTrip(GameTestHelper h) {
        var level = h.getLevel();
        var origin = h.absolutePos(new BlockPos(1, 1, 1));
        int sx = Math.floorDiv(origin.getX(), 16) * 16;
        int sy = Math.floorDiv(origin.getY(), 16) * 16;
        int sz = Math.floorDiv(origin.getZ(), 16) * 16;
        String suffix = UUID.randomUUID().toString().replace("-", "");

        var oneMin = new BlockPos(sx + 2, sy + 2, sz + 2);
        var oneMax = new BlockPos(sx + 4, sy + 4, sz + 4);
        var oneStone = oneMin;
        var oneChest = oneMin.offset(1, 1, 1);
        var oneMarker = oneMax.offset(1, 0, 0);
        var oneSwitch = oneMax;
        setFixture(level, oneSwitch, NetLab.SWITCH.get().defaultBlockState());
        var originalSwitch = (dev.netlab.DeviceEntity) level.getBlockEntity(oneSwitch);
        originalSwitch.device.hostname = "ctf-before";
        require(!dev.netlab.MemoryCards.present(originalSwitch.device), "fixture switch uses only its live configuration");
        setFixture(level, oneStone, Blocks.STONE.defaultBlockState());
        placeChest(level, oneChest, Items.DIAMOND, 3);
        setFixture(level, oneMarker, Blocks.DIRT.defaultBlockState());
        var oneMap = ArenaMaps.ArenaMap.of("onebatch", level.dimension().location(), oneMin, oneMax, ArenaRegion.Axis.AUTO);
        String oneId = "one" + suffix;
        capture(h, oneMap, oneId, progress -> {
            require(progress.totalBatches() == 1 && progress.completedBatches() == 1,
                    "single-section snapshot completes in one durable batch");
            setFixture(level, oneStone, Blocks.DIRT.defaultBlockState());
            setFixture(level, oneSwitch, Blocks.AIR.defaultBlockState());
            placeChest(level, oneChest, Items.COAL, 11);
            setFixture(level, oneMarker, Blocks.GOLD_BLOCK.defaultBlockState());
            restore(h, level, oneId, 1, () -> {
                require(level.getBlockState(oneStone).is(Blocks.STONE), "one-batch restore returns the stone block");
                require(chestHas(level, oneChest, Items.DIAMOND, 3), "one-batch restore returns chest inventory NBT");
                require(level.getBlockState(oneMarker).is(Blocks.GOLD_BLOCK), "restore leaves the outside marker changed");
                require(level.getBlockEntity(oneSwitch) instanceof dev.netlab.DeviceEntity restored
                                && restored.device.hostname.equals("ctf-before"),
                        "arena reset recovers the original cardless switch running configuration");

                var twoMin = new BlockPos(sx + 15, sy + 2, sz + 2);
                var twoMax = new BlockPos(sx + 16, sy + 2, sz + 2);
                var twoStone = twoMin;
                var twoChest = twoMax;
                var twoMarker = new BlockPos(sx + 17, sy + 2, sz + 2);
                level.getChunk(twoMin);
                level.getChunk(twoMax);
                setFixture(level, twoStone, Blocks.STONE.defaultBlockState());
                placeChest(level, twoChest, Items.EMERALD, 5);
                setFixture(level, twoMarker, Blocks.DIRT.defaultBlockState());
                var twoMap = ArenaMaps.ArenaMap.of("twobatch", level.dimension().location(), twoMin, twoMax, ArenaRegion.Axis.X);
                String twoId = UUID.randomUUID().toString();
                capture(h, twoMap, twoId, secondProgress -> {
                    require(secondProgress.totalBatches() == 2 && secondProgress.completedBatches() == 2,
                            "cross-section snapshot completes in two batches");
                    setFixture(level, twoStone, Blocks.DIRT.defaultBlockState());
                    setFixture(level, twoChest, Blocks.BARREL.defaultBlockState());
                    setFixture(level, twoMarker, Blocks.GOLD_BLOCK.defaultBlockState());
                    restore(h, level, twoId, 2, () -> {
                        require(level.getBlockState(twoStone).is(Blocks.STONE), "two-batch restore returns stone");
                        require(level.getBlockState(twoChest).is(Blocks.CHEST), "two-batch restore recreates chest block entity");
                        require(chestHas(level, twoChest, Items.EMERALD, 5), "two-batch restore returns chest NBT");
                        require(level.getBlockState(twoMarker).is(Blocks.GOLD_BLOCK), "two-batch restore preserves outside marker");
                        h.succeed();
                    });
                });
            });
        });
    }

    private static void capture(GameTestHelper h, ArenaMaps.ArenaMap map, String id,
                                java.util.function.Consumer<ArenaTerrain.Progress> done) {
        try {
            var capture = ArenaTerrain.beginCapture(h.getLevel(), map, id);
            stepCapture(h, capture, done);
        } catch (IOException error) {
            throw new GameTestAssertException("beginCapture failed: " + error);
        }
    }

    private static void stepCapture(GameTestHelper h, ArenaTerrain.Capture capture,
                                    java.util.function.Consumer<ArenaTerrain.Progress> done) {
        h.runAfterDelay(1, () -> {
            try {
                var progress = capture.step();
                require(progress.status() != ArenaTerrain.Status.WAITING_FOR_CHUNK,
                        "capture chunk is loaded before stepping: " + progress.waitingFor());
                if (progress.complete()) done.accept(progress);
                else stepCapture(h, capture, done);
            } catch (IOException error) {
                throw new GameTestAssertException("capture step failed: " + error);
            }
        });
    }

    private static void restore(GameTestHelper h, net.minecraft.server.level.ServerLevel level,
                                String id, int expectedBatches, Runnable done) {
        try {
            var backup = ArenaTerrain.open(level, id).orElseThrow(() -> new IOException("snapshot not found"));
            var restore = ArenaTerrain.beginRestore(level, backup);
            stepRestore(h, restore, expectedBatches, done);
        } catch (IOException error) {
            throw new GameTestAssertException("beginRestore failed for " + id + ": " + error);
        }
    }

    private static void stepRestore(GameTestHelper h, ArenaTerrain.Restore restore, int expectedBatches, Runnable done) {
        h.runAfterDelay(1, () -> {
            try {
                var progress = restore.step();
                require(progress.status() != ArenaTerrain.Status.WAITING_FOR_CHUNK,
                        "restore chunk is loaded before stepping: " + progress.waitingFor());
                if (progress.complete()) {
                    require(progress.completedBatches() == expectedBatches, "restore batch count matches snapshot");
                    done.run();
                } else stepRestore(h, restore, expectedBatches, done);
            } catch (IOException error) {
                throw new GameTestAssertException("restore step failed: " + error);
            }
        });
    }

    private static void setFixture(net.minecraft.server.level.ServerLevel level, BlockPos pos,
                                   net.minecraft.world.level.block.state.BlockState state) {
        level.setBlock(pos, state, 3);
    }

    private static void placeChest(net.minecraft.server.level.ServerLevel level, BlockPos pos,
                                   net.minecraft.world.item.Item item, int count) {
        level.setBlock(pos, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH), 3);
        var chest = (ChestBlockEntity) level.getBlockEntity(pos);
        if (chest == null) throw new GameTestAssertException("Chest block entity did not create");
        chest.setItem(0, new ItemStack(item, count));
        chest.setChanged();
    }

    private static boolean chestHas(net.minecraft.server.level.ServerLevel level, BlockPos pos,
                                    net.minecraft.world.item.Item item, int count) {
        var chest = level.getBlockEntity(pos);
        if (!(chest instanceof ChestBlockEntity inventory)) return false;
        var stack = inventory.getItem(0);
        return stack.is(item) && stack.getCount() == count;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new GameTestAssertException(message);
    }
}
