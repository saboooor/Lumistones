package ca.saboor.lumistones;

import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.TextDisplay;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StoneChunkTest {
    private final StoneIndex index = new StoneIndex();
    private final StoneModel model = mock(StoneModel.class, CALLS_REAL_METHODS);
    private final Map<UUID, List<TextDisplay>> overlays = new HashMap<>();
    private final Chunk chunk = mock(Chunk.class);
    private final UUID world = UUID.randomUUID();

    @BeforeEach void setup() throws Exception {
        var plugin = mock(Lumistones.class);
        var indexField = Lumistones.class.getDeclaredField("index");
        indexField.setAccessible(true);
        indexField.set(plugin, index);
        for (var entry : Map.of("plugin", plugin, "overlays", overlays).entrySet()) {
            var field = StoneModel.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(model, entry.getValue());
        }
        var level = mock(World.class);
        when(level.getUID()).thenReturn(world);
        when(chunk.getWorld()).thenReturn(level);
        doNothing().when(model).spawn(any());
    }

    @Test void emptyChunkDoesNotForceEntityLoadAndStillRemovesOldTaggedDisplays() {
        model.reconcile(chunk);
        verify(chunk, never()).getEntities();
        var old = mock(Entity.class);
        var unrelated = mock(Entity.class);
        doReturn(UUID.randomUUID()).when(model).stoneId(old);
        doReturn(null).when(model).stoneId(unrelated);
        model.removeOrphans(chunk, List.of(old, unrelated));
        verify(old).remove();
        verify(unrelated, never()).remove();
    }

    @Test void reconciliationAndUnloadOnlyTouchLocalOverlays() {
        Stone local = new Stone(UUID.randomUUID(), world, world, 15, 68, 15, "Local", false);
        Stone other = new Stone(UUID.randomUUID(), world, world, 16, 68, 15, "Next chunk", false);
        index.byId.put(local.id(), local);
        index.byId.put(other.id(), other);
        overlays.put(local.id(), List.of(mock(TextDisplay.class)));
        overlays.put(other.id(), List.of(mock(TextDisplay.class)));
        when(chunk.getEntities()).thenReturn(new Entity[0]);
        model.reconcile(chunk);
        verify(model).spawn(local);
        verify(model, never()).spawn(other);
        assertEquals(Set.of(other.id()), overlays.keySet());
        overlays.put(local.id(), List.of(mock(TextDisplay.class)));
        model.unload(chunk);
        assertEquals(Set.of(other.id()), overlays.keySet());
    }
}
