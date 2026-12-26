package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StonePlacementTest {
    private final Lumistones plugin = mock(Lumistones.class, CALLS_REAL_METHODS);
    private final BlockPlaceEvent event = mock(BlockPlaceEvent.class);
    private final Block base = mock(Block.class);
    private final YamlConfiguration config = new YamlConfiguration();
    private final Map<UUID, Stone> placing = new HashMap<>();
    private final PersistentDataContainer tags = mock(PersistentDataContainer.class);
    private final Stone stone = new Stone(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            0, 317, 0, "Home", false, Material.BRICKS, 2);

    @BeforeEach void setup() throws Exception {
        doReturn("lumistones").when(plugin).namespace();
        doReturn(config).when(plugin).getConfig();
        doReturn(true).when(plugin).worldEnabled(any());
        doReturn(true).when(plugin).permission(any(), eq("lumistones.place"));
        doReturn(true).when(plugin).isBlock(Material.BRICKS);
        doReturn(false).when(plugin).isBlock(Material.STICK);
        for (var entry : Map.of("stones", new LinkedHashMap<>(), "placing", placing).entrySet()) {
            var field = Lumistones.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(plugin, entry.getValue());
        }
        plugin.itemKey = new NamespacedKey(plugin, "item");
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(stone.owner());
        when(event.getPlayer()).thenReturn(player);
        var item = mock(ItemStack.class);
        var meta = mock(ItemMeta.class);
        when(event.getItemInHand()).thenReturn(item);
        when(item.hasItemMeta()).thenReturn(true);
        when(item.getItemMeta()).thenReturn(meta);
        when(meta.getPersistentDataContainer()).thenReturn(tags);
        when(tags.get(plugin.itemKey, PersistentDataType.STRING)).thenReturn("waystone");
        var world = mock(World.class);
        when(world.getUID()).thenReturn(stone.world());
        when(world.getMaxHeight()).thenReturn(320);
        when(base.getWorld()).thenReturn(world);
        when(base.getY()).thenReturn(stone.y());
        when(event.getBlockPlaced()).thenReturn(base);
        var support = mock(Block.class);
        var floor = mock(Material.class);
        when(floor.isSolid()).thenReturn(true);
        when(support.getType()).thenReturn(floor);
        when(base.getRelative(0, -1, 0)).thenReturn(support);
        var air = mock(Block.class);
        when(air.isEmpty()).thenReturn(true);
        when(base.getRelative(0, 1, 0)).thenReturn(air);
        when(base.getRelative(0, 2, 0)).thenReturn(air);
    }

    private void restored(Stone saved) {
        String encoded = new StoneData(saved, Set.of()).encode();
        when(tags.get(new NamespacedKey(plugin, "stone_data"), PersistentDataType.STRING)).thenReturn(encoded);
    }

    @Test void shortSavedStackFitsBelowTheCeilingAfterConfigHeightIncreases() {
        config.set("waystones.anchor-height", 16);
        restored(stone);
        try (var bukkit = mockStatic(Bukkit.class)) {
            var scheduler = mock(BukkitScheduler.class);
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            plugin.place(event);
            verify(event, never()).setCancelled(true);
            assertEquals(stone, placing.get(stone.id()));
            verify(scheduler).runTask(eq(plugin), any(Runnable.class));
        }
    }

    @Test void tallerSavedStackStillNeedsItsFullHeight() {
        restored(new Stone(stone.id(), stone.owner(), stone.world(), 0, 0, 0, "Home", false, Material.BRICKS, 4));
        plugin.place(event);
        verify(event).setCancelled(true);
        assertTrue(placing.isEmpty());
    }

    @Test void aNonBlockInSavedDataCannotEnterTheStoneRegistry() {
        restored(stone.material(Material.STICK));
        plugin.place(event);
        verify(event).setCancelled(true);
        assertTrue(placing.isEmpty());
    }

    @Test void invalidBodyTagOnANewItemCancelsTheEvent() {
        when(tags.get(new NamespacedKey(plugin, "body_block"), PersistentDataType.STRING)).thenReturn("BAD_MATERIAL");
        plugin.place(event);
        verify(event).setCancelled(true);
        assertTrue(placing.isEmpty());
    }
}
