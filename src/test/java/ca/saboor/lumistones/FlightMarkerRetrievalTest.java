package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlightMarkerRetrievalTest {
    @TempDir Path directory;
    private final Lumistones plugin = mock(Lumistones.class);
    private final Player player = mock(Player.class);
    private final PlayerInventory inventory = mock(PlayerInventory.class);
    private final ItemStack item = mock(ItemStack.class);
    private final Block block = mock(Block.class);
    private final PluginManager manager = mock(PluginManager.class);
    private final List<Runnable> queued = new ArrayList<>();
    private MockedStatic<Bukkit> bukkit;
    private FlightZones zones;

    @BeforeEach void setup() throws Exception {
        when(plugin.getName()).thenReturn("Lumistones");
        when(plugin.namespace()).thenReturn("lumistones");
        when(plugin.getDataFolder()).thenReturn(directory.toFile());
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.permission(player, FlightZones.PERMISSION_ADMIN)).thenReturn(true);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.isOnline()).thenReturn(true);
        when(player.getInventory()).thenReturn(inventory);
        when(inventory.addItem(item)).thenReturn(new HashMap<>());
        var world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.getBlockAt(0, 64, 0)).thenReturn(block);
        when(block.getWorld()).thenReturn(world);
        when(block.getY()).thenReturn(64);
        when(block.getType()).thenReturn(Material.SEA_LANTERN);
        var data = new YamlConfiguration();
        var zone = data.createSection("zones.plot");
        zone.set("owner", player.getUniqueId().toString());
        zone.set("world", world.getUID().toString());
        zone.set("x", 0);
        zone.set("y", 64);
        zone.set("z", 0);
        data.save(directory.resolve("flight-zones.yml").toFile());
        var scheduler = mock(BukkitScheduler.class);
        when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> {
            queued.add(call.getArgument(1));
            return null;
        });
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
        bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
        bukkit.when(() -> Bukkit.getWorld(world.getUID())).thenReturn(world);
        zones = spy(new FlightZones(plugin));
        doReturn(item).when(zones).createItem(1);
        zones.enable();
    }

    @AfterEach void close() { bukkit.close(); }

    private void remove() {
        zones.handleCommand(player, new String[]{"fz", "remove", "plot"});
    }

    private Runnable mine() {
        var event = new BlockBreakEvent(block, player);
        zones.onBreak(event);
        assertTrue(event.isCancelled());
        return queued.getLast();
    }

    private void assertIntact() {
        assertEquals(List.of("plot"), zones.tabComplete(new String[]{"fz", "remove", ""}));
        verify(block, never()).setType(any(), anyBoolean());
        verify(inventory, never()).addItem(item);
    }

    @Test void aNestedRemovalRequestCannotGiveTheMarkerTwice() {
        var nested = new AtomicBoolean();
        doAnswer(call -> {
            BlockBreakEvent event = call.getArgument(0);
            zones.onBreak(event);
            assertFalse(event.isCancelled());
            if (nested.compareAndSet(false, true)) remove();
            return null;
        }).when(manager).callEvent(any(BlockBreakEvent.class));
        remove();
        verify(inventory).addItem(item);
        verify(block).setType(Material.AIR, false);
        verify(manager).callEvent(any(BlockBreakEvent.class));
        assertTrue(queued.isEmpty());
    }

    @Test void cancellationReleasesTheGuardForALaterAttempt() {
        doAnswer(call -> {
            call.getArgument(0, BlockBreakEvent.class).setCancelled(true);
            return null;
        }).doNothing().when(manager).callEvent(any(BlockBreakEvent.class));
        mine().run();
        assertIntact();
        remove();
        verify(inventory).addItem(item);
    }

    @Test void lossOfPermissionDuringProtectionChecksStopsPickup() {
        doAnswer(call -> {
            when(plugin.permission(player, FlightZones.PERMISSION_ADMIN)).thenReturn(false);
            return null;
        }).when(manager).callEvent(any(BlockBreakEvent.class));
        remove();
        assertIntact();
    }

    @Test void aReplacementDuringProtectionChecksIsNotCleared() {
        doAnswer(call -> {
            when(block.getType()).thenReturn(Material.CHEST);
            return null;
        }).when(manager).callEvent(any(BlockBreakEvent.class));
        remove();
        assertIntact();
    }

    @Test void aZoneDeletedByAListenerDoesNotProduceAnotherItem() {
        var console = mock(org.bukkit.command.CommandSender.class);
        when(plugin.permission(console, FlightZones.PERMISSION_ADMIN)).thenReturn(true);
        doAnswer(call -> {
            zones.handleCommand(console, new String[]{"fz", "remove", "plot"});
            return null;
        }).when(manager).callEvent(any(BlockBreakEvent.class));
        remove();
        assertTrue(zones.tabComplete(new String[]{"fz", "remove", ""}).isEmpty());
        verify(block).setType(Material.AIR, false);
        verify(inventory, never()).addItem(item);
    }

    @Test void queuedBreakRechecksPermissionAndCannotRaceCommandPickup() {
        Runnable denied = mine();
        when(plugin.permission(player, FlightZones.PERMISSION_ADMIN)).thenReturn(false);
        denied.run();
        assertIntact();
        when(plugin.permission(player, FlightZones.PERMISSION_ADMIN)).thenReturn(true);
        Runnable queuedBreak = mine();
        remove();
        queuedBreak.run();
        verify(manager).callEvent(any(BlockBreakEvent.class));
        verify(inventory).addItem(item);
    }

    @Test void aQueuedBreakCannotRemoveAReplacementOrDeliverToAnOfflinePlayer() {
        Runnable first = mine();
        when(block.getType()).thenReturn(Material.CHEST);
        first.run();
        assertIntact();
        when(block.getType()).thenReturn(Material.SEA_LANTERN);
        Runnable second = mine();
        when(player.isOnline()).thenReturn(false);
        second.run();
        assertIntact();
        verify(manager, never()).callEvent(any(BlockBreakEvent.class));
    }
}
