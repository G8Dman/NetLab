package dev.netlab;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;

/** Cable endpoints use real block positions; the simulation also needs a separate ID per bay. */
final class RackAddress {
    private static final int OFFSET = 1024;

    private RackAddress() {}

    static long id(BlockPos pos, int bay) {
        return switch (bay) {
            case 0 -> pos.asLong();
            case 1 -> pos.below(OFFSET).asLong();
            case 2 -> pos.above(OFFSET).asLong();
            default -> throw new IllegalArgumentException("Invalid rack bay " + bay);
        };
    }

    record Address(BlockPos pos, int bay) {}

    static Address decode(LevelHeightAccessor level, long id) {
        var pos = BlockPos.of(id);
        if (pos.getY() < level.getMinBuildHeight()) return new Address(pos.above(OFFSET), 1);
        if (pos.getY() >= level.getMaxBuildHeight()) return new Address(pos.below(OFFSET), 2);
        return new Address(pos, 0);
    }
}
