package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerTeleportEvent;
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

    private String addStone(YamlConfiguration data, String name, int x) {
        String id = UUID.randomUUID().toString();
        var stone = data.createSection("stones." + id);
        stone.set("name", name);
        stone.set("owner", player.getUniqueId().toString());
        stone.set("world", world.getUID().toString());
        stone.set("x", x);
        stone.set("y", 65);
        stone.set("z", 128);
        return id;
    }

    @Test void disableDuringWarmupAndReenableReloadsSavedStonesWithoutResumingTravel() throws Exception {
        String id = readyForTravel();
        var origin = player.getLocation();
        command("tp", id);
        server.getPluginManager().disablePlugin(plugin);
        assertTrue(read(stones).contains("stones." + id));
        enable();
        configureCommandTravel();
        server.getScheduler().performTicks(21);
        assertEquals(origin, player.getLocation());
        assertEquals(5, player.getLevel());
        command("tp", id);
        server.getScheduler().performTicks(21);
        assertEquals(0, player.getLocation().distance(new Location(world, 129.5, 65, 128.5)), 0.01);
        assertEquals(4, player.getLevel());
    }

    @Test void reenableHonoursRestoredBackupWithoutResurrectingOldRecords() throws Exception {
        String id = readyForTravel();
        server.getPluginManager().disablePlugin(plugin);
        new YamlConfiguration().save(stones);
        enable();
        server.getPluginManager().disablePlugin(plugin);
        var restored = read(stones);
        assertFalse(restored.contains("stones." + id));
        assertFalse(restored.getStringList("discoveries." + player.getUniqueId()).contains(id));
    }

    @Test void invalidVisitSectionCanBeRepairedAndEnabledWithoutDuplicateRecords() throws Exception {
        var data = new YamlConfiguration();
        String id = addStone(data, "Home", 128);
        data.set("world-discoveries", "invalid");
        data.save(stones);
        String original = Files.readString(stones.toPath());
        assertThrows(IllegalStateException.class, plugin::onEnable);
        plugin.onDisable();
        assertEquals(original, Files.readString(stones.toPath()));
        data.set("world-discoveries", null);
        data.save(stones);
        enable();
        server.getPluginManager().disablePlugin(plugin);
        assertTrue(read(stones).contains("stones." + id));
    }

    @Test void malformedLegacyVisibilityStillPreventsOverwritingTheSave() throws Exception {
        var data = new YamlConfiguration();
        String id = addStone(data, "Old Home", 128);
        data.set("stones." + id + ".public", "invalid");
        data.save(stones);
        String original = Files.readString(stones.toPath());

        var error = assertThrows(IllegalStateException.class, plugin::onEnable);
        assertTrue(error.getCause().getMessage().contains("stones." + id + ".public"));
        plugin.onDisable();
        assertEquals(original, Files.readString(stones.toPath()));
    }

    @Test void legacyPublicFlagCannotPublishAStoneWhenGlobalTravelIsEnabled() throws Exception {
        var visitor = server.addPlayer("Sam");
        var data = new YamlConfiguration();
        String legacy = addStone(data, "Old Home", 128);
        String global = addStone(data, "Global Station", 256);
        data.set("stones." + legacy + ".public", true);
        data.set("stones." + global + ".public", true);
        data.set("stones." + global + ".private", false);
        String activations = "discoveries." + player.getUniqueId();
        data.set(activations, List.of(legacy));
        data.save(stones);
        enable();
        plugin.getConfig().set("waystones.public.enabled", true);
        configureCommandTravel();
        for (int x : List.of(128, 256)) {
            placeAnchor(x);
            world.getBlockAt(x + 1, 64, 128).setType(Material.STONE);
        }
        visitor.setLevel(5);
        var origin = visitor.getLocation();
        assertTrue(server.execute("lumistones", visitor, "tp", legacy).hasSucceeded());
        server.getScheduler().performTicks(21);
        assertEquals(origin, visitor.getLocation());
        assertEquals(5, visitor.getLevel());
        assertTrue(server.execute("lumistones", visitor, "tp", global).hasSucceeded());
        server.getScheduler().performTicks(21);
        assertEquals(0, visitor.getLocation().distance(new Location(world, 257.5, 65, 128.5)), 0.01);
        assertEquals(4, visitor.getLevel());

        var command = Objects.requireNonNull(server.getPluginCommand("lumistones"));
        assertEquals(List.of(global), command.tabComplete(visitor, "ls", new String[]{"tp", ""}));
        assertEquals(Set.of(legacy, global), Set.copyOf(command.tabComplete(player, "ls", new String[]{"tp", ""})));
        server.getPluginManager().disablePlugin(plugin);
        var saved = read(stones);
        assertFalse(saved.getBoolean("stones." + legacy + ".private", true));
        assertFalse(saved.getBoolean("stones." + legacy + ".public", true));
        assertTrue(saved.getBoolean("stones." + global + ".public"));
        assertEquals(List.of(legacy), saved.getStringList(activations));
        assertTrue(saved.getStringList("discoveries." + visitor.getUniqueId()).isEmpty());
    }

    private String travelFixture() throws Exception {
        var data = new YamlConfiguration();
        String id = addStone(data, "North Home", 128);
        data.set("discoveries." + player.getUniqueId(), List.of(id));
        data.save(stones);
        enable();
        configureCommandTravel();
        placeAnchor(128);
        player.setLevel(5);
        return id;
    }

    private void configureCommandTravel() {
        plugin.getConfig().set("teleport.command-travel", true);
        plugin.getConfig().set("teleport.warmup-seconds", 1);
        plugin.getConfig().set("effects.teleport-particles", false);
        plugin.getConfig().set("effects.teleport-title", false);
        plugin.getConfig().set("effects.enchantment-particles", false);
        plugin.getConfig().set("teleport-sound", "NONE");
    }

    private void placeAnchor(int x) {
        var base = world.getBlockAt(x, 65, 128);
        var top = base.getRelative(0, 1, 0);
        base.setType(Material.POLISHED_TUFF_WALL);
        top.setType(Material.POLISHED_TUFF_WALL);
    }

    private String readyForTravel() throws Exception {
        String id = travelFixture();
        world.getBlockAt(129, 64, 128).setType(Material.STONE);
        plugin.getConfig().set("teleport.cooldown-seconds", 60);
        return id;
    }

    @Test void breakingTheUpperWallDuringWarmupLeavesXpAndCooldownUntouched() throws Exception {
        String id = readyForTravel();
        var origin = player.getLocation();
        command("tp", id);
        world.getBlockAt(128, 66, 128).setType(Material.AIR);
        server.getScheduler().performTicks(21);
        assertEquals(origin, player.getLocation());
        assertEquals(5, player.getLevel());

        placeAnchor(128);
        command("tp", id);
        server.getScheduler().performTicks(21);
        assertEquals(0, player.getLocation().distance(new Location(world, 129.5, 65, 128.5)), 0.01);
        assertEquals(4, player.getLevel());
    }

    @Test void savedSingleWallAnchorRemainsUsableWithTallerServerDefault() throws Exception {
        var data = new YamlConfiguration();
        String id = addStone(data, "Old Home", 128);
        data.set("stones." + id + ".anchor-height", 1);
        data.set("discoveries." + player.getUniqueId(), List.of(id));
        data.save(stones);
        enable();
        configureCommandTravel();
        world.getBlockAt(128, 65, 128).setType(Material.POLISHED_TUFF_WALL);
        world.getBlockAt(129, 64, 128).setType(Material.STONE);
        player.setLevel(5);

        command("tp", id);
        server.getScheduler().performTicks(21);
        assertEquals(0, player.getLocation().distance(new Location(world, 129.5, 65, 128.5)), 0.01);
        assertEquals(4, player.getLevel());
    }

    @Test void higherPriceDuringWarmupRequiresAnotherSelectionAndDoesNotStartCooldown() throws Exception {
        String id = readyForTravel();
        var origin = player.getLocation();
        command("tp", id);
        plugin.getConfig().set("xp.minimum-cost.levels", 3);
        server.getScheduler().performTicks(21);
        assertEquals(origin, player.getLocation());
        assertEquals(5, player.getLevel());

        command("tp", id);
        server.getScheduler().performTicks(21);
        assertEquals(0, player.getLocation().distance(new Location(world, 129.5, 65, 128.5)), 0.01);
        assertEquals(2, player.getLevel());
    }

    @Test void lowerPriceDuringWarmupIsPassedOnToThePlayer() throws Exception {
        String id = readyForTravel();
        plugin.getConfig().set("xp.minimum-cost.levels", 3);
        command("tp", id);
        plugin.getConfig().set("xp.minimum-cost.levels", 1);
        server.getScheduler().performTicks(21);
        assertEquals(4, player.getLevel());
    }

    @Test void cancelledTeleportCallbackCannotQueueASecondCharge() throws Exception {
        String id = readyForTravel();
        var origin = player.getLocation();
        var listener = new Listener() {
            int attempts;
            @EventHandler public void intercept(PlayerTeleportEvent event) {
                if (event.getPlayer() != player || ++attempts > 1) return;
                event.setCancelled(true);
                command("tp", id);
            }
        };
        server.getPluginManager().registerEvents(listener, plugin);
        command("tp", id);
        server.getScheduler().performTicks(45);
        assertEquals(1, listener.attempts);
        assertEquals(origin, player.getLocation());
        assertEquals(5, player.getLevel());
        command("tp", id);
        server.getScheduler().performTicks(21);
        assertEquals(2, listener.attempts);
        assertEquals(4, player.getLevel());
        command("tp", id);
        server.getScheduler().performTicks(21);
        assertEquals(2, listener.attempts);
    }

    @Test void cancelledMovementAndLookingAroundDoNotInterruptWarmup() throws Exception {
        String id = readyForTravel();
        server.getPluginManager().registerEvents(new Listener() {
            @EventHandler public void cancelCommand(PlayerTeleportEvent event) {
                if (event.getCause() == PlayerTeleportEvent.TeleportCause.COMMAND) event.setCancelled(true);
            }
        }, plugin);
        command("tp", id);
        var origin = player.getLocation();
        assertFalse(player.teleport(origin.clone().add(3, 0, 0), PlayerTeleportEvent.TeleportCause.COMMAND));
        origin.setYaw(90);
        assertTrue(player.teleport(origin));
        server.getScheduler().performTicks(21);
        assertEquals(4, player.getLevel());
        assertEquals(90, player.getLocation().getYaw());
    }

    @Test void veryLongCooldownCannotWrapIntoAnExpiredTime() throws Exception {
        String id = readyForTravel();
        plugin.getConfig().set("teleport.cooldown-seconds", Long.MAX_VALUE);
        command("tp", id);
        server.getScheduler().performTicks(21);
        command("tp", id);
        server.getScheduler().performTicks(21);
        assertEquals(4, player.getLevel());
    }

    @Test void teleportAwayAndBackStillInterruptsWarmup() throws Exception {
        String id = readyForTravel();
        var origin = player.getLocation();
        command("tp", id);
        assertTrue(player.teleport(origin.clone().add(10, 0, 0)));
        assertTrue(player.teleport(origin));
        server.getScheduler().performTicks(21);
        assertEquals(origin, player.getLocation());
        assertEquals(5, player.getLevel());
    }

    @Test void travelChargesOnlyOnArrivalAndRetrievalPreservesTheSavedStone() throws Exception {
        String id = travelFixture();
        var base = world.getBlockAt(128, 65, 128);
        var top = base.getRelative(0, 1, 0);
        String discoveries = "discoveries." + player.getUniqueId();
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

    private YamlConfiguration flightPlot() {
        var data = new YamlConfiguration();
        var zone = data.createSection("zones.plot");
        zone.set("owner", player.getUniqueId().toString());
        zone.set("world", world.getUID().toString());
        zone.set("x", 0);
        zone.set("y", 65);
        zone.set("z", 0);
        return data;
    }

    @Test void flightGrantIsRecordedAndClearedOnExitAndShutdown() throws Exception {
        flightPlot().save(zones);
        enable();
        checkFlight(0, true);
        checkFlight(-32, false);
        checkFlight(0, true);
        server.getPluginManager().disablePlugin(plugin);
        assertFalse(player.getAllowFlight());
        assertTrue(read(zones).getStringList("granted-flight").isEmpty());
    }

    private void withBlockedSave(File file, Runnable action) throws Exception {
        // Block writes to one file without depending on filesystem permissions.
        var blocked = Files.createDirectory(file.toPath().resolveSibling(file.getName() + ".tmp"));
        try {
            action.run();
        } finally {
            Files.delete(blocked);
        }
    }

    @Test void retryAfterRepeatedFailuresSavesLatestVisitsAndStoneRemoval() throws Exception {
        String id = readyForTravel();
        withBlockedSave(stones, () -> {
            server.addPlayer("Sam");
            server.getScheduler().performTicks(105);
            command("remove", id);
        });
        String visits = "world-discoveries." + server.getPlayer("Sam").getUniqueId();
        var old = read(stones);
        assertTrue(old.contains("stones." + id));
        assertFalse(old.contains(visits));
        server.getScheduler().performTicks(120);
        var saved = read(stones);
        assertFalse(saved.contains("stones." + id));
        assertFalse(saved.getStringList("discoveries." + player.getUniqueId()).contains(id));
        assertEquals(List.of(world.getUID().toString()), saved.getStringList(visits));
    }

    @Test void shutdownFlushesStoneRemovalBeforeScheduledRetry() throws Exception {
        String id = readyForTravel();
        withBlockedSave(stones, () -> command("remove", id));
        assertTrue(read(stones).contains("stones." + id));
        server.getPluginManager().disablePlugin(plugin);
        assertFalse(read(stones).contains("stones." + id));
        Files.writeString(stones.toPath(), "# offline backup\n");
        server.getScheduler().performTicks(120);
        assertEquals("# offline backup\n", Files.readString(stones.toPath()));
    }

    // MockBukkit doesn't populate structures. Complete a roll on the listener registered by the JAR.
    private void finishGeneration(UUID id) {
        var generation = HandlerList.getRegisteredListeners(plugin).stream()
                .map(listener -> listener.getListener())
                .filter(listener -> listener.getClass().getSimpleName().equals("NaturalWaystones"))
                .findFirst().orElseThrow();
        try {
            var finish = generation.getClass().getDeclaredMethod("finish", UUID.class);
            finish.setAccessible(true);
            finish.invoke(generation, id);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test void lastStructureRollIsRetriedWithoutAnotherChunkPopulation() throws Exception {
        File history = new File(plugin.getDataFolder(), "natural-generation.yml");
        enable();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        finishGeneration(first);
        withBlockedSave(history, () -> finishGeneration(second));
        assertEquals(List.of(first.toString()), read(history).getStringList("finished"));
        server.getScheduler().performTicks(120);
        assertEquals(Set.of(first.toString(), second.toString()), Set.copyOf(read(history).getStringList("finished")));
    }

    @Test void shutdownFlushesUnsavedGenerationHistory() throws Exception {
        File history = new File(plugin.getDataFolder(), "natural-generation.yml");
        enable();
        UUID id = UUID.randomUUID();
        withBlockedSave(history, () -> finishGeneration(id));
        assertFalse(history.exists());
        server.getPluginManager().disablePlugin(plugin);
        assertTrue(history.exists());
        assertEquals(List.of(id.toString()), read(history).getStringList("finished"));
    }

    @Test void failedFlightGrantIsSavedAfterStorageRecoversWithoutAnotherPlayerChange() throws Exception {
        var data = flightPlot();
        String offline = UUID.randomUUID().toString();
        data.set("granted-flight", List.of(offline));
        data.save(zones);
        enable();
        assertTrue(player.teleport(new Location(world, .5, 65, .5)));
        withBlockedSave(zones, () -> server.getScheduler().performTicks(11));
        assertTrue(player.getAllowFlight());
        assertEquals(List.of(offline), read(zones).getStringList("granted-flight"));

        server.getScheduler().performTicks(120);
        assertEquals(Set.of(offline, player.getUniqueId().toString()),
                new HashSet<>(read(zones).getStringList("granted-flight")));
    }

    @Test void failedRemovalOfLastRecoveredGrantRetriesWithNoZonesLeft() throws Exception {
        var data = new YamlConfiguration();
        var stale = List.of(player.getUniqueId().toString());
        data.set("granted-flight", stale);
        data.save(zones);
        player.setAllowFlight(true);
        enable();
        withBlockedSave(zones, () -> server.getScheduler().performTicks(11));
        assertFalse(player.getAllowFlight());
        assertEquals(stale, read(zones).getStringList("granted-flight"));

        server.getScheduler().performTicks(120);
        assertTrue(read(zones).getStringList("granted-flight").isEmpty());
    }

    @Test void failedMarkerRemovalIsRetriedEvenWithoutFlightGrants() throws Exception {
        flightPlot().save(zones);
        enable();
        withBlockedSave(zones, () -> assertTrue(server.execute("lumistones", server.getConsoleSender(),
                "fz", "remove", "plot").hasSucceeded()));
        assertTrue(read(zones).isConfigurationSection("zones.plot"));

        server.getScheduler().performTicks(120);
        assertFalse(read(zones).contains("zones.plot"));
    }

    @Test void retryAfterReloadAndAnotherWriteFailureUsesCurrentPlayers() throws Exception {
        flightPlot().save(zones);
        enable();
        player.setOp(true);
        var next = server.addPlayer("Sam");
        next.setGameMode(GameMode.SURVIVAL);
        var inside = new Location(world, .5, 65, .5);
        var outside = new Location(world, -32, 65, .5);
        assertTrue(player.teleport(inside));
        assertTrue(next.teleport(outside));
        withBlockedSave(zones, () -> {
            server.getScheduler().performTicks(11);
            assertTrue(player.getAllowFlight());
            command("reload");
            server.getScheduler().performTicks(110);
            assertTrue(player.teleport(outside));
            assertTrue(next.teleport(inside));
            server.getScheduler().performTicks(20);
        });
        assertFalse(player.getAllowFlight());
        assertTrue(next.getAllowFlight());
        assertTrue(read(zones).getStringList("granted-flight").isEmpty());

        server.getScheduler().performTicks(100);
        assertEquals(List.of(next.getUniqueId().toString()), read(zones).getStringList("granted-flight"));
    }

    private void checkFlight(int x, boolean expected) throws Exception {
        assertTrue(player.teleport(new Location(world, x + .5, 65, .5)));
        server.getScheduler().performTicks(11);
        assertEquals(expected, player.getAllowFlight());
        var grants = read(zones).getStringList("granted-flight");
        assertEquals(expected, grants.contains(player.getUniqueId().toString()));
    }
}
