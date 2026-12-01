package dev.netlab.cyberarena;

/** Inclusive, horizontal arena bounds split into two playable sides. */
public record ArenaRegion(int minX, int minZ, int maxX, int maxZ, Axis axis) {
    public enum Axis { AUTO, X, Z }
    public enum Side { A, B, OUTSIDE }

    public ArenaRegion {
        if (minX > maxX || minZ > maxZ) {
            throw new IllegalArgumentException("Region bounds must be normalized");
        }
        if (axis == null) throw new IllegalArgumentException("Split axis is required");
        axis = resolveAxis(minX, minZ, maxX, maxZ, axis);
        if (axis == Axis.X && width(minX, maxX) < 2 || axis == Axis.Z && depth(minZ, maxZ) < 2) {
            throw new IllegalArgumentException("Cannot split an axis of length 1");
        }
    }

    /** Normalize two inclusive X/Z corners and choose AUTO's split along the longer dimension. */
    public static ArenaRegion ofCorners(int x1, int z1, int x2, int z2, Axis axis) {
        return new ArenaRegion(Math.min(x1, x2), Math.min(z1, z2), Math.max(x1, x2), Math.max(z1, z2), axis);
    }

    public long width() { return width(minX, maxX); }
    public long depth() { return depth(minZ, maxZ); }
    public long area() { return Math.multiplyExact(width(), depth()); }

    public boolean contains(int x, int z) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    /** Returns A/B for an in-region point and OUTSIDE otherwise. A gets the lower-coordinate half. */
    public Side side(int x, int z) {
        if (!contains(x, z)) return Side.OUTSIDE;
        if (axis == Axis.X) {
            long split = (long) minX + width() / 2 - 1;
            return (long) x <= split ? Side.A : Side.B;
        }
        long split = (long) minZ + depth() / 2 - 1;
        return (long) z <= split ? Side.A : Side.B;
    }

    private static Axis resolveAxis(int minX, int minZ, int maxX, int maxZ, Axis requested) {
        if (requested != Axis.AUTO) return requested;
        // Inclusive lengths; ties consistently split along X.
        return width(minX, maxX) >= depth(minZ, maxZ) ? Axis.X : Axis.Z;
    }

    private static long width(int min, int max) { return (long) max - min + 1L; }
    private static long depth(int min, int max) { return (long) max - min + 1L; }
}
