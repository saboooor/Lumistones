package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import java.util.*;
import static org.mockito.Mockito.*;

class TravelWarmupTest {
    private final Lumistones plugin = mock(Lumistones.class, CALLS_REAL_METHODS);
    private final Player player = mock(Player.class);
    private final World world = mock(World.class);
    private final Stone target = new Stone(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 48, 64, 16, "Home", false);
    private final BukkitScheduler scheduler = mock(BukkitScheduler.class);
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach void setup() throws Exception {
        var config = new YamlConfiguration();
        config.set("teleport.command-travel", true);
        config.set("teleport.warmup-seconds", 2);
        config.set("teleport.cross-world", true);
        config.set("teleport-sound", "NONE");
        config.set("enabled-worlds.world.name", "Overworld");
        doReturn(config).when(plugin).getConfig();
        when(world.getName()).thenReturn("world");
        when(world.getUID()).thenReturn(target.world());
        when(world.getMaxHeight()).thenReturn(320);
        when(world.getChunkAt(3, 1)).thenReturn(mock(Chunk.class));
        when(world.getBlockAt(any(Location.class))).thenReturn(mock(Block.class));
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.isOnline()).thenReturn(true);
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(new Location(world, 0, 64, 0));
        when(player.hasPermission("lumistones.use")).thenReturn(true);
        when(player.getLevel()).thenReturn(10);
        var index = new StoneIndex();
        index.byId.put(target.id(), target);
        for (var entry : Map.of("index", index, "stones", index.byId, "placing", new HashMap<>(), "effects", mock(WaystoneEffects.class),
                "discoveries", Map.of(player.getUniqueId(), new HashSet<>(Set.of(target.id()))),
                "sessions", new HashMap<>(), "pending", new HashMap<>(), "cooldowns", new HashMap<>()).entrySet()) {
            var field = Lumistones.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(plugin, entry.getValue());
        }
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
        bukkit.when(() -> Bukkit.getWorld(target.world())).thenReturn(world);
        when(scheduler.runTaskLater(eq(plugin), any(Runnable.class), eq(40L))).thenReturn(mock(BukkitTask.class));
    }

    @AfterEach void close() { bukkit.close(); }

    private Runnable startTravel() {
        plugin.onCommand(player, null, "ls", new String[]{"tp", target.id().toString()});
        var task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runTaskLater(eq(plugin), task.capture(), eq(40L));
        return task.getValue();
    }

    private Chunk prepareLanding() {
        var anchor = mock(Block.class);
        when(anchor.getType()).thenReturn(Material.POLISHED_TUFF_WALL);
        when(world.getBlockAt(48, 64, 16)).thenReturn(anchor);
        when(world.getBlockAt(48, 65, 16)).thenReturn(anchor);
        var border = mock(WorldBorder.class);
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any())).thenReturn(true);
        Block feet = mock(Block.class), head = mock(Block.class), floor = mock(Block.class);
        when(world.getBlockAt(any(Location.class))).thenReturn(feet);
        when(feet.getRelative(0, 1, 0)).thenReturn(head);
        when(feet.getRelative(0, -1, 0)).thenReturn(floor);
        for (Block block : List.of(feet, head)) {
            when(block.getWorld()).thenReturn(world);
            when(block.isEmpty()).thenReturn(true);
        }
        Material solid = mock(Material.class);
        when(solid.isSolid()).thenReturn(true);
        when(solid.isOccluding()).thenReturn(true);
        when(floor.getType()).thenReturn(solid);
        return world.getChunkAt(3, 1);
    }

    @Test void privacyChangeInChunkLoadListenerPreventsTeleport() {
        Chunk chunk = prepareLanding();
        when(chunk.load()).thenAnswer(call -> {
            plugin.stones.put(target.id(), target.visibility(true));
            return true;
        });
        startTravel().run();
        verify(chunk).load();
        verify(player, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
        verify(player, never()).giveExpLevels(anyInt());
    }

    @Test void priceIncreaseInChunkLoadListenerRequiresANewSelection() {
        Chunk chunk = prepareLanding();
        when(chunk.load()).thenAnswer(call -> {
            plugin.getConfig().set("xp.minimum-cost.levels", 3);
            return true;
        });
        startTravel().run();
        verify(player, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
        verify(player).sendMessage(contains("cost increased"));
    }

    @Test void cheaperTravelAfterLoadingChargesTheLowerPriceAndStartsCooldown() {
        plugin.getConfig().set("teleport.cooldown-seconds", 60);
        plugin.getConfig().set("xp.minimum-cost.levels", 3);
        Chunk chunk = prepareLanding();
        when(chunk.load()).thenAnswer(call -> {
            plugin.getConfig().set("xp.minimum-cost.levels", 1);
            return true;
        });
        when(player.teleport(any(Location.class), eq(PlayerTeleportEvent.TeleportCause.PLUGIN))).thenReturn(true);
        startTravel().run();
        verify(player).giveExpLevels(-1);
        plugin.onCommand(player, null, "ls", new String[]{"tp", target.id().toString()});
        verify(player).sendMessage(contains("recharging"));
    }

    private MockedStatic<EconomyPayment> paidTrip(Cost cost, Runnable duringWithdrawal) {
        when(prepareLanding().isLoaded()).thenReturn(true);
        doReturn(cost).when(plugin).travelCost(player, target, false);
        var economy = mockStatic(EconomyPayment.class);
        economy.when(() -> EconomyPayment.affordable(player, cost)).thenReturn(true);
        economy.when(() -> EconomyPayment.transaction("withdrawPlayer", player, cost.money())).thenAnswer(call -> {
            duringWithdrawal.run();
            return true;
        });
        return economy;
    }

    @Test void revocationDuringWithdrawalRefundsMoneyAndPreventsTeleport() {
        var cost = new Cost(2, 12.5);
        try (var economy = paidTrip(cost, () -> when(player.hasPermission("lumistones.use")).thenReturn(false))) {
            startTravel().run();
            economy.verify(() -> EconomyPayment.transaction("withdrawPlayer", player, cost.money()));
            economy.verify(() -> EconomyPayment.refund(player, new Cost(0, cost.money())));
            verify(player, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
            verify(player, never()).giveExpLevels(anyInt());
            verify(player, times(1)).sendMessage(contains("cancelled"));
        }
    }

    @Test void manualInterruptionDuringWithdrawalRefundsOnceAndAllowsAnotherTrip() {
        var cost = new Cost(2, 12.5);
        try (var economy = paidTrip(cost, () -> plugin.onCommand(player, null, "ls", new String[]{"cancel"}))) {
            startTravel().run();
            economy.verify(() -> EconomyPayment.refund(player, new Cost(0, cost.money())));
            verify(player, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
            verify(player).sendMessage(contains("interrupted"));
            plugin.onCommand(player, null, "ls", new String[]{"tp", target.id().toString()});
            verify(scheduler, times(2)).runTaskLater(eq(plugin), any(Runnable.class), eq(40L));
        }
    }

    @Test void unchangedPaidTripWithdrawsAndTeleportsExactlyOnce() {
        var cost = new Cost(2, 12.5);
        try (var economy = paidTrip(cost, () -> {})) {
            when(player.teleport(any(Location.class), eq(PlayerTeleportEvent.TeleportCause.PLUGIN))).thenReturn(true);
            startTravel().run();
            economy.verify(() -> EconomyPayment.transaction("withdrawPlayer", player, cost.money()));
            economy.verify(() -> EconomyPayment.refund(any(), any()), never());
            verify(player).teleport(any(Location.class), eq(PlayerTeleportEvent.TeleportCause.PLUGIN));
            verify(player).giveExpLevels(-2);
        }
    }

    @Test void reusedIdCannotSendPlayerToOldCoordinatesOrANewWorld() {
        Runnable finish = startTravel();
        plugin.stones.put(target.id(), new Stone(target.id(), target.owner(), UUID.randomUUID(),
                target.x(), target.y(), target.z(), target.name(), false));
        finish.run();
        verify(world, never()).getChunkAt(anyInt(), anyInt());
        verify(player, never()).giveExpLevels(anyInt());
    }

    @Test void movingWithinTheSameWorldCancelsBeforeLookingForALanding() {
        Runnable finish = startTravel();
        plugin.stones.put(target.id(), new Stone(target.id(), target.owner(), target.world(),
                target.x(), target.y() + 1, target.z(), target.name(), false));
        finish.run();
        verify(world, never()).getChunkAt(anyInt(), anyInt());
        verify(player, never()).giveExpLevels(anyInt());
    }

    @Test void addingMoneyToACheaperXpPriceRequiresANewSelectionBeforeLoadingChunks() {
        doReturn(new Cost(2, 0), new Cost(1, 3.5)).when(plugin).travelCost(player, target, false);
        startTravel().run();
        verify(world, never()).getChunkAt(anyInt(), anyInt());
        verify(player).sendMessage(contains("cost increased"));
        verify(player, never()).giveExpLevels(anyInt());
    }

    @Test void privacyIsRecheckedAfterWarmup() {
        Runnable finish = startTravel();
        plugin.stones.put(target.id(), target.visibility(true));
        finish.run();
        verify(world, never()).getChunkAt(anyInt(), anyInt());
    }

    @Test void unavailableWorldIsReportedBeforeWarmup() {
        bukkit.when(() -> Bukkit.getWorld(target.world())).thenReturn(null);
        plugin.onCommand(player, null, "ls", new String[]{"tp", target.id().toString()});
        verify(player).sendMessage(contains("unavailable"));
        verifyNoInteractions(scheduler);
    }

    @Test void reloadedWorldWithSameUuidRequiresANewSelection() {
        World origin = mock(World.class);
        when(origin.getUID()).thenReturn(UUID.randomUUID());
        when(origin.getName()).thenReturn("origin");
        plugin.getConfig().set("enabled-worlds.origin.name", "Origin");
        when(player.getWorld()).thenReturn(origin);
        when(player.getLocation()).thenReturn(new Location(origin, 0, 64, 0));
        Runnable finish = startTravel();
        World replacement = mock(World.class);
        when(replacement.getUID()).thenReturn(target.world());
        when(replacement.getName()).thenReturn("world");
        bukkit.when(() -> Bukkit.getWorld(target.world())).thenReturn(replacement);
        finish.run();
        verify(replacement, never()).getChunkAt(anyInt(), anyInt());
        verify(player).sendMessage(contains("unavailable"));
        verify(player, never()).giveExpLevels(anyInt());
    }

    @Test void failedChunkLoadStopsBeforeReadingAnyBlocks() {
        Chunk chunk = world.getChunkAt(3, 1);
        when(chunk.load()).thenReturn(false);
        startTravel().run();
        verify(chunk).load();
        verify(world, never()).getBlockAt(any(Location.class));
        verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
        verify(player, never()).giveExpLevels(anyInt());
    }

    @Test void worldUnloadedDuringChunkLoadStopsBeforeReadingAnyBlocks() {
        Chunk chunk = world.getChunkAt(3, 1);
        when(chunk.load()).thenAnswer(call -> {
            bukkit.when(() -> Bukkit.getWorld(target.world())).thenReturn(null);
            return true;
        });
        startTravel().run();
        verify(chunk).load();
        verify(world, never()).getBlockAt(any(Location.class));
        verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
        verify(player, never()).giveExpLevels(anyInt());
    }

    @Test void damagedSourceStackCannotStartATripFromAnOpenMenu() {
        Stone source = new Stone(UUID.randomUUID(), player.getUniqueId(), target.world(), 0, 64, 0, "Source", false);
        plugin.stones.put(source.id(), source);
        plugin.discoveries.get(player.getUniqueId()).add(source.id());
        var base = mock(Block.class);
        var top = mock(Block.class);
        when(base.getType()).thenReturn(Material.POLISHED_TUFF_WALL);
        when(top.getType()).thenReturn(Material.AIR);
        when(world.getBlockAt(0, 64, 0)).thenReturn(base);
        when(world.getBlockAt(0, 65, 0)).thenReturn(top);
        var session = plugin.session(player, source, false);
        plugin.onCommand(player, null, "ls", new String[]{"choose", session.token().toString(), target.id().toString()});
        verifyNoInteractions(scheduler);
        verify(player).sendMessage(contains("no longer available"));
    }

    @Test void metadataOnlyEditStillChecksTheLandingAtTheSelectedAnchor() {
        Runnable finish = startTravel();
        Stone renamed = target.named("New name");
        plugin.stones.put(target.id(), renamed);
        finish.run();
        verify(plugin).known(player, renamed);
        verify(world).getChunkAt(3, 1);
    }
}
