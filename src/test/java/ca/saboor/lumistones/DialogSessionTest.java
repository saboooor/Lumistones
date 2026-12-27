package ca.saboor.lumistones;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DialogSessionTest {
    private final Lumistones plugin = mock(Lumistones.class, CALLS_REAL_METHODS);
    private final Player player = mock(Player.class);
    private final Stone stone = new Stone(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0, 64, 0, "Home", false);
    private final Map<UUID, Lumistones.Session> sessions = new HashMap<>();
    private final StoneModel model = mock(StoneModel.class);
    private final Dialogs dialogs = new Dialogs(plugin);

    @BeforeEach void setup() throws Exception {
        when(player.getUniqueId()).thenReturn(stone.owner());
        when(player.getInventory()).thenReturn(mock(PlayerInventory.class));
        when(player.isSneaking()).thenReturn(true);
        doReturn(new YamlConfiguration()).when(plugin).getConfig();
        doReturn(true).when(plugin).worldEnabled(any());
        doReturn(true).when(plugin).near(player, stone);
        doReturn(true).when(plugin).permission(player, "lumistones.use");
        doNothing().when(plugin).activate(player, stone);
        doNothing().when(plugin).showDialog(eq(player), any());
        var stones = new LinkedHashMap<>(Map.of(stone.id(), stone));
        for (var entry : Map.of("stones", stones, "sessions", sessions, "model", model,
                "dialogs", dialogs, "discoveries", new HashMap<>()).entrySet()) {
            var field = Lumistones.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(plugin, entry.getValue());
        }
    }

    private String token() { return sessions.get(player.getUniqueId()).token().toString(); }

    @Test void bypassedClaimClickOnlyIssuesTravelActionsEvenForTheOwner() {
        plugin.click(player, stone, false);
        String travel = token();
        plugin.onCommand(player, null, "ls", new String[]{"edit", travel, "set-private"});
        plugin.onCommand(player, null, "ls", new String[]{"edit", travel, "back"});
        assertEquals(stone, plugin.stones.get(stone.id()));
        assertEquals(travel, token());
        verifyNoInteractions(model);
        verify(plugin, times(1)).showDialog(eq(player), any());
    }

    @Test void managementAndIconPickerCanStillEditButOldTokensExpire() {
        plugin.click(player, stone, true);
        String management = token();
        plugin.onCommand(player, null, "ls", new String[]{"edit", management, "icon"});
        assertNotEquals(management, token());
        plugin.onCommand(player, null, "ls", new String[]{"edit", management, "set-private"});
        plugin.onCommand(player, null, "ls", new String[]{"edit", token(), "set-icon", "STAR"});
        assertEquals(stone.withIcon("STAR"), plugin.stones.get(stone.id()));
    }

    @Test void managementTravelButtonSwitchesToATravelToken() {
        dialogs.manage(player, stone);
        String management = token();
        plugin.onCommand(player, null, "ls", new String[]{"edit", management, "travel", "Home"});
        assertNotEquals(management, token());
        assertTrue(sessions.get(player.getUniqueId()).allows("choose", "filter:own"));
        assertFalse(sessions.get(player.getUniqueId()).allows("edit", "back"));
    }

    @Test void resetRequiresItsOwnConfirmationAndAllowsOnlyConfirmOrCancel() {
        dialogs.manage(player, stone);
        plugin.onCommand(player, null, "ls", new String[]{"edit", token(), "confirm-reset"});
        assertEquals(stone, plugin.stones.get(stone.id()));
        plugin.onCommand(player, null, "ls", new String[]{"edit", token(), "reset"});
        String confirmation = token();
        plugin.onCommand(player, null, "ls", new String[]{"edit", confirmation, "set-private"});
        assertEquals(stone, plugin.stones.get(stone.id()));
        plugin.onCommand(player, null, "ls", new String[]{"edit", confirmation, "back"});
        assertNotEquals(confirmation, token());
        plugin.onCommand(player, null, "ls", new String[]{"edit", token(), "reset"});
        plugin.onCommand(player, null, "ls", new String[]{"edit", token(), "confirm-reset"});
        assertEquals(stone.reset(false), plugin.stones.get(stone.id()));
    }
}
