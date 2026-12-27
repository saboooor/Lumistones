package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import java.io.File;
import java.nio.file.Files;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PackagedPluginTest {
    private ServerMock server;
    private World world;
    private Plugin plugin;
    private PlayerMock player;
    private File stones, zones;

    @BeforeEach void setup() throws Exception {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        plugin = MockBukkit.loadJar(new File(System.getProperty("lumistones.jar")));
        // MockBukkit's JAR loader registers commands, but skips plugin.yml permissions.
        plugin.getPluginMeta().getPermissions().forEach(server.getPluginManager()::addPermission);
        var folder = Files.createDirectories(plugin.getDataFolder().toPath());
        stones = folder.resolve("stones.yml").toFile();
        zones = folder.resolve("flight-zones.yml").toFile();
        player = server.addPlayer("Alex");
        player.setGameMode(GameMode.SURVIVAL);
    }

    @AfterEach void close() { MockBukkit.unmock(); }

    private void enable() {
        server.getPluginManager().enablePlugin(plugin);
        assertTrue(plugin.isEnabled());
    }

    private void command(String... args) {
        assertTrue(server.execute("lumistones", player, args).hasSucceeded());
    }

    private static YamlConfiguration read(File file) throws Exception {
        var data = new YamlConfiguration();
        data.load(file);
        return data;
    }

    @Test void firstRunInstallsResourcesAndRecordsWorldVisitsAcrossReload() throws Exception {
        enable();
        assertTrue(new File(plugin.getDataFolder(), "config.yml").isFile());
        assertTrue(new File(plugin.getDataFolder(), "model.yml").isFile());
        var visitor = server.addPlayer("Sam");
        player.setOp(true);
        command("give", visitor.getName(), "scroll");
        assertTrue(visitor.getInventory().contains(Material.PAPER));
        plugin.getConfig().set("teleport.command-travel", true);
        command("reload");
        assertFalse(plugin.getConfig().getBoolean("teleport.command-travel"));
        assertNotNull(server.getRecipe(new NamespacedKey(plugin, "waystone")));
        server.getPluginManager().disablePlugin(plugin);
        assertFalse(plugin.isEnabled());
        var saved = read(stones);
        for (var user : List.of(player, visitor)) {
            assertTrue(saved.getStringList("world-discoveries." + user.getUniqueId()).contains(world.getUID().toString()));
        }
    }

    @Test void travelChargesOnlyOnArrivalAndRetrievalPreservesTheSavedStone() throws Exception {
        String id = UUID.randomUUID().toString();
        String root = "stones." + id + ".";
        String discoveries = "discoveries." + player.getUniqueId();
        var data = new YamlConfiguration();
        data.set(root + "name", "North Home");
        data.set(root + "owner", player.getUniqueId().toString());
        data.set(root + "world", world.getUID().toString());
        data.set(root + "x", 128);
        data.set(root + "y", 65);
        data.set(root + "z", 128);
        data.set(discoveries, List.of(id));
        data.save(stones);
        enable();
        plugin.getConfig().set("teleport.command-travel", true);
        plugin.getConfig().set("teleport.warmup-seconds", 1);
        plugin.getConfig().set("effects.teleport-particles", false);
        plugin.getConfig().set("effects.teleport-title", false);
        plugin.getConfig().set("effects.enchantment-particles", false);
        plugin.getConfig().set("teleport-sound", "NONE");
        var base = world.getBlockAt(128, 65, 128);
        var top = base.getRelative(0, 1, 0);
        base.setType(Material.POLISHED_TUFF_WALL);
        top.setType(Material.POLISHED_TUFF_WALL);
        player.setLevel(5);
        var origin = player.getLocation();
        command("tp", id);
        server.getScheduler().performTicks(21);
        assertEquals(origin, player.getLocation());
        assertEquals(5, player.getLevel());

        base.getRelative(1, -1, 0).setType(Material.STONE);
        command("tp", id);
        server.getScheduler().performTicks(21);
        assertEquals(0, player.getLocation().distance(new Location(world, 129.5, 65, 128.5)), 0.01);
        assertEquals(4, player.getLevel());
        command("remove", id);
        assertTrue(base.getType().isAir());
        assertTrue(top.getType().isAir());
        var retrieved = player.getInventory().all(Material.LODESTONE).values();
        assertEquals(1, retrieved.size());
        var item = retrieved.iterator().next();
        assertEquals(1, item.getAmount());
        var tags = item.getItemMeta().getPersistentDataContainer();
        var portable = new YamlConfiguration();
        portable.loadFromString(tags.get(new NamespacedKey(plugin, "stone_data"), PersistentDataType.STRING));
        assertEquals(id, portable.getString("id"));
        assertEquals("North Home", portable.getString("name"));
        assertEquals(List.of(player.getUniqueId().toString()), portable.getStringList("discoverers"));
        var saved = read(stones);
        assertFalse(saved.contains("stones." + id));
        assertFalse(saved.getStringList(discoveries).contains(id));
    }

    @Test void flightGrantIsRecordedAndClearedOnExitAndShutdown() throws Exception {
        var data = new YamlConfiguration();
        var zone = data.createSection("zones.plot");
        zone.set("owner", player.getUniqueId().toString());
        zone.set("world", world.getUID().toString());
        zone.set("x", 0);
        zone.set("y", 65);
        zone.set("z", 0);
        data.save(zones);
        enable();
        checkFlight(0, true);
        checkFlight(-32, false);
        checkFlight(0, true);
        server.getPluginManager().disablePlugin(plugin);
        assertFalse(player.getAllowFlight());
        assertTrue(read(zones).getStringList("granted-flight").isEmpty());
    }

    private void checkFlight(int x, boolean expected) throws Exception {
        assertTrue(player.teleport(new Location(world, x + .5, 65, .5)));
        server.getScheduler().performTicks(11);
        assertEquals(expected, player.getAllowFlight());
        var grants = read(zones).getStringList("granted-flight");
        assertEquals(expected, grants.contains(player.getUniqueId().toString()));
    }
}
