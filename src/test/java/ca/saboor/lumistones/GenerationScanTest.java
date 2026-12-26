package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkPopulateEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GenerationScanTest {
    @TempDir Path directory;
    private final Lumistones plugin = mock(Lumistones.class);
    private final YamlConfiguration config = new YamlConfiguration();
    private final Chunk chunk = mock(Chunk.class);
    private final Queue<Runnable> tasks = new ArrayDeque<>();
    private boolean pending;
    private NaturalWaystones generation;

    @BeforeEach void setup() {
        when(plugin.namespace()).thenReturn("lumistones");
        when(plugin.getDataFolder()).thenReturn(directory.toFile());
        when(plugin.getConfig()).thenReturn(config);
        var world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(plugin.worldEnabled(world)).thenReturn(true);
        when(chunk.getWorld()).thenReturn(world);
        when(chunk.isLoaded()).thenReturn(true);
        var data = mock(PersistentDataContainer.class);
        var key = new NamespacedKey(plugin, "natural_generation");
        when(chunk.getPersistentDataContainer()).thenReturn(data);
        when(data.has(key, PersistentDataType.BYTE)).thenAnswer(call -> pending);
        doAnswer(call -> { pending = true; return null; }).when(data).set(key, PersistentDataType.BYTE, (byte) 1);
        doAnswer(call -> { pending = false; return null; }).when(data).remove(key);
        var server = mock(Server.class);
        var scheduler = mock(BukkitScheduler.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getScheduler()).thenReturn(scheduler);
        when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> {
            tasks.add(call.getArgument(1));
            return null;
        });
        generation = new NaturalWaystones(plugin);
    }

    @Test void completedScanIsNotRepeatedByAnotherCallbackOrFutureLoads() {
        generation.populate(new ChunkPopulateEvent(chunk));
        generation.load(new ChunkLoadEvent(chunk, false));
        assertTrue(pending);
        while (!tasks.isEmpty()) tasks.remove().run();
        assertFalse(pending);
        for (int i = 0; i < 100; i++) generation.load(new ChunkLoadEvent(chunk, false));
        assertTrue(tasks.isEmpty());
        verify(chunk).getStructures();
    }

    @Test void unloadBeforeTheTaskPreservesOneRetryOnTheNextLoad() {
        generation.populate(new ChunkPopulateEvent(chunk));
        when(chunk.isLoaded()).thenReturn(false);
        tasks.remove().run();
        assertTrue(pending);
        verify(chunk, never()).getStructures();
        when(chunk.isLoaded()).thenReturn(true);
        generation.load(new ChunkLoadEvent(chunk, false));
        tasks.remove().run();
        verify(chunk).getStructures();
        assertFalse(pending);
    }

    @Test void disabledAndExcludedChunksAreNotRetrofittedAfterReload() {
        config.set("natural-generation.enabled", false);
        generation.populate(new ChunkPopulateEvent(chunk));
        config.set("natural-generation.enabled", true);
        config.set("natural-generation.worlds", List.of("other"));
        generation.populate(new ChunkPopulateEvent(chunk));
        config.set("natural-generation.worlds", List.of());
        generation.load(new ChunkLoadEvent(chunk, false));
        assertTrue(tasks.isEmpty());
        assertFalse(pending);
    }

    @Test void failedScanRemainsRetryable() {
        when(chunk.getStructures()).thenThrow(new IllegalStateException("Unavailable")).thenReturn(List.of());
        generation.populate(new ChunkPopulateEvent(chunk));
        assertThrows(IllegalStateException.class, tasks.remove()::run);
        assertTrue(pending);
        generation.load(new ChunkLoadEvent(chunk, false));
        tasks.remove().run();
        assertFalse(pending);
    }
}
