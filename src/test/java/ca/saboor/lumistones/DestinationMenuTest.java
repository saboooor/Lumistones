package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DestinationMenuTest {
    private final Lumistones plugin = mock(Lumistones.class, CALLS_REAL_METHODS);
    private final Player player = mock(Player.class);
    private final World world = mock(World.class);
    private final UUID worldId = UUID.randomUUID(), owner = UUID.randomUUID(), single = UUID.randomUUID();
    private final Map<UUID, Stone> stones = new LinkedHashMap<>();
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach void setup() throws Exception {
        var config = new YamlConfiguration();
        config.set("teleport.cross-world", true);
        doReturn(config).when(plugin).getConfig();
        when(player.getUniqueId()).thenReturn(owner);
        when(player.getWorld()).thenReturn(world);
        when(world.getUID()).thenReturn(worldId);
        when(world.getName()).thenReturn("world");
        doReturn(true).when(plugin).worldEnabled(world);
        doReturn(true).when(plugin).listed(eq(player), any());
        doReturn(Cost.FREE).when(plugin).travelCost(eq(player), any(), anyBoolean());
        doNothing().when(plugin).showDialog(eq(player), any());
        for (var entry : Map.of("stones", stones, "sessions", new HashMap<>()).entrySet()) {
            var field = Lumistones.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(plugin, entry.getValue());
        }
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getWorld(worldId)).thenReturn(world);
        bukkit.when(() -> Bukkit.getOfflinePlayer(owner)).thenReturn(player);
        when(player.getName()).thenReturn("Alex");
        bukkit.when(() -> Bukkit.getOfflinePlayer(single)).thenReturn(mock(OfflinePlayer.class));
    }

    @AfterEach void close() { bukkit.close(); }

    private Stone add(UUID playerId) {
        return add(playerId, worldId);
    }

    private Stone add(UUID playerId, UUID world) {
        int number = stones.size();
        var stone = new Stone(UUID.randomUUID(), playerId, world, number, 64, 0, "Home " + number, false);
        stones.put(stone.id(), stone);
        return stone;
    }

    private DialogView.MultiActionDialog show(String filter) {
        new Dialogs(plugin).destinations(player, null, false, filter, "player");
        var menu = ArgumentCaptor.forClass(DialogView.MultiActionDialog.class);
        verify(plugin).showDialog(eq(player), menu.capture());
        return menu.getValue();
    }

    @Test void categoriesUseCountsAndOnlyResolveOwnersWithMultipleAccessibleDestinations() {
        for (int i = 0; i < 16; i++) add(owner);
        add(single);
        Stone hidden = add(single);
        doReturn(false).when(plugin).listed(player, hidden);
        var menu = show(null);
        assertEquals(7, menu.actions().size());
        assertTrue(menu.actions().getLast().action().command().endsWith("filter:player:" + owner + " player"));
        verify(plugin, never()).travelCost(any(), any(), anyBoolean());
        bukkit.verify(() -> Bukkit.getOfflinePlayer(owner), times(1));
        bukkit.verify(() -> Bukkit.getOfflinePlayer(single), never());
        bukkit.verify(() -> Bukkit.getWorld(worldId), times(1));
    }

    @Test void filterPrecedesOwnerAndCostWorkAndEachVisibleStoneIsCheckedOnce() {
        Stone first = add(owner);
        add(owner);
        add(single);
        var menu = show("own");
        assertEquals(4, menu.actions().size());
        assertTrue(menu.actions().get(2).action().command().endsWith(first.id().toString()));
        verify(plugin).listed(player, first);
        verify(plugin, times(2)).travelCost(eq(player), any(), eq(false));
        bukkit.verify(() -> Bukkit.getOfflinePlayer(owner), times(1));
        bukkit.verify(() -> Bukkit.getOfflinePlayer(single), never());
        bukkit.verify(() -> Bukkit.getWorld(worldId), times(1));
    }

    @Test void exactlySixteenDestinationsStillOpenDirectly() {
        for (int i = 0; i < 16; i++) add(owner);
        var menu = show(null);
        assertEquals(18, menu.actions().size());
        verify(plugin, times(16)).travelCost(eq(player), any(), eq(false));
    }

    @Test void unavailableWorldIsLookedUpOnceAndCannotContributeAnOwnerCategory() {
        UUID missing = UUID.randomUUID();
        add(single, missing);
        add(single, missing);
        add(single);
        var menu = show("categories");
        assertEquals(5, menu.actions().size());
        bukkit.verify(() -> Bukkit.getWorld(missing), times(1));
        bukkit.verify(() -> Bukkit.getOfflinePlayer(single), never());
        verify(plugin, never()).travelCost(any(), any(), anyBoolean());
    }

    @Test void sameWorldOnlySkipsRemoteOwnersBeforeLookup() {
        plugin.getConfig().set("teleport.cross-world", false);
        UUID remote = UUID.randomUUID();
        add(single, remote);
        var menu = show("all");
        assertEquals("No destinations available", menu.actions().getLast().label().toPlainText());
        bukkit.verify(() -> Bukkit.getWorld(remote), never());
        bukkit.verify(() -> Bukkit.getOfflinePlayer(single), never());
    }
}
