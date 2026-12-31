package ca.saboor.lumistones;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StoneAccessTest {
    private final Lumistones plugin = mock(Lumistones.class, CALLS_REAL_METHODS);
    private final Player player = mock(Player.class);
    private final UUID visitor = UUID.randomUUID();
    private final Map<UUID, Set<UUID>> discoveries = new HashMap<>();
    private final Stone stone = new Stone(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0, 64, 0, "Home", false);
    @BeforeEach void setup() throws Exception {
        doReturn(new org.bukkit.configuration.file.YamlConfiguration()).when(plugin).getConfig();
        when(player.getUniqueId()).thenReturn(visitor);
        var field = Lumistones.class.getDeclaredField("discoveries"); field.setAccessible(true); field.set(plugin, discoveries);
    }
    @Test void publicStoneBypassesDiscoveryOnlyWhenEnabled() {
        var config = new org.bukkit.configuration.file.YamlConfiguration();
        doReturn(config).when(plugin).getConfig();
        Stone shared = stone.visibility(true).withPublicAccess(true);
        assertFalse(shared.privateAccess());
        assertFalse(plugin.known(player, shared));
        config.set("waystones.public.enabled", true);
        assertTrue(plugin.known(player, shared));
        assertFalse(plugin.known(player, shared.visibility(true)));
        assertTrue(shared.named("New").material(org.bukkit.Material.BRICKS).withOwnerHead(true).publicAccess());
        assertFalse(shared.visibility(true).publicAccess());
    }
    @Test void globalTravelDoesNotRevealUndiscoveredOverlays() {
        plugin.getConfig().set("waystones.public.enabled", true);
        var global = stone.withPublicAccess(true);
        var label = mock(TextDisplay.class);
        when(label.isValid()).thenReturn(true);

        assertTrue(plugin.known(player, global));
        StoneModel.updateVisibility(plugin, player, global, List.of(label));
        verify(player).hideEntity(plugin, label);
        verify(player, never()).showEntity(plugin, label);
    }

    @Test void removingGlobalDiscoveryHidesOverlaysUntilTheNextActivation() {
        plugin.getConfig().set("waystones.public.enabled", true);
        var global = stone.withPublicAccess(true);
        var rune = mock(TextDisplay.class);
        when(rune.isValid()).thenReturn(true);
        discoveries.put(visitor, Set.of(global.id()));
        StoneModel.updateVisibility(plugin, player, global, List.of(rune));
        discoveries.remove(visitor);
        assertTrue(plugin.known(player, global));
        StoneModel.updateVisibility(plugin, player, global, List.of(rune));
        discoveries.put(visitor, Set.of(global.id()));
        StoneModel.updateVisibility(plugin, player, global, List.of(rune));

        var order = inOrder(player);
        order.verify(player).showEntity(plugin, rune);
        order.verify(player).hideEntity(plugin, rune);
        order.verify(player).showEntity(plugin, rune);
    }

    @Test void savedActivationStillRespectsPrivacyAndWorldRestrictionsForOverlays() {
        discoveries.put(visitor, Set.of(stone.id()));
        var label = mock(TextDisplay.class);
        when(label.isValid()).thenReturn(true);
        StoneModel.updateVisibility(plugin, player, stone.visibility(true), List.of(label));
        doReturn(false).when(plugin).worldDiscovered(player, stone.world());
        StoneModel.updateVisibility(plugin, player, stone, List.of(label));
        verify(player, times(2)).hideEntity(plugin, label);
        verify(player, never()).showEntity(plugin, label);
    }

    @Test void reachUsesTheNearestWallInTheSavedStack() {
        var tall = new Stone(stone.id(), visitor, stone.world(), -4, 64, 8, "Tower", false, Material.BRICKS, 16);
        World world = mock(World.class);
        when(world.getUID()).thenReturn(stone.world());
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(new Location(world, -3.5, 79.5, 8.5));
        assertTrue(plugin.near(player, tall));
        when(player.getLocation()).thenReturn(new Location(world, 2.5, 72.5, 8.5));
        assertTrue(plugin.near(player, tall));
        when(player.getLocation()).thenReturn(new Location(world, 2.51, 72.5, 8.5));
        assertFalse(plugin.near(player, tall));
        when(player.getLocation()).thenReturn(new Location(world, -3.5, 85.51, 8.5));
        assertFalse(plugin.near(player, tall));
        when(player.getLocation()).thenReturn(new Location(world, -3.5, 58.49, 8.5));
        assertFalse(plugin.near(player, tall));
    }
    @Test void reachExcludesTheDisplayClearanceAndOtherWorlds() {
        var single = new Stone(stone.id(), visitor, stone.world(), 0, 64, 0, "Home", false, Material.BRICKS, 1);
        World world = mock(World.class);
        when(world.getUID()).thenReturn(stone.world());
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(new Location(world, .5, 71, .5));
        assertFalse(plugin.near(player, single));
        when(player.getLocation()).thenReturn(new Location(world, .5, 64, .5));
        assertTrue(plugin.near(player, single));
        when(world.getUID()).thenReturn(UUID.randomUUID());
        assertFalse(plugin.near(player, single));
    }
    @Test void resetRestoresDefaultsAndPreservesIdentityAndPhysicalFootprint() {
        Stone customized = stone.named("Custom").material(org.bukkit.Material.BRICKS)
                .withOwnerHead(true).withPublicAccess(true).withIcon("DIAMOND");
        Stone reset = customized.reset(true);
        assertEquals(stone.id(), reset.id());
        assertEquals(stone.owner(), reset.owner());
        assertEquals(stone.world(), reset.world());
        assertEquals(stone.x(), reset.x()); assertEquals(stone.y(), reset.y()); assertEquals(stone.z(), reset.z());
        assertEquals(stone.anchorHeight(), reset.anchorHeight());
        assertEquals(WaystoneNames.forStone(stone.id()), reset.name());
        assertEquals(org.bukkit.Material.POLISHED_ANDESITE, reset.bodyBlock());
        assertEquals(DialogView.Icon.TRAVEL, reset.icon());
        assertFalse(reset.ownerHead()); assertFalse(reset.publicAccess());
        assertTrue(reset.privateAccess());
        assertFalse(customized.reset(false).privateAccess());
    }
    @Test void ownerHeadIsPerStoneAndSurvivesOtherEdits() {
        assertFalse(stone.ownerHead());
        Stone enabled = stone.withOwnerHead(true).named("Renamed").visibility(true).material(org.bukkit.Material.BRICKS);
        assertTrue(enabled.ownerHead());
        assertFalse(stone.ownerHead());
        assertEquals(stone.owner(), enabled.owner());
        assertFalse(enabled.withOwnerHead(false).ownerHead());
    }
    @Test void bodyMaterialSurvivesOtherOwnerEdits() {
        assertEquals(org.bukkit.Material.POLISHED_ANDESITE, stone.bodyBlock());
        var updated = stone.material(org.bukkit.Material.BRICKS).named("New name").visibility(true);
        assertEquals(org.bukkit.Material.BRICKS, updated.bodyBlock());
        assertEquals(stone.id(), updated.id()); assertEquals(stone.owner(), updated.owner());
    }
    @Test void destinationRequiresPersonalActivationIncludingOwnerAndAdministrator() {
        assertFalse(plugin.known(player, stone));
        when(player.getUniqueId()).thenReturn(stone.owner());
        when(player.hasPermission("lumistones.admin")).thenReturn(true);
        assertFalse(plugin.known(player, stone));
        discoveries.put(stone.owner(), Set.of(stone.id()));
        assertTrue(plugin.known(player, stone));
    }
    @Test void privacyBlocksPreviousVisitorsAndRestoringAccessKeepsDiscovery() {
        discoveries.put(visitor, Set.of(stone.id()));
        assertTrue(plugin.known(player, stone));
        assertFalse(plugin.canUse(player, stone.visibility(true)));
        assertFalse(plugin.known(player, stone.visibility(true)));
        assertTrue(plugin.known(player, stone.visibility(true).visibility(false)));
    }
    @Test void privateStoneAllowsOnlyItsOwnerEvenWhenVisitorIsAdministrator() {
        var restricted = stone.visibility(true);
        when(player.hasPermission("lumistones.admin")).thenReturn(true);
        discoveries.put(visitor, Set.of(stone.id()));
        assertFalse(plugin.canUse(player, restricted));
        assertFalse(plugin.known(player, restricted));
        when(player.getUniqueId()).thenReturn(stone.owner());
        assertTrue(plugin.canUse(player, restricted));
        assertFalse(plugin.known(player, restricted));
        discoveries.put(stone.owner(), Set.of(stone.id()));
        assertTrue(plugin.known(player, restricted));
    }
}

