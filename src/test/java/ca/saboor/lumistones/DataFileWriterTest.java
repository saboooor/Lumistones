package ca.saboor.lumistones;

import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import java.nio.file.*;
import java.util.logging.Logger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DataFileWriterTest {
    @TempDir Path directory;
    private final Lumistones plugin = mock(Lumistones.class);
    private final BukkitScheduler scheduler = mock(BukkitScheduler.class);
    private final BukkitTask task = mock(BukkitTask.class);
    private Path file, blocked;
    private DataFiles.Writer writer;
    private int value;

    @BeforeEach void setup() throws Exception {
        var server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        when(server.getScheduler()).thenReturn(scheduler);
        when(scheduler.runTaskLater(eq(plugin), any(Runnable.class), eq(100L))).thenReturn(task);
        file = directory.resolve("data.yml");
        blocked = Files.createDirectory(directory.resolve("data.yml.tmp"));
        writer = new DataFiles.Writer(plugin, file.toFile(), () -> {
            var data = new YamlConfiguration();
            data.set("value", value);
            return data;
        });
    }

    @Test void multipleFailuresShareOneTaskWhichReadsCurrentState() throws Exception {
        writer.save();
        writer.save();
        assertTrue(writer.pending());
        var retry = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runTaskLater(eq(plugin), retry.capture(), eq(100L));
        Files.delete(blocked);
        value = 42;
        retry.getValue().run();
        assertFalse(writer.pending());
        assertEquals(42, DataFiles.read(file.toFile()).getInt("value"));
    }

    @Test void successfulInterveningSaveCancelsPendingRetry() throws Exception {
        writer.save();
        Files.delete(blocked);
        value = 12;
        writer.save();
        verify(task).cancel();
        assertFalse(writer.pending());
        assertEquals(12, DataFiles.read(file.toFile()).getInt("value"));
    }

    @Test void persistentFailureAtShutdownCannotRequeueOrWriteAfterClose() throws Exception {
        writer.save();
        value = 23;
        writer.close(true);
        verify(task).cancel();
        assertFalse(writer.pending());
        var retry = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runTaskLater(eq(plugin), retry.capture(), eq(100L));
        Files.delete(blocked);
        retry.getValue().run();
        writer.save();
        writer.close(true);
        assertFalse(Files.exists(file));
    }
}
