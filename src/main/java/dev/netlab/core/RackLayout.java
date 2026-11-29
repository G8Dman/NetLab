package dev.netlab.core;

import java.util.List;

public final class RackLayout {
    public static final int BAY_COUNT = 3;
    public static final double SUPPLY_HEIGHT = .125;
    // The old bottom and top retain IDs 0 and 1 in saves and cable endpoints.
    public static final List<Integer> BOTTOM_TO_TOP = List.of(0, 2, 1);

    private RackLayout() {}

    public static double baseY(int bay) {
        return switch (bay) {
            case 0 -> .13;
            case 1 -> .685;
            case 2 -> .4075;
            default -> throw new IllegalArgumentException("Invalid rack bay " + bay);
        };
    }

    public static int bayAt(double y) {
        if (y < SUPPLY_HEIGHT) return -1;
        if (y < (baseY(0) + .25 + baseY(2)) / 2) return 0;
        if (y < (baseY(2) + .25 + baseY(1)) / 2) return 2;
        return 1;
    }
}
