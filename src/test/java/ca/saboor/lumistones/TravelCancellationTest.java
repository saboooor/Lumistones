package ca.saboor.lumistones;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.*;
import org.junit.jupiter.api.*;
import org.mockito.MockedStatic;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TravelCancellationTest {
    final Lumistones plugin = mock(Lumistones.class, CALLS_REAL_METHODS);
    final Player player = mock(Player.class);
    final World world = mock(World.class);
    final Stone target = new Stone(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 24, 64, 12, "Home", false);
    final YamlConfiguration config = new YamlConfiguration();
    final List<Component> messages = new ArrayList<>();
    final List<Runnable> callbacks = new ArrayList<>();
    final List<BukkitTask> tasks = new ArrayList<>();
    final Map<UUID, Long> cooldowns = new HashMap<>();
    MockedStatic<Bukkit> bukkit;

    @BeforeEach void setup() throws Exception {
        config.set("teleport.command-travel", true);
        config.set("teleport.warmup-seconds", 3);
        doReturn(config).when(plugin).getConfig();
        doReturn(true).when(plugin).worldEnabled(world);
        doReturn(true).when(plugin).known(player, target);
        doReturn(new Cost(2, 0)).when(plugin).travelCost(player, target, false);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(new Location(world, 0, 64, 0));
        when(player.getLevel()).thenReturn(10);
        when(player.hasPermission("lumistones.use")).thenReturn(true);
        when(player.isOnline()).thenReturn(true);
        when(world.getUID()).thenReturn(target.world());
        doAnswer(call -> messages.add(call.getArgument(0))).when(player).sendMessage(any(Component.class));
        for (var entry : Map.of("stones", Map.of(target.id(), target), "sessions", new HashMap<>(),
                "pending", new HashMap<>(), "cooldowns", cooldowns).entrySet()) {
            var field = Lumistones.class.getDeclaredField(entry.getKey());
            field.setAccessible(true); field.set(plugin, entry.getValue());
        }
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        when(scheduler.runTaskLater(eq(plugin), any(Runnable.class), anyLong())).thenAnswer(call -> {
            callbacks.add(call.getArgument(1));
            tasks.add(mock(BukkitTask.class));
            return tasks.getLast();
        });
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
        bukkit.when(() -> Bukkit.getWorld(target.world())).thenReturn(world);
    }
    @AfterEach void teardown() { bukkit.close(); }

    private String start() {
        String token = plugin.session(player, null, false).token().toString();
        plugin.onCommand(player, null, "ls", new String[]{"choose", token, target.id().toString()});
        return token;
    }

    @Test void linkOnlyCancelsTheTripItWasIssuedFor() {
        String first = start();
        assertEquals(ClickEvent.runCommand("/lumistones cancel " + first), messages.getFirst().children().getLast().clickEvent());
        plugin.onCommand(player, null, "ls", new String[]{"cancel", first});
        verify(tasks.getFirst()).cancel();
        String second = start();
        assertNotEquals(first, second);
        plugin.onCommand(player, null, "ls", new String[]{"cancel", first});
        callbacks.getFirst().run();
        verify(tasks.getLast(), never()).cancel();
        plugin.onCommand(player, null, "ls", new String[]{"cancel", second});
        verify(tasks.getLast()).cancel();
        callbacks.getLast().run();
        verify(world, never()).getChunkAt(anyInt(), anyInt());
        verify(player, never()).giveExpLevels(anyInt());
        assertTrue(cooldowns.isEmpty());
    }
    @Test void manualCancellationWorksWithoutCommandTravelAndOnlyAffectsTheSender() {
        start();
        config.set("teleport.command-travel", false);
        Player other = mock(Player.class);
        when(other.getUniqueId()).thenReturn(UUID.randomUUID());
        plugin.onCommand(other, null, "ls", new String[]{"cancel"});
        verify(other).sendMessage(contains("No teleport is in progress"));
        verify(tasks.getFirst(), never()).cancel();
        assertEquals(List.of("cancel"), plugin.onTabComplete(player, null, "ls", new String[]{"ca"}));
        plugin.onCommand(player, null, "ls", new String[]{"CaNcEl"});
        plugin.onCommand(player, null, "ls", new String[]{"cancel"});
        verify(tasks.getFirst()).cancel();
        verify(player).sendMessage(contains("Teleport interrupted"));
        verify(player).sendMessage(contains("No teleport is in progress"));
    }
    @Test void zeroWarmupKeepsTheNextTickTeleportWithoutAdvertisingALink() {
        config.set("teleport.warmup-seconds", 0);
        start();
        assertTrue(messages.isEmpty());
        assertEquals(1, tasks.size());
        verify(Bukkit.getScheduler()).runTaskLater(eq(plugin), any(Runnable.class), eq(1L));
    }
}
