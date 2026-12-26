package ca.saboor.lumistones;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StoneIndexTest {
    private final UUID world = new UUID(1, 2), other = new UUID(3, 4);
    private final StoneIndex index = new StoneIndex();

    private Stone stone(int id, UUID world, int x, int y, int z, int height) {
        return new Stone(new UUID(0, id), other, world, x, y, z, "Stone " + id, false, Material.BRICKS, height);
    }

    @Test void negativeChunksAndStackBoundsSeparateAnchorsFromProtectedSpace() {
        Stone shortStack = stone(1, world, -1, -40, -17, 1);
        Stone tallStack = stone(2, world, -16, 64, -32, 16);
        index.byId.putIfAbsent(shortStack.id(), shortStack);
        index.byId.put(tallStack.id(), tallStack);
        assertEquals(List.of(shortStack, tallStack), index.inChunk(world, -1, -2));
        assertTrue(index.inChunk(other, -1, -2).isEmpty());
        assertSame(shortStack, index.at(world, -1, -40, -17, true));
        assertNull(index.at(world, -1, -39, -17, true));
        assertSame(shortStack, index.at(world, -1, -38, -17, false));
        assertNull(index.at(world, -1, -37, -17, false));
        assertNull(index.at(world, -16, 63, -32, false));
        assertSame(tallStack, index.at(world, -16, 79, -32, true));
        assertNull(index.at(world, -16, 80, -32, false));
    }

    @Test void editsRelocationAndRemovalNeverLeaveStaleRecords() {
        Stone first = stone(1, world, 15, 60, 0, 2);
        Stone edited = first.named("Changed");
        Stone moved = stone(1, other, 16, 60, 0, 2);
        index.byId.put(first.id(), first);
        index.byId.put(first.id(), edited);
        assertSame(edited, index.at(world, 15, 60, 0, true));
        index.byId.put(moved.id(), moved);
        assertTrue(index.inChunk(world, 0, 0).isEmpty());
        assertEquals(List.of(moved), index.inChunk(other, 1, 0));
        assertSame(moved, index.byId.remove(first.id()));
        assertTrue(index.inChunk(other, 1, 0).isEmpty());
        index.byId.put(first.id(), first);
        index.byId.clear();
        assertTrue(index.inChunk(world, 0, 0).isEmpty());
    }

    @Test void indexedSpacingMatchesFullScanIncludingPendingAndHugeRadii() {
        Random random = new Random(5342);
        for (int i = 0; i < 1000; i++) {
            Stone s = stone(i, i % 2 == 0 ? world : other, random.nextInt(-500, 500),
                    random.nextInt(-64, 320), random.nextInt(-500, 500), 2);
            index.byId.put(s.id(), s);
        }
        var pending = List.of(stone(1000, world, -1, 64, -1, 2));
        assertTrue(index.tooClose(world, 0, 64, -1, 2, pending));
        assertFalse(index.tooClose(world, 0, 64, -1, 1, pending));
        assertFalse(index.tooClose(world, -1, 64, -1, 0, pending));
        for (int i = 0; i < 400; i++) {
            int x = random.nextInt(-550, 550), y = random.nextInt(-64, 320), z = random.nextInt(-550, 550);
            int radius = i == 0 ? Integer.MAX_VALUE : random.nextInt(1, 120);
            UUID w = i % 2 == 0 ? world : other;
            boolean expected = java.util.stream.Stream.concat(index.byId.values().stream(), pending.stream()).anyMatch(
                    s -> TravelRules.tooClose(w, x, y, z, s.world(), s.x(), s.y(), s.z(), radius));
            assertEquals(expected, index.tooClose(w, x, y, z, radius, pending));
        }
    }

    @Test void localQueriesSkipDistantRecords() {
        var distant = spy(stone(0, world, -500, 64, 0, 2));
        index.byId.put(distant.id(), distant);
        for (int i = 1; i < 10000; i++) {
            Stone s = stone(i, world, i * 64, 64, 0, 2);
            index.byId.put(s.id(), s);
        }
        clearInvocations(distant);
        assertTrue(index.inChunk(world, 0, 0).isEmpty());
        assertNull(index.at(world, 0, 64, 0, false));
        assertFalse(index.tooClose(world, 0, 64, 0, 64, List.of()));
        verifyNoInteractions(distant);
    }
}
