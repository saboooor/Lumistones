package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.mockito.Mockito.*;

class WaystoneEffectsTest {
    final Lumistones plugin = mock(Lumistones.class);
    final WaystoneEffects effects = new WaystoneEffects(plugin);
    final YamlConfiguration config = new YamlConfiguration();
    final Map<UUID, Stone> stones = spy(new LinkedHashMap<>());
    final World world = mock(World.class);

    @BeforeEach void setup() throws Exception {
        var field = Lumistones.class.getDeclaredField("stones");
        field.setAccessible(true); field.set(plugin, stones);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.worldEnabled(world)).thenReturn(true);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
    }
    private void stone(UUID worldId, int x, int z) {
        UUID id = UUID.randomUUID();
        stones.put(id, new Stone(id, id, worldId, x, 64, z, "Stone", false));
    }
    private Player viewer(World world, double x, double y, double z) {
        Player player = mock(Player.class);
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(new Location(world, x, y, z));
        return player;
    }
    private void tick(Player... players) {
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenAnswer(ignored -> List.of(players));
            effects.ambient();
        }
    }
    @Test void radiusIsInclusiveAndThreeDimensionalAcrossNegativeCellBoundaries() {
        stone(world.getUID(), -65, -1);
        Player edge = viewer(world, -32.5, 65.2, -.5);
        Player far = viewer(world, -32.49, 65.2, -.5);
        Player above = viewer(world, -64.5, 97.21, -.5);
        Player opposite = viewer(world, -64.5, 65.2, -32.5);
        tick(edge, far, above, opposite);
        Location center = new Location(world, -64.5, 65.2, -.5);
        for (Player player : List.of(edge, opposite))
            verify(player).spawnParticle(Particle.ENCHANT, center, 12, .65, .8, .65, .3);
        for (Player player : List.of(far, above))
            verify(player, never()).spawnParticle(any(), any(Location.class), anyInt(), anyDouble(), anyDouble(), anyDouble(), anyDouble());
        verify(plugin).worldEnabled(world);
    }
    @Test void onlyNearbyChunksAreCheckedAndEachPositionIsReadOnce() {
        UUID id = world.getUID();
        for (int i = 0; i < 1000; i++) stone(id, 1000 + i, 0);
        stone(UUID.randomUUID(), 0, 0);
        stone(id, 0, 0); stone(id, 16, 0); stone(id, -16, 0);
        when(world.isChunkLoaded(-1, 0)).thenReturn(false);
        Player player = viewer(world, .5, 65.2, .5);
        tick(player);
        verify(player).getLocation();
        verify(player, times(2)).spawnParticle(eq(Particle.ENCHANT), any(Location.class), eq(12), eq(.65), eq(.8), eq(.65), eq(.3));
        verify(world, times(3)).isChunkLoaded(anyInt(), anyInt());
        verify(world, never()).getPlayers();
        verify(world, never()).getChunkAt(anyInt(), anyInt());
    }
    @Test void noRegistryScanWithoutEnabledViewers() {
        stone(world.getUID(), 0, 0);
        Player player = viewer(world, 0, 64, 0);
        tick();
        when(plugin.worldEnabled(world)).thenReturn(false);
        tick(player);
        config.set("effects.enchantment-particles", false);
        tick(player);
        verify(plugin).worldEnabled(world);
        verify(stones, never()).values();
        verify(player, never()).getLocation();
        verify(world, never()).isChunkLoaded(anyInt(), anyInt());
    }
}
