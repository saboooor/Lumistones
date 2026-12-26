package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DistanceSortTest {
    final UUID viewer = UUID.randomUUID(), home = UUID.randomUUID(), natural = new UUID(0, 0);
    final Player player = mock(Player.class);
    final World world = mock(World.class);

    @BeforeEach void setup() {
        when(player.getUniqueId()).thenReturn(viewer);
        when(player.getWorld()).thenReturn(world);
        when(world.getName()).thenReturn("world");
        when(world.getUID()).thenReturn(home);
        when(player.getLocation()).thenReturn(new Location(world, -10, 64, 20));
    }
    private Stone stone(int id, UUID world, int x, int y, int z, String name) {
        return new Stone(new UUID(0, id), natural, world, x, y, z, name, false);
    }
    @Test void usesThreeDimensionalDistanceThenNameAndIdWithOtherWorldsLast() {
        var first = stone(1, home, -10, 64, 21, "Zebra");
        var tieA = stone(2, home, -10, 66, 20, "Home");
        var tieB = stone(3, home, -8, 64, 20, "home");
        var tieC = stone(4, home, -12, 64, 20, "Mill");
        var high = stone(5, home, -10, 75, 20, "Attic");
        var far = stone(6, home, 29000000, 64, -29000000, "End");
        var remote = stone(7, UUID.randomUUID(), -10, 64, 20, "Portal");
        var remoteA = stone(8, UUID.randomUUID(), 0, 64, 0, "Base");
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(viewer)).thenReturn(player);
            var order = Dialogs.destinationOrder(viewer, "distance", Map.of());
            assertEquals(List.of(first, tieA, tieB, tieC, high, far, remoteA, remote),
                    List.of(remote, far, tieC, remoteA, high, tieB, tieA, first).stream().sorted(order).toList());
            verify(player).getLocation();
            bukkit.verify(() -> Bukkit.getPlayer(viewer));
            bukkit.verifyNoMoreInteractions();
        }
    }
    @Test void disconnectedViewerFallsBackToNameOrder() {
        try (var bukkit = mockStatic(Bukkit.class)) {
            var a = stone(1, home, 0, 64, 0, "A");
            var b = stone(2, home, -10, 64, 20, "B");
            assertEquals(List.of(a, b), List.of(b, a).stream().sorted(Dialogs.destinationOrder(viewer, "distance", Map.of())).toList());
            bukkit.verify(() -> Bukkit.getPlayer(viewer));
            bukkit.verifyNoMoreInteractions();
        }
    }
    @Test void sortCycleKeepsTheSelectedFilterAndDestinationActions() throws Exception {
        assertTrue(Dialogs.validSort("distance"));
        var plugin = mock(Lumistones.class, CALLS_REAL_METHODS);
        var near = stone(1, home, -10, 65, 20, "Zebra");
        var far = stone(2, home, -10, 64, 42, "Apple");
        var excluded = stone(3, home, -10, 64, 20, "Global").withPublicAccess(true);
        for (var entry : Map.of("stones", Map.of(near.id(), near, far.id(), far, excluded.id(), excluded),
                "sessions", new HashMap<>()).entrySet()) {
            var field = Lumistones.class.getDeclaredField(entry.getKey());
            field.setAccessible(true); field.set(plugin, entry.getValue());
        }
        doReturn(new YamlConfiguration()).when(plugin).getConfig();
        doReturn(true).when(plugin).worldEnabled(world);
        doReturn(true).when(plugin).listed(eq(player), any());
        doReturn(Cost.FREE).when(plugin).travelCost(eq(player), any(), anyBoolean());
        List<DialogView.MultiActionDialog> views = new ArrayList<>();
        doAnswer(call -> views.add(call.getArgument(1))).when(plugin).showDialog(eq(player), any());
        var dialogs = new Dialogs(plugin);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(viewer)).thenReturn(player);
            bukkit.when(() -> Bukkit.getWorld(home)).thenReturn(world);
            dialogs.destinations(player, null, true, "others", "icon");
            assertTrue(views.getFirst().actions().get(1).action().command().endsWith(" sort:distance others"));
            dialogs.destinations(player, null, true, "others", "distance");
            var buttons = views.getLast().actions();
            assertEquals(4, buttons.size());
            assertTrue(buttons.get(0).action().command().endsWith(" filter:categories distance"));
            assertEquals("Sort by: distance", BedrockForms.buttonLabel(buttons.get(1)));
            assertTrue(buttons.get(1).action().command().endsWith(" sort:player others"));
            assertTrue(buttons.get(2).action().command().endsWith(" " + near.id()));
            assertTrue(buttons.get(3).action().command().endsWith(" " + far.id()));
        }
    }
}
