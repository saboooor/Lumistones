package ca.saboor.lumistones;

import java.util.*;

/** Server-thread spatial lookup. Buckets hold IDs so edits always use the latest stone record. */
final class StoneIndex {
    private record ChunkKey(UUID world, int x, int z) {
        static ChunkKey of(Stone stone) { return new ChunkKey(stone.world(), stone.x() >> 4, stone.z() >> 4); }
    }

    private final Map<UUID, Stone> stones = new LinkedHashMap<>();
    private final Map<ChunkKey, Set<UUID>> chunks = new HashMap<>();

    // Preserve insertion order for menus and saves. Route all mutations through put/remove,
    // including Map defaults like putIfAbsent, and prevent changes via the collection views.
    final Map<UUID, Stone> byId = new AbstractMap<>() {
        private final Map<UUID, Stone> view = Collections.unmodifiableMap(stones);

        @Override public Stone get(Object id) { return stones.get(id); }
        @Override public boolean containsKey(Object id) { return stones.containsKey(id); }
        @Override public Set<Entry<UUID, Stone>> entrySet() { return view.entrySet(); }
        @Override public Collection<Stone> values() { return view.values(); }

        @Override public Stone put(UUID id, Stone stone) {
            if (!stone.id().equals(id)) throw new IllegalArgumentException("Mismatched stone ID");
            Stone previous = stones.put(id, stone);
            ChunkKey key = ChunkKey.of(stone);
            if (previous == null || !ChunkKey.of(previous).equals(key)) {
                if (previous != null) unindex(previous);
                chunks.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).add(id);
            }
            return previous;
        }

        @Override public Stone remove(Object id) {
            Stone removed = stones.remove(id);
            if (removed != null) unindex(removed);
            return removed;
        }

        @Override public void clear() {
            stones.clear();
            chunks.clear();
        }
    };

    private void unindex(Stone stone) {
        ChunkKey key = ChunkKey.of(stone);
        Set<UUID> ids = chunks.get(key);
        ids.remove(stone.id());
        if (ids.isEmpty()) chunks.remove(key);
    }

    private Set<UUID> ids(UUID world, int chunkX, int chunkZ) {
        return chunks.getOrDefault(new ChunkKey(world, chunkX, chunkZ), Set.of());
    }

    List<Stone> inChunk(UUID world, int chunkX, int chunkZ) {
        var ids = ids(world, chunkX, chunkZ);
        return ids.isEmpty() ? List.of() : ids.stream().map(stones::get).toList();
    }

    Stone at(UUID world, int x, int y, int z, boolean anchorsOnly) {
        for (UUID id : ids(world, x >> 4, z >> 4)) {
            Stone stone = stones.get(id);
            if (stone.x() != x || stone.z() != z || y < stone.y()) continue;
            int height = anchorsOnly ? stone.anchorHeight() : Math.max(3, stone.anchorHeight());
            if (y < stone.y() + height) return stone;
        }
        return null;
    }

    boolean tooClose(UUID world, int x, int y, int z, int minimum, Collection<Stone> pending) {
        if (minimum <= 0) return false;
        for (Stone stone : pending) if (near(stone, world, x, y, z, minimum)) return true;

        int minX = (int) (((long) x - minimum) >> 4), maxX = (int) (((long) x + minimum) >> 4);
        int minZ = (int) (((long) z - minimum) >> 4), maxZ = (int) (((long) z + minimum) >> 4);
        // For a small registry or a huge configured distance, avoid iterating empty chunks.
        if ((long) (maxX - minX + 1) * (maxZ - minZ + 1) >= stones.size()) {
            for (Stone stone : stones.values()) if (near(stone, world, x, y, z, minimum)) return true;
        } else {
            for (int cx = minX; cx <= maxX; cx++) for (int cz = minZ; cz <= maxZ; cz++) {
                for (UUID id : ids(world, cx, cz)) if (near(stones.get(id), world, x, y, z, minimum)) return true;
            }
        }
        return false;
    }

    private static boolean near(Stone stone, UUID world, int x, int y, int z, int minimum) {
        return TravelRules.tooClose(stone.world(), stone.x(), stone.y(), stone.z(), world, x, y, z, minimum);
    }
}
