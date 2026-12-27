package ca.saboor.lumistones;

import ca.saboor.lumistones.DialogView.MultiActionDialog;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DiscoveryPagesTest {
    final Stone stone = new Stone(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0, 64, 0, "Market", false);

    @Test void eachDiscoveryAppearsOnceAcrossPagesIncludingTiedNames() {
        Map<UUID, String> names = new LinkedHashMap<>();
        for (int i = 33; i > 0; i--) names.put(new UUID(0, i), i % 2 == 0 ? "Alex" : "alex");
        List<String> commands = new ArrayList<>();
        for (int page = 1; page <= 3; page++) {
            var menu = Dialogs.discoveryDetails(stone, "token", names, page);
            assertTrue(menu.getBase().body().getFirst().contents().toPlainText().startsWith("33 players · Page " + page + " of 3"));
            var actions = menu.actions().stream().map(button -> button.action().command()).toList();
            assertEquals("/lumistones edit token back", actions.getFirst());
            assertEquals(page > 1, actions.contains("/lumistones edit token discovery-page " + (page - 1)));
            assertEquals(page < 3, actions.contains("/lumistones edit token discovery-page " + (page + 1)));
            commands.addAll(actions.stream().filter(command -> command.contains(" forget-player ")).toList());
        }
        assertEquals(33, commands.size());
        for (int i = 1; i <= 33; i++)
            assertEquals("/lumistones edit token forget-player " + new UUID(0, i) + (i <= 16 ? "" : i <= 32 ? " 2" : " 3"), commands.get(i - 1));
        assertEquals(Dialogs.discoveryDetails(stone, "token", names, 3).actions(),
                Dialogs.discoveryDetails(stone, "token", names, Integer.MAX_VALUE).actions());
    }

    @Test void navigationAndRemovalUseLiveDiscoveriesAndRespectTheManagementSession() throws Exception {
        var plugin = mock(Lumistones.class, CALLS_REAL_METHODS);
        var player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(stone.owner());
        doReturn(new YamlConfiguration()).when(plugin).getConfig();
        doReturn(true).when(plugin).near(player, stone);
        List<MultiActionDialog> shown = new ArrayList<>();
        doAnswer(call -> shown.add(call.getArgument(1))).when(plugin).showDialog(eq(player), any());
        var dialogs = new Dialogs(plugin);
        Map<UUID, Lumistones.Session> sessions = new HashMap<>();
        Map<UUID, Set<UUID>> discoveries = new HashMap<>();
        for (int i = 1; i <= 18; i++) discoveries.put(new UUID(0, i), new HashSet<>(Set.of(stone.id())));
        for (var entry : Map.of("stones", Map.of(stone.id(), stone), "sessions", sessions, "model", mock(StoneModel.class),
                "dialogs", dialogs, "discoveries", discoveries).entrySet()) {
            var field = Lumistones.class.getDeclaredField(entry.getKey());
            field.setAccessible(true); field.set(plugin, entry.getValue());
        }
        dialogs.manage(player, stone);
        String token = sessions.get(stone.owner()).token().toString();
        var offline = mock(OfflinePlayer.class);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getOfflinePlayer(any(UUID.class))).thenReturn(offline);
            plugin.onCommand(player, null, "ls", new String[]{"edit", token, "discovery-page", "2"});
            assertEquals(4, shown.getLast().actions().size());
            assertEquals("/lumistones edit " + token + " discovery-page 1", shown.getLast().actions().get(1).action().command());
            UUID last = new UUID(0, 18);
            for (String invalid : List.of("-1", "0", "2147483648", "bad"))
                plugin.onCommand(player, null, "ls", new String[]{"edit", token, "forget-player", last.toString(), invalid});
            assertTrue(discoveries.get(last).contains(stone.id()));
            assertEquals(2, shown.size());
            for (int i = 18; i >= 17; i--) {
                String remove = shown.getLast().actions().getLast().action().command();
                plugin.onCommand(player, null, "ls", remove.substring("/lumistones ".length()).split(" "));
                assertTrue(discoveries.get(new UUID(0, i)).isEmpty());
            }
            assertEquals(3, shown.get(2).actions().size());
            assertEquals(17, shown.getLast().actions().size());
            assertTrue(shown.getLast().actions().stream().noneMatch(button -> button.action().command().contains("discovery-page")));
            assertEquals("Market", plugin.stones.get(stone.id()).name());
            sessions.clear();
            plugin.onCommand(player, null, "ls", new String[]{"edit", token, "discovery-page", "1"});
            assertEquals(4, shown.size());
        }
    }
}
