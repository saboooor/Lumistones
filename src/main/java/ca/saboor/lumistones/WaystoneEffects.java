package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.entity.Player;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import java.time.Duration;
import java.util.*;

final class WaystoneEffects {
    private static final int RADIUS = 32;
    private record Cell(UUID world, int x, int z) {}
    private record Viewer(Player player, Location position) {}
    private final Lumistones plugin;
    WaystoneEffects(Lumistones plugin) { this.plugin = plugin; }
    void enable() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::ambient, 20, 20);
    }
    private static int cell(double coordinate) {
        return (int)Math.floor(coordinate / (2 * RADIUS));
    }
    void ambient() {
        if (!plugin.getConfig().getBoolean("effects.enchantment-particles", true) || plugin.stones.isEmpty()) return;
        Map<World, Boolean> enabled = new HashMap<>();
        Map<Cell, List<Viewer>> viewers = new HashMap<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            World world = player.getWorld();
            if (!enabled.computeIfAbsent(world, plugin::worldEnabled)) continue;
            UUID id = world.getUID();
            Location position = player.getLocation();
            Viewer viewer = new Viewer(player, position);
            // With cells one diameter wide, the viewing area intersects at most four cells.
            for (int x = cell(position.getX() - RADIUS); x <= cell(position.getX() + RADIUS); x++)
                for (int z = cell(position.getZ() - RADIUS); z <= cell(position.getZ() + RADIUS); z++)
                    viewers.computeIfAbsent(new Cell(id, x, z), ignored -> new ArrayList<>()).add(viewer);
        }
        if (viewers.isEmpty()) return;
        for (Stone stone : plugin.stones.values()) {
            var nearby = viewers.get(new Cell(stone.world(), cell(stone.x()), cell(stone.z())));
            if (nearby == null) continue;
            World world = nearby.getFirst().position().getWorld();
            if (!world.isChunkLoaded(stone.x() >> 4, stone.z() >> 4)) continue;
            Location center = new Location(world, stone.x() + .5, stone.y() + 1.2, stone.z() + .5);
            for (Viewer viewer : nearby) {
                if (viewer.position().distanceSquared(center) > RADIUS * RADIUS) continue;
                viewer.player().spawnParticle(Particle.ENCHANT, center, 12, .65, .8, .65, .3);
            }
        }
    }
    void arrived(Player player, Location departure, String name) {
        if (plugin.getConfig().getBoolean("effects.teleport-particles", true)) {
            burst(departure);
            burst(player.getLocation());
            // A ring around the arriving player gives the burst a distinct shape.
            Location center = player.getLocation().add(0, 1, 0);
            for (int i = 0; i < 24; i++) {
                double angle = i * Math.PI / 12;
                player.spawnParticle(Particle.REVERSE_PORTAL, center.clone().add(Math.cos(angle) * .8, 0, Math.sin(angle) * .8), 2, .05, .3, .05, .03);
            }
        }
        if (plugin.getConfig().getBoolean("effects.teleport-title", true)) {
            player.showTitle(Title.title(Component.text(name, NamedTextColor.LIGHT_PURPLE), Component.empty(),
                    Title.Times.times(Duration.ofMillis(150), Duration.ofMillis(600), Duration.ofMillis(250))));
        }
    }
    private void burst(Location location) {
        if (location.getWorld() != null) location.getWorld().spawnParticle(Particle.PORTAL, location.clone().add(0, 1, 0), 70, .5, .8, .5, .6);
    }
}
