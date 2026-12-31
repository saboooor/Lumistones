package ca.saboor.lumistones;

import org.bukkit.util.BoundingBox;
import java.util.Collection;

final class TravelRules {
    static final int WAYSTONE_NAME_LIMIT = 32;

    private TravelRules() {}
    static int cost(double distance, boolean crossWorld, double blocksPerLevel, int minimum, int maximum, int crossCost) {
        int max = Math.max(0, maximum);
        int min = Math.min(max, Math.max(0, minimum));
        return crossWorld ? Math.max(0, crossCost) : (int) Math.min(max, Math.max(min, Math.ceil(distance / Math.max(1, blocksPerLevel))));
    }
    /** Block-local collision boxes below a player centred on the landing block. */
    static boolean supportsLanding(Collection<BoundingBox> boxes) {
        boolean supported = false;
        for (BoundingBox box : boxes) {
            // A standard player is 0.6 blocks wide. Walls and fences can extend into the block above.
            if (box.getMaxY() > 1 && box.getMinX() < 0.8 && box.getMaxX() > 0.2
                    && box.getMinZ() < 0.8 && box.getMaxZ() > 0.2) return false;
            if (box.getMaxY() > 0 && box.getMinX() <= 0.5 && box.getMaxX() >= 0.5
                    && box.getMinZ() <= 0.5 && box.getMaxZ() >= 0.5) supported = true;
        }
        return supported;
    }
    static boolean tooClose(java.util.UUID world, int x, int y, int z, java.util.UUID otherWorld, int otherX, int otherY, int otherZ, int minimum) {
        if (minimum <= 0 || !world.equals(otherWorld)) return false;
        double dx = (double)x - otherX, dy = (double)y - otherY, dz = (double)z - otherZ;
        return dx * dx + dy * dy + dz * dz < (double)minimum * minimum;
    }
    static String cleanName(String value) {
        return cleanName(value, WAYSTONE_NAME_LIMIT);
    }
    static String cleanName(String value, int limit) {
        String name = value.replaceAll("[^\\p{L}\\p{N} _.-]", "").strip();
        if (name.length() <= limit) return name;
        // Splitting a supplementary letter leaves an unpaired surrogate that YAML cannot save.
        int end = Character.isLowSurrogate(name.charAt(limit)) ? limit - 1 : limit;
        return name.substring(0, end).stripTrailing();
    }
}
