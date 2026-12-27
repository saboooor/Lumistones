package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StoneBreakingTest {
    private Lumistones plugin;
    private Block block;
    private World world;
    private Player player;
    private Stone stone;
    @BeforeEach void setup() throws Exception {
        plugin = mock(Lumistones.class, CALLS_REAL_METHODS);
        world = mock(World.class); when(world.getUID()).thenReturn(UUID.randomUUID());
        block = mock(Block.class); when(block.getLocation()).thenReturn(new Location(world, 0, 64, 0));
        player = mock(Player.class); when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.isOnline()).thenReturn(true);
        stone = new Stone(UUID.randomUUID(), player.getUniqueId(), world.getUID(), 0, 64, 0, "Home", false);
        var index = new StoneIndex();
        index.byId.put(stone.id(), stone);
        set("index", index);
        set("stones", index.byId);
        set("retrieving", new HashSet<UUID>());
        set("placing", new HashMap<UUID, Stone>());
        doReturn("Denied").when(plugin).info(anyString());
    }
    private void set(String name, Object value) throws Exception {
        var field = Lumistones.class.getDeclaredField(name); field.setAccessible(true); field.set(plugin, value);
    }
    @Test void topAnchorCanBeBrokenAndProtectsOwnership() {
        when(block.getLocation()).thenReturn(new Location(world, 0, 65, 0));
        var event = new BlockBreakEvent(block, player); plugin.breakStone(event);
        assertFalse(event.isCancelled()); assertFalse(event.isDropItems());
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        var denied = new BlockBreakEvent(block, player); plugin.breakStone(denied);
        assertTrue(denied.isCancelled());
    }
    @Test void spaceAboveTheAnchorStackIsNotAMiningTarget() {
        when(block.getLocation()).thenReturn(new Location(world, 0, 66, 0));
        var event = new BlockBreakEvent(block, player); plugin.breakStone(event);
        assertFalse(event.isCancelled()); assertTrue(event.isDropItems());
    }
    @Test void ownerBreakSuppressesVanillaWallDropAndExperience() {
        var event = new BlockBreakEvent(block, player); event.setExpToDrop(5);
        plugin.breakStone(event);
        assertFalse(event.isCancelled()); assertFalse(event.isDropItems()); assertEquals(0, event.getExpToDrop());
    }
    @Test void anotherPlayerCannotBreakTheStone() {
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        var event = new BlockBreakEvent(block, player);
        plugin.breakStone(event);
        assertTrue(event.isCancelled());
    }
    private Runnable queueBreak(BlockBreakEvent event) {
        var server = mock(Server.class); var scheduler = mock(BukkitScheduler.class);
        doReturn(server).when(plugin).getServer(); when(server.getScheduler()).thenReturn(scheduler);
        AtomicReference<Runnable> queued = new AtomicReference<>();
        when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> { queued.set(call.getArgument(1)); return null; });
        plugin.breakStone(event); plugin.brokenStone(event);
        assertNotNull(queued.get());
        return queued.get();
    }
    @Test void protectionCancellationAfterMonitorDoesNotRemoveOrDropStone() {
        var event = new BlockBreakEvent(block, player);
        Runnable finish = queueBreak(event);
        event.setCancelled(true); finish.run();
        verify(plugin, never()).remove(any());
        verify(block, never()).getWorld();
    }
    @Test void editedWaterloggedStoneDropsLatestMetadataOnceAtItsBase() throws Exception {
        set("model", mock(StoneModel.class));
        set("discoveries", new HashMap<>());
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(block.getLocation()).thenReturn(new Location(world, 0, 65, 0));
        when(block.getWorld()).thenReturn(world);
        var base = mock(Block.class);
        when(world.getBlockAt(any(Location.class))).thenReturn(base);
        when(world.getMaxHeight()).thenReturn(320);
        when(base.getWorld()).thenReturn(world);
        when(base.getY()).thenReturn(64);
        when(base.getRelative(0, 0, 0)).thenReturn(base);
        when(base.getRelative(0, 1, 0)).thenReturn(block);
        when(base.getType()).thenReturn(Material.POLISHED_TUFF_WALL);
        var item = mock(ItemStack.class);
        doReturn(item).when(plugin).savedItem(any());
        Runnable finish = queueBreak(new BlockBreakEvent(block, player));
        when(block.getType()).thenReturn(Material.WATER);
        when(player.getGameMode()).thenReturn(GameMode.CREATIVE);
        Stone edited = stone.visibility(true);
        plugin.stones.put(stone.id(), edited);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld(stone.world())).thenReturn(world);
            finish.run();
            finish.run();
        }
        assertFalse(plugin.stones.containsKey(stone.id()));
        verify(plugin).savedItem(edited);
        verify(base).setType(Material.AIR, false);
        verify(block, never()).setType(any(), anyBoolean());
        verify(world).dropItemNaturally(new Location(world, .5, 64.5, .5), item);
    }
    @Test void aRelocatedStoneCannotBeRemovedByAnOldBreak() {
        Runnable finish = queueBreak(new BlockBreakEvent(block, player));
        when(block.getType()).thenReturn(Material.AIR);
        Stone relocated = new Stone(stone.id(), stone.owner(), stone.world(), 0, 80, 0, "Home", false);
        plugin.stones.put(stone.id(), relocated);
        finish.run();
        assertSame(relocated, plugin.stones.get(stone.id()));
        verify(plugin, never()).savedItem(any());
        verify(plugin, never()).remove(any());
    }
    @Test void nestedBreakDuringPickupStillChecksTheOtherStonesOwner() {
        var manager = mock(org.bukkit.plugin.PluginManager.class);
        when(world.getBlockAt(any(Location.class))).thenReturn(block);
        var other = new Stone(UUID.randomUUID(), UUID.randomUUID(), world.getUID(), 8, 64, 0, "Other", false);
        plugin.stones.put(other.id(), other);
        var otherBlock = mock(Block.class);
        when(otherBlock.getLocation()).thenReturn(new Location(world, 8, 64, 0));
        var nested = new BlockBreakEvent(otherBlock, player);
        doAnswer(call -> {
            BlockBreakEvent check = call.getArgument(0);
            plugin.breakStone(check);
            assertFalse(check.isCancelled());
            plugin.breakStone(nested);
            check.setCancelled(true);
            return null;
        }).when(manager).callEvent(any(BlockBreakEvent.class));
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld(stone.world())).thenReturn(world);
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            plugin.pickup(player, stone);
        }
        assertTrue(nested.isCancelled());
        verify(plugin, never()).savedItem(any());
    }
    @ParameterizedTest @ValueSource(booleans = {true, false})
    void pickupStopsIfAnAdministratorDisconnectsOrLosesAccessDuringTheEvent(boolean disconnect) {
        var manager = mock(org.bukkit.plugin.PluginManager.class);
        when(world.getBlockAt(any(Location.class))).thenReturn(block);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.hasPermission("lumistones.admin")).thenReturn(true);
        doThrow(new AssertionError("Unexpected pickup")).when(plugin).savedItem(any());
        doAnswer(call -> {
            if (disconnect) when(player.isOnline()).thenReturn(false);
            else when(player.hasPermission("lumistones.admin")).thenReturn(false);
            return null;
        }).when(manager).callEvent(any(BlockBreakEvent.class));
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld(stone.world())).thenReturn(world);
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            plugin.pickup(player, stone);
        }
        verify(manager).callEvent(any(BlockBreakEvent.class));
        assertSame(stone, plugin.stones.get(stone.id()));
    }
    @Test void retrievalDoesNotDuplicateAnItemIfAListenerRemovedTheStone() {
        var manager = mock(org.bukkit.plugin.PluginManager.class);
        when(world.getBlockAt(any(Location.class))).thenReturn(block);
        doAnswer(call -> { plugin.stones.remove(stone.id()); return null; }).when(manager).callEvent(any(BlockBreakEvent.class));
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld(stone.world())).thenReturn(world);
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            plugin.pickup(player, stone);
        }
        verify(manager).callEvent(any(BlockBreakEvent.class));
        verify(plugin, never()).savedItem(any());
        verify(plugin, never()).remove(any());
    }
}
