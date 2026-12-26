package ca.saboor.lumistones;

import ca.saboor.lumistones.DialogView.*;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.*;
import org.mockito.MockedStatic;
import java.util.*;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DestinationPagesTest {
    private final Lumistones plugin = mock(Lumistones.class, CALLS_REAL_METHODS);
    private final Dialogs dialogs = new Dialogs(plugin);
    private final Player player = mock(Player.class);
    private final UUID viewer = UUID.randomUUID(), worldId = UUID.randomUUID();
    private final Map<UUID, Stone> stones = new LinkedHashMap<>();
    private final List<MultiActionDialog> shown = new ArrayList<>();
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach void setup() throws Exception {
        var world = mock(World.class);
        when(world.getUID()).thenReturn(worldId);
        when(world.getName()).thenReturn("world");
        when(player.getWorld()).thenReturn(world);
        when(player.getUniqueId()).thenReturn(viewer);
        when(player.getName()).thenReturn("Alex");
        when(player.hasPermission("lumistones.use")).thenReturn(true);
        var config = new YamlConfiguration();
        config.set("teleport.command-travel", true);
        doReturn(config).when(plugin).getConfig();
        doReturn(true).when(plugin).worldEnabled(world);
        doReturn(true).when(plugin).listed(eq(player), any());
        doReturn(Cost.FREE).when(plugin).travelCost(eq(player), any(), anyBoolean());
        doAnswer(call -> shown.add(call.getArgument(1))).when(plugin).showDialog(eq(player), any());
        for (var entry : Map.of("stones", stones, "sessions", new HashMap<>(), "dialogs", dialogs).entrySet()) {
            var field = Lumistones.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(plugin, entry.getValue());
        }
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getWorld(worldId)).thenReturn(world);
        bukkit.when(() -> Bukkit.getOfflinePlayer(viewer)).thenReturn(player);
    }

    @AfterEach void close() { bukkit.close(); }

    private void add(int count) {
        for (int i = count; i > 0; i--) {
            var stone = new Stone(new UUID(0, i), viewer, worldId, i, 64, 0, "Home", false);
            stones.put(stone.id(), stone);
        }
    }

    private String command(String label) {
        var button = shown.getLast().actions().stream().filter(b -> b.label().toPlainText().equals(label)).findFirst().orElseThrow();
        assertEquals(label, BedrockForms.buttonLabel(button));
        return BedrockForms.command(button.action(), Map.of());
    }

    private void click(String command) {
        assertTrue(plugin.onCommand(player, null, "ls", command.substring("/lumistones ".length()).split(" ")));
    }

    private List<UUID> rows() {
        return shown.getLast().actions().stream().filter(b -> b.ownerName() != null)
                .map(b -> UUID.fromString(b.action().command().split(" ")[3])).toList();
    }

    @Test void pagesPriceOnlyMatchingRowsAndBreakNameTiesById() {
        add(34);
        doReturn(false).when(plugin).listed(player, stones.get(new UUID(0, 34)));
        var other = new Stone(UUID.randomUUID(), new UUID(0, 0), worldId, 0, 64, 0, "A", false);
        stones.put(other.id(), other);
        dialogs.destinations(player, null, false, "own", "name");
        List<UUID> visited = new ArrayList<>();
        for (int page = 1; page <= 3; page++) {
            var menu = shown.getLast();
            assertEquals("33 destinations · Page " + page + " of 3", menu.getBase().body().getLast().contents().toPlainText());
            assertEquals(page > 1, menu.actions().stream().anyMatch(b -> b.label().toPlainText().equals("Previous page")));
            assertEquals(page < 3, menu.actions().stream().anyMatch(b -> b.label().toPlainText().equals("Next page")));
            visited.addAll(rows());
            verify(plugin, times(Math.min(33, page * 16))).travelCost(eq(player), any(), eq(false));
            if (page < 3) {
                String next = command("Next page");
                assertTrue(next.endsWith(" filter:own name " + (page + 1)));
                click(next);
            }
        }
        assertEquals(IntStream.rangeClosed(1, 33).mapToObj(i -> new UUID(0, i)).toList(), visited);
        click(command("Previous page"));
        assertEquals(visited.subList(16, 32), rows());
        click(command("Sort by: name"));
        assertEquals(visited.subList(0, 16), rows());
        assertTrue(command("Next page").endsWith(" filter:own icon 2"));
    }

    @Test void categoryOpensTheFirstPageAndPageTurnsRefreshVisibility() {
        add(17);
        dialogs.destinations(player, null, false);
        click(command("All Lumistones"));
        assertEquals(16, rows().size());
        String next = command("Next page");
        doReturn(false).when(plugin).listed(player, stones.get(new UUID(0, 1)));
        click(next);
        assertEquals(16, rows().size());
        assertEquals(new UUID(0, 2), rows().getFirst());
        assertEquals(18, shown.getLast().actions().size());
        assertEquals(1, shown.getLast().getBase().body().size());
        click(next);
        assertEquals(3, shown.size());
        verify(player).sendMessage(contains("expired"));
    }

    @Test void invalidPagesOrRevokedAccessCannotOpenAnotherMenu() {
        add(17);
        dialogs.destinations(player, null, false, "all");
        String next = command("Next page");
        for (String bad : List.of("0", "-1", "no", "2147483648", "2 extra"))
            click(next.substring(0, next.lastIndexOf(' ') + 1) + bad);
        verify(player, times(5)).sendMessage(contains("Invalid destination page"));
        when(player.hasPermission("lumistones.use")).thenReturn(false);
        click(next);
        when(player.hasPermission("lumistones.use")).thenReturn(true);
        plugin.getConfig().set("teleport.command-travel", false);
        click(next);
        assertEquals(1, shown.size());
        verify(plugin, times(16)).travelCost(eq(player), any(), eq(false));
    }

    @Test void hugePageRequestsClampAndEmptyFiltersHaveNoPageButtons() {
        add(32);
        dialogs.destinations(player, null, false, "player:" + viewer, "default", Integer.MAX_VALUE);
        assertEquals(16, rows().size());
        assertTrue(command("Previous page").endsWith(" filter:player:" + viewer + " default 1"));
        click(command("Back"));
        click(command("Others’ Lumistones"));
        assertEquals(3, shown.getLast().actions().size());
        assertEquals("/lumistones close", command("No destinations available"));
    }

    @Test void pageLinksCannotContinueFromARemovedStoneOrDisabledScroll() {
        add(18);
        Stone source = stones.get(new UUID(0, 1));
        dialogs.destinations(player, source, false, "all");
        assertFalse(rows().contains(source.id()));
        stones.remove(source.id());
        click(command("Next page"));
        assertEquals(1, shown.size());
        dialogs.destinations(player, null, true, "all");
        verify(plugin, times(16)).travelCost(eq(player), any(), eq(true));
        plugin.getConfig().set("scroll.enabled", false);
        click(command("Next page"));
        assertEquals(2, shown.size());
    }
}
