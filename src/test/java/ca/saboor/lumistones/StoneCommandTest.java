package ca.saboor.lumistones;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StoneCommandTest {
    private final Lumistones plugin = mock(Lumistones.class, CALLS_REAL_METHODS);
    private final Player player = mock(Player.class);
    private final UUID owner = UUID.randomUUID(), world = UUID.randomUUID();
    private final Stone home = new Stone(UUID.randomUUID(), owner, world, 0, 64, 0, "Home", false);
    private final Stone base = new Stone(UUID.randomUUID(), owner, world, 100, 64, 0, "Home Base", false);

    @BeforeEach void setup() throws Exception {
        var config = new YamlConfiguration();
        config.set("teleport.command-travel", true);
        doReturn(config).when(plugin).getConfig();
        when(player.getUniqueId()).thenReturn(owner);
        var stones = new LinkedHashMap<>(Map.of(home.id(), home, base.id(), base));
        for (var entry : Map.of("stones", stones, "model", mock(StoneModel.class), "sessions", new HashMap<>()).entrySet()) {
            var field = Lumistones.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(plugin, entry.getValue());
        }
    }

    @Test void removalUsesAllWordsAndNeverFallsBackToTheFirst() {
        doNothing().when(plugin).pickup(any(), any());
        plugin.onCommand(player, null, "ls", new String[]{"remove", "home", "base"});
        plugin.onCommand(player, null, "ls", new String[]{"delete", "Home", "Missing"});
        verify(plugin).pickup(player, base);
        verify(plugin, never()).pickup(player, home);
    }

    @Test void privacyUsesTheLastArgumentAsTheFlag() {
        plugin.onCommand(player, null, "ls", new String[]{"private", "Home", "Base", "true"});
        assertEquals(base.visibility(true), plugin.stones.get(base.id()));
        assertEquals(home, plugin.stones.get(home.id()));
        plugin.onCommand(player, null, "ls", new String[]{"private", base.id().toString(), "false"});
        assertEquals(base, plugin.stones.get(base.id()));
    }

    @Test void teleportResolvesTheWholeNameBeforeTravelChecks() {
        doReturn(false).when(plugin).worldEnabled(any());
        plugin.onCommand(player, null, "ls", new String[]{"tp", "HOME", "Base"});
        verify(plugin).findStone("HOME Base");
    }

    @Test void blankOrAmbiguousInputNeverSelectsAStone() {
        assertNull(plugin.findStone("Hom"));
        plugin.stones.remove(base.id());
        assertNull(plugin.findStone(""));
        assertEquals(home, plugin.findStone(home.id().toString().substring(0, 8)));
    }

    @Test void multipleCaseInsensitiveMatchesNeverFallBackToASubstring() {
        plugin.stones.put(home.id(), home.named("River Bank"));
        plugin.stones.put(base.id(), base.named("Rıver Bank"));
        doNothing().when(plugin).pickup(any(), any());
        plugin.onCommand(player, null, "ls", new String[]{"remove", "river", "bank"});
        verify(plugin, never()).pickup(any(), any());
    }
}
