package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.block.*;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.*;
import org.mockito.MockedStatic;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PendingWaystoneTest {
    private final Lumistones plugin = mock(Lumistones.class, CALLS_REAL_METHODS);
    private final World world = mock(World.class);
    private final Player player = mock(Player.class);
    private final ItemStack item = mock(ItemStack.class);
    private final Stone stone = new Stone(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            0, 64, 0, "North Gate", false, Material.BRICKS, 4);
    private final Dialogs dialogs = mock(Dialogs.class);
    private final UUID visitor = UUID.randomUUID();
    private final Map<UUID, Stone> placing = new HashMap<>();
    private final List<Runnable> queued = new ArrayList<>();
    private MockedStatic<Bukkit> bukkit;
    private Block base;

    @BeforeEach void setup() throws Exception {
        var config = new YamlConfiguration();
        config.set("minimum-distance-blocks", 0);
        doReturn(config).when(plugin).getConfig();
        doReturn("lumistones").when(plugin).namespace();
        doReturn(true).when(plugin).worldEnabled(world);
        doReturn(true).when(plugin).permission(player, "lumistones.place");
        doReturn(true).when(plugin).isBlock(Material.BRICKS);
        doNothing().when(plugin).createAnchors(any());
        for (var entry : Map.of("stones", new LinkedHashMap<>(), "placing", placing,
                "sessions", new HashMap<>(), "pending", new HashMap<>(),
                "discoveries", new HashMap<>(), "model", mock(StoneModel.class), "dialogs", dialogs).entrySet()) {
            var field = Lumistones.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(plugin, entry.getValue());
        }
        when(player.getUniqueId()).thenReturn(stone.owner());
        when(world.getUID()).thenReturn(stone.world());
        when(world.getMaxHeight()).thenReturn(320);
        base = at(64);
        when(base.getType()).thenReturn(Material.LODESTONE);
        var support = at(63);
        var floor = mock(Material.class);
        when(floor.isSolid()).thenReturn(true);
        when(support.getType()).thenReturn(floor);
        when(base.getRelative(0, -1, 0)).thenReturn(support);
        var air = mock(Block.class);
        when(air.isEmpty()).thenReturn(true);
        for (int dy = 1; dy < 4; dy++) when(base.getRelative(0, dy, 0)).thenReturn(air);
        plugin.itemKey = new NamespacedKey(plugin, "item");
        var meta = mock(ItemMeta.class);
        var tags = mock(PersistentDataContainer.class);
        when(item.hasItemMeta()).thenReturn(true);
        when(item.getItemMeta()).thenReturn(meta);
        when(item.getType()).thenReturn(Material.LODESTONE);
        when(meta.getPersistentDataContainer()).thenReturn(tags);
        when(tags.get(plugin.itemKey, PersistentDataType.STRING)).thenReturn("waystone");
        var scheduler = mock(BukkitScheduler.class);
        when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> {
            queued.add(call.getArgument(1));
            return null;
        });
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
    }

    @AfterEach void close() { bukkit.close(); }

    private Block at(int y) {
        var block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        when(block.getLocation()).thenReturn(new Location(world, 0, y, 0));
        when(block.getY()).thenReturn(y);
        return block;
    }

    private BlockPlaceEvent start() { return start(stone); }

    private BlockPlaceEvent start(Stone saved) {
        var tags = item.getItemMeta().getPersistentDataContainer();
        when(tags.get(new NamespacedKey(plugin, "stone_data"), PersistentDataType.STRING))
                .thenReturn(new StoneData(saved, Set.of(visitor)).encode());
        var event = new BlockPlaceEvent(base, mock(BlockState.class), base, item, player, true, EquipmentSlot.HAND);
        plugin.place(event);
        plugin.protectSpace(event);
        assertFalse(event.isCancelled());
        assertEquals(saved, placing.get(saved.id()));
        return event;
    }

    @Test void disabledPlacementCallbackCannotClaimTheNextReservationForTheSameStone() {
        start();
        plugin.onDisable();
        assertTrue(placing.isEmpty());
        start();
        queued.getFirst().run();
        assertTrue(plugin.stones.isEmpty());
        assertEquals(stone, placing.get(stone.id()));
        queued.getLast().run();
        assertTrue(placing.isEmpty());
        assertEquals(stone, plugin.stones.get(stone.id()));
    }

    @Test void pendingItemCannotBeMinedBeforeItsIdentityAndDiscoveriesAreRestored() {
        start();
        var mining = new BlockBreakEvent(base, player);
        plugin.breakStone(mining);
        assertTrue(mining.isCancelled());
        queued.getFirst().run();
        assertEquals(stone, plugin.stones.get(stone.id()));
        assertTrue(plugin.discoveries.get(visitor).contains(stone.id()));
        assertTrue(plugin.discoveries.get(player.getUniqueId()).contains(stone.id()));
        assertTrue(placing.isEmpty());
    }

    @Test void replacingAnotherPlayersPrivateStoneDoesNotGrantLatentAccess() {
        UUID placer = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(placer);
        when(player.isOnline()).thenReturn(true);
        Stone restricted = stone.visibility(true);
        start(restricted);
        queued.getFirst().run();

        assertEquals(restricted, plugin.stones.get(stone.id()));
        assertEquals(Map.of(visitor, Set.of(stone.id())), plugin.discoveries);
        assertFalse(plugin.known(player, restricted.visibility(false)));
        verifyNoInteractions(dialogs);
    }

    @Test void replacementOfASharedStoneActivatesThePlacerWithoutOfferingOwnerControls() {
        UUID placer = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(placer);
        when(player.isOnline()).thenReturn(true);
        start();
        queued.getFirst().run();

        assertTrue(plugin.known(player, stone));
        assertEquals(stone.owner(), plugin.stones.get(stone.id()).owner());
        verifyNoInteractions(dialogs);
    }

    @Test void administratorReplacingAPrivateStoneCanManageWithoutDiscoveringIt() {
        UUID administrator = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(administrator);
        when(player.isOnline()).thenReturn(true);
        doReturn(true).when(plugin).permission(player, "lumistones.admin");
        Stone restricted = stone.visibility(true);
        start(restricted);
        queued.getFirst().run();

        verify(dialogs).manage(player, restricted);
        assertEquals(Map.of(visitor, Set.of(stone.id())), plugin.discoveries);
    }

    @Test void privateOwnerStillActivatesAndManagesTheReplacedStone() {
        when(player.isOnline()).thenReturn(true);
        Stone restricted = stone.visibility(true);
        start(restricted);
        queued.getFirst().run();

        assertTrue(plugin.known(player, restricted));
        assertEquals(Set.of(stone.owner(), visitor), plugin.discoveries.keySet());
        verify(dialogs).manage(player, restricted);
    }

    @Test void theSavedHeightIsReservedEvenWhenSpacingIsDisabled() {
        start();
        var top = at(67);
        var above = at(68);
        var building = new BlockPlaceEvent(top, mock(BlockState.class), base, mock(ItemStack.class), player, true, EquipmentSlot.HAND);
        plugin.protectSpace(building);
        assertTrue(building.isCancelled());
        var explosion = mock(BlockExplodeEvent.class);
        List<Block> affected = new ArrayList<>(List.of(base, top, above));
        when(explosion.blockList()).thenReturn(affected);
        plugin.explode(explosion);
        assertEquals(List.of(above), affected);
    }

    @Test void onlyThePendingColumnRejectsCompetingPlacementsAndPistonMovement() {
        start();
        var second = new BlockPlaceEvent(at(67), mock(BlockState.class), base, item, player, true, EquipmentSlot.HAND);
        plugin.place(second);
        assertTrue(second.isCancelled());
        assertEquals(1, queued.size());
        var adjacent = at(64);
        when(adjacent.getX()).thenReturn(-1);
        var east = org.bukkit.block.BlockFace.EAST;
        when(adjacent.getRelative(east)).thenReturn(base);
        var piston = new BlockPistonExtendEvent(adjacent, List.of(adjacent), east);
        plugin.piston(piston);
        assertTrue(piston.isCancelled());
        var remoteWorld = mock(World.class);
        when(remoteWorld.getUID()).thenReturn(UUID.randomUUID());
        var remote = at(64);
        when(remote.getWorld()).thenReturn(remoteWorld);
        var explosion = mock(BlockExplodeEvent.class);
        List<Block> affected = new ArrayList<>(List.of(base, adjacent, remote));
        when(explosion.blockList()).thenReturn(affected);
        plugin.explode(explosion);
        assertEquals(List.of(adjacent, remote), affected);
    }

    @Test void aSecondPlacedBlockCannotEnterThePendingColumn() {
        start();
        var adjacent = at(67);
        when(adjacent.getX()).thenReturn(-1);
        var first = mock(BlockState.class);
        var second = mock(BlockState.class);
        when(first.getBlock()).thenReturn(adjacent);
        var top = at(67);
        when(second.getBlock()).thenReturn(top);
        var placement = new BlockMultiPlaceEvent(List.of(first, second), adjacent,
                mock(ItemStack.class), player, true, EquipmentSlot.HAND);
        plugin.protectSpace(placement);
        assertTrue(placement.isCancelled());
    }

    @Test void anEmptyPistonStillExtendsItsHeadIntoThePendingColumn() {
        start();
        var adjacent = at(67);
        when(adjacent.getX()).thenReturn(-1);
        var east = org.bukkit.block.BlockFace.EAST;
        var top = at(67);
        when(adjacent.getRelative(east)).thenReturn(top);
        var event = new BlockPistonExtendEvent(adjacent, List.of(), east);
        plugin.piston(event);
        assertTrue(event.isCancelled());
        var above = at(68);
        when(adjacent.getRelative(east)).thenReturn(above);
        var clear = new BlockPistonExtendEvent(adjacent, List.of(), east);
        plugin.piston(clear);
        assertFalse(clear.isCancelled());
    }

    @Test void finalBuildDenialReleasesSpaceWithoutCreatingTheStone() {
        start().setBuild(false);
        queued.getFirst().run();
        assertTrue(placing.isEmpty());
        assertTrue(plugin.stones.isEmpty());
        assertTrue(plugin.discoveries.isEmpty());
        verify(plugin, never()).createAnchors(any());
        var mining = new BlockBreakEvent(base, player);
        plugin.breakStone(mining);
        assertFalse(mining.isCancelled());
    }
}
