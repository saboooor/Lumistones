package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlightMarkerPlacementTest {
    @TempDir Path directory;
    private final Lumistones plugin = mock(Lumistones.class);
    private final Player player = mock(Player.class);
    private final Block block = mock(Block.class);
    private final ItemStack item = mock(ItemStack.class);
    private final List<Runnable> queued = new ArrayList<>();
    private MockedStatic<Bukkit> bukkit;
    private FlightZones zones;

    @BeforeEach void setup() {
        when(plugin.getName()).thenReturn("Lumistones");
        when(plugin.namespace()).thenReturn("lumistones");
        when(plugin.getDataFolder()).thenReturn(directory.toFile());
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.permission(player, FlightZones.PERMISSION_ADMIN)).thenReturn(true);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("Alex");
        World world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(block.getWorld()).thenReturn(world);
        when(block.getY()).thenReturn(64);
        when(block.getType()).thenReturn(Material.SEA_LANTERN);
        var meta = mock(ItemMeta.class);
        var tags = mock(PersistentDataContainer.class);
        when(item.getItemMeta()).thenReturn(meta);
        when(item.getType()).thenReturn(Material.SEA_LANTERN);
        when(meta.getPersistentDataContainer()).thenReturn(tags);
        when(tags.has(new NamespacedKey(plugin, "flight_zone_item"), PersistentDataType.BYTE)).thenReturn(true);
        var scheduler = mock(BukkitScheduler.class);
        when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> {
            queued.add(call.getArgument(1));
            return null;
        });
        var manager = mock(PluginManager.class);
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
        bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
        zones = new FlightZones(plugin);
        zones.enable();
    }

    @AfterEach void close() { bukkit.close(); }

    private BlockPlaceEvent place() {
        var event = new BlockPlaceEvent(block, mock(BlockState.class), block, item, player, true, EquipmentSlot.HAND);
        zones.onPlace(event);
        return event;
    }

    private void tick() {
        queued.forEach(Runnable::run);
        queued.clear();
    }

    private List<String> ids() {
        return zones.tabComplete(new String[]{"fz", "remove", ""});
    }

    @Test void overlappingPlacementsCannotWriteTwoZonesForOneBlock() {
        assertFalse(place().isCancelled());
        var duplicate = place();
        tick();
        assertEquals(1, ids().size());
        assertTrue(duplicate.isCancelled());
        var saved = ids();
        zones = new FlightZones(plugin);
        zones.enable();
        assertEquals(saved, ids());
        assertTrue(place().isCancelled());
        tick();
        assertEquals(saved, ids());
    }

    @Test void aLateCancellationDoesNotBlockAnImmediateRetry() {
        place().setCancelled(true);
        assertFalse(place().isCancelled());
        tick();
        assertEquals(1, ids().size());
    }

    @Test void aShortIdCollisionDoesNotReplaceTheOriginalZone() {
        place();
        tick();
        String original = ids().getFirst();
        UUID collision = UUID.fromString(original + "-0000-4000-8000-000000000000");
        UUID retry = new UUID(collision.getMostSignificantBits() ^ Long.MIN_VALUE, 0);
        when(block.getX()).thenReturn(1);
        assertFalse(place().isCancelled());
        try (var uuids = mockStatic(UUID.class, CALLS_REAL_METHODS)) {
            uuids.when(UUID::randomUUID).thenReturn(collision, retry);
            tick();
        }
        assertEquals(Set.of(original, retry.toString().substring(0, 8)), Set.copyOf(ids()));
    }

    @Test void deniedAndReplacedBlocksLeaveNoMarkerOrReservation() {
        place().setBuild(false);
        tick();
        assertTrue(ids().isEmpty());
        assertFalse(place().isCancelled());
        when(block.getType()).thenReturn(Material.STONE);
        tick();
        assertTrue(ids().isEmpty());
        when(block.getType()).thenReturn(Material.SEA_LANTERN);
        assertFalse(place().isCancelled());
        tick();
        assertEquals(1, ids().size());
    }

    @Test void aPistonCannotMoveAMarkerBeforeRegistration() {
        var placement = place();
        var piston = new BlockPistonExtendEvent(mock(Block.class), List.of(block), org.bukkit.block.BlockFace.EAST);
        zones.onPistonExtend(piston);
        assertTrue(piston.isCancelled());
        placement.setCancelled(true);
        piston.setCancelled(false);
        zones.onPistonExtend(piston);
        assertFalse(piston.isCancelled());
    }

    @Test void explosionsProtectOnlyPendingAndRegisteredMarkers() {
        var neighbor = mock(Block.class);
        World world = block.getWorld();
        when(neighbor.getWorld()).thenReturn(world);
        var affected = new ArrayList<>(List.of(block, neighbor));
        var explosion = mock(BlockExplodeEvent.class);
        when(explosion.blockList()).thenReturn(affected);
        place();
        zones.onBlockExplode(explosion);
        assertEquals(List.of(neighbor), affected);
        tick();
        affected.add(block);
        zones.onBlockExplode(explosion);
        assertEquals(List.of(neighbor), affected);
    }

    @Test void theMarkerCannotBeMinedBeforeRegistration() {
        var placement = place();
        var event = new BlockBreakEvent(block, player);
        zones.onBreak(event);
        assertTrue(event.isCancelled());
        placement.setCancelled(true);
        var ordinary = new BlockBreakEvent(block, player);
        zones.onBreak(ordinary);
        assertFalse(ordinary.isCancelled());
        tick();
        assertTrue(ids().isEmpty());
    }
}
