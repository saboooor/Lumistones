package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import java.nio.file.Path;
import java.util.*;
import static org.mockito.Mockito.*;

class FlightLandingTest {
    @TempDir Path directory;
    private final Lumistones plugin = mock(Lumistones.class, CALLS_REAL_METHODS);
    private final World world = mock(World.class);
    private final WorldBorder border = mock(WorldBorder.class);
    private final Player player = mock(Player.class);
    private final Block marker = mock(Block.class), feet = mock(Block.class), head = mock(Block.class);
    private final Location arrival = new Location(world, 8.5, 65, -2.5, 90, -10);
    private FlightZones zones;
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach @SuppressWarnings("unchecked")
    void setup() throws Exception {
        doReturn("Lumistones").when(plugin).getName();
        doReturn("lumistones").when(plugin).namespace();
        doReturn(directory.toFile()).when(plugin).getDataFolder();
        doAnswer(call -> call.getArgument(0)).when(plugin).error(anyString());
        when(player.hasPermission(FlightZones.PERMISSION_ADMIN)).thenReturn(true);
        when(player.getLocation()).thenReturn(new Location(world, -1, 70, 3, 90, -10));
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any())).thenReturn(true);
        when(world.getBlockAt(arrival)).thenReturn(feet);
        when(feet.getRelative(0, -1, 0)).thenReturn(marker);
        when(feet.getRelative(0, 1, 0)).thenReturn(head);
        when(feet.isEmpty()).thenReturn(true);
        when(head.isEmpty()).thenReturn(true);
        when(marker.isSolid()).thenReturn(true);
        when(marker.getType()).thenReturn(Material.SEA_LANTERN);

        zones = new FlightZones(plugin);
        var zone = new FlightZones.FlightZone("plot", "Build Plot", UUID.randomUUID(), "Owner",
                new Lumistones.BlockKey(world.getUID(), 8, 64, -3), 32, 32);
        var field = FlightZones.class.getDeclaredField("zones");
        field.setAccessible(true);
        ((Map<String, FlightZones.FlightZone>) field.get(zones)).put(zone.id, zone);
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getWorld(world.getUID())).thenReturn(world);
    }

    @AfterEach void close() { if (bukkit != null) bukkit.close(); }

    private void teleport() {
        zones.handleCommand(player, new String[]{"fz", "tp", "plot"});
    }

    @Test void blockedFeetOrHeadPreventTeleport() {
        when(feet.isEmpty()).thenReturn(false);
        teleport();
        when(feet.isEmpty()).thenReturn(true);
        when(head.isEmpty()).thenReturn(false);
        teleport();
        verify(player, never()).teleport(any(Location.class));
        verify(player, times(2)).sendMessage(contains("safe landing"));
    }

    @Test void missingOrHazardousMarkerCannotSupportAnArrival() {
        when(marker.isSolid()).thenReturn(false);
        teleport();
        when(marker.isSolid()).thenReturn(true);
        when(marker.isPassable()).thenReturn(true);
        teleport();
        when(marker.isPassable()).thenReturn(false);
        when(marker.getType()).thenReturn(Material.MAGMA_BLOCK);
        teleport();
        verify(player, never()).teleport(any(Location.class));
    }

    @Test void worldBoundsAreCheckedBeforeReadingBlocks() {
        when(world.getMaxHeight()).thenReturn(66);
        teleport();
        when(world.getMaxHeight()).thenReturn(320);
        when(world.getMinHeight()).thenReturn(65);
        teleport();
        when(world.getMinHeight()).thenReturn(-64);
        when(border.isInside(any())).thenReturn(false);
        teleport();
        verify(world, never()).getBlockAt(any(Location.class));
        verify(player, never()).teleport(any(Location.class));
    }

    @Test void validLandingPreservesOrientationAndReportsCancellation() {
        when(world.getMinHeight()).thenReturn(64);
        when(world.getMaxHeight()).thenReturn(67);
        when(player.teleport(arrival)).thenReturn(true, false);
        teleport();
        teleport();
        verify(player, times(2)).teleport(arrival);
        verify(player).sendMessage(contains("cancelled"));
    }
}
