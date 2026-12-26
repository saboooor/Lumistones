package ca.saboor.lumistones;

import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WaystoneListTest {
    final Lumistones plugin = mock(Lumistones.class, CALLS_REAL_METHODS);
    final Player player = mock(Player.class);
    final UUID viewer = UUID.randomUUID(), world = UUID.randomUUID();
    final YamlConfiguration config = new YamlConfiguration();
    final Map<UUID, Stone> stones = new LinkedHashMap<>();
    final Set<UUID> activated = new HashSet<>();
    final List<String> messages = new ArrayList<>();

    @BeforeEach void setup() throws Exception {
        doReturn(config).when(plugin).getConfig();
        doAnswer(call -> call.getArgument(0)).when(plugin).info(anyString());
        when(player.getUniqueId()).thenReturn(viewer);
        when(player.hasPermission("lumistones.use")).thenReturn(true);
        World home = mock(World.class);
        when(home.getUID()).thenReturn(world);
        when(player.getWorld()).thenReturn(home);
        for (var entry : Map.of("stones", stones, "discoveries", Map.of(viewer, activated),
                "worldDiscoveries", new WorldDiscoveries()).entrySet()) {
            var field = Lumistones.class.getDeclaredField(entry.getKey());
            field.setAccessible(true); field.set(plugin, entry.getValue());
        }
    }
    private Stone register(String name) {
        var stone = new Stone(UUID.randomUUID(), UUID.randomUUID(), world, 0, 64, 0, name, false);
        stones.put(stone.id(), stone);
        activated.add(stone.id());
        return stone;
    }
    private void list(CommandSender sender, String... args) {
        messages.clear();
        doAnswer(call -> messages.add(call.getArgument(0))).when(sender).sendMessage(anyString());
        assertTrue(plugin.onCommand(sender, null, "ls", args));
    }

    @Test void caseInsensitiveMultiwordSearchListsEveryMatchInNameOrder() {
        var upper = register("Upper North Gate");
        var lower = register("Lower North Gate");
        register("South Gate");
        list(player, "LiSt", "nOrTh", "GATE");
        assertEquals(List.of(lower.id() + " - Lower North Gate (local)", upper.id() + " - Upper North Gate (local)"), messages);
    }
    @Test void fullAndPartialIdsWorkAndNamesAreLiteral() {
        var found = register("Mine.No1");
        register("MineXNo1");
        for (String query : List.of(found.id().toString().substring(0, 12).toUpperCase(Locale.ROOT),
                found.id().toString(), "Mine.No")) {
            list(player, "list", query);
            assertEquals(List.of(found.id() + " - Mine.No1 (local)"), messages);
        }
    }
    @Test void noSearchRevealsPrivateUndiscoveredOrWorldLockedStones() {
        when(player.hasPermission("lumistones.admin")).thenReturn(true);
        config.set("waystones.public.enabled", true);
        config.set("teleport.require-world-discovery", true);
        var hidden = register("North Private").visibility(true);
        stones.put(hidden.id(), hidden);
        activated.remove(register("North Secret").id());
        var locked = new Stone(UUID.randomUUID(), viewer, UUID.randomUUID(), 0, 64, 0, "North Moon", false).withPublicAccess(true);
        stones.put(locked.id(), locked);
        for (String query : List.of("north", hidden.id().toString(), locked.id().toString(), "missing")) {
            list(player, "list", query);
            assertEquals(List.of("No matching waystones available."), messages);
        }
    }
    @Test void consoleCanSearchAllRecordsButExplicitDenialPreventsListing() {
        var hidden = register("Private Home").visibility(true);
        stones.put(hidden.id(), hidden);
        var console = mock(CommandSender.class);
        when(console.hasPermission("lumistones.admin")).thenReturn(true);
        list(console, "list", "home");
        assertEquals(List.of(hidden.id() + " - Private Home (private)"), messages);
        when(console.isPermissionSet("lumistones.use")).thenReturn(true);
        list(console, "list", "home");
        assertTrue(messages.isEmpty());
    }
    @Test void blankQueryKeepsExistingListAndEmptyListGivesFeedback() {
        list(player, "list");
        assertEquals(List.of("No waystones available."), messages);
        var stone = register("Market");
        list(player, "list", " ");
        assertEquals(List.of(stone.id() + " - Market (local)"), messages);
    }
}
