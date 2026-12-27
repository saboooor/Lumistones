package ca.saboor.lumistones;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.lang.reflect.*;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlightZonesTest {
    @TempDir Path directory;
    private Lumistones plugin;
    private FlightZones zones;
    private World world;
    private Player player;
    @BeforeEach void setup() throws Exception {
        plugin = mock(Lumistones.class); when(plugin.getName()).thenReturn("Lumistones"); when(plugin.namespace()).thenReturn("lumistones"); when(plugin.getDataFolder()).thenReturn(directory.toFile());
        var config = new YamlConfiguration(); config.set("flight-zone.announce", false); config.set("flight-zone.fall-damage-grace-seconds", 5); when(plugin.getConfig()).thenReturn(config);
        zones = new FlightZones(plugin); world = mock(World.class); when(world.getUID()).thenReturn(UUID.randomUUID());
        var zone = new FlightZones.FlightZone("plot", "Build Plot", UUID.randomUUID(), "Owner", new Lumistones.BlockKey(world.getUID(), 0, 64, 0), 4, 5);
        this.<Map<String, FlightZones.FlightZone>>field(zones, "zones").put("plot", zone);
        player = mock(Player.class); when(player.getUniqueId()).thenReturn(UUID.randomUUID()); when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(player.getLocation()).thenReturn(new Location(world, 0.5, 64, 0.5)); when(plugin.permission(player, FlightZones.PERMISSION_FLY)).thenReturn(true);
    }
    private PlayerInteractEvent markerClick() throws Exception {
        var marker = mock(org.bukkit.block.Block.class);
        when(marker.getWorld()).thenReturn(world);
        when(marker.getY()).thenReturn(64);
        this.<Map<Lumistones.BlockKey, String>>field(zones, "byBlock").put(Lumistones.BlockKey.from(marker), "plot");
        when(plugin.permission(player, FlightZones.PERMISSION_ADMIN)).thenCallRealMethod();
        return new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, null, marker,
                org.bukkit.block.BlockFace.UP, EquipmentSlot.HAND);
    }
    @Test void aGeneralAdministratorCanReopenTheMarkerEditor() throws Exception {
        var event = markerClick();
        when(player.hasPermission("lumistones.admin")).thenReturn(true);
        zones.onInteract(event);
        verify(plugin).showDialog(eq(player), any());
        assertEquals(Event.Result.DENY, event.useInteractedBlock());
    }
    @Test void explicitDenialOverridesAdministrationOnMarkerClicks() throws Exception {
        var event = markerClick();
        when(player.hasPermission("lumistones.admin")).thenReturn(true);
        when(player.isPermissionSet(FlightZones.PERMISSION_ADMIN)).thenReturn(true);
        zones.onInteract(event);
        verify(plugin, never()).showDialog(any(), any());
        assertEquals(Event.Result.ALLOW, event.useInteractedBlock());
    }
    @Test void deniedBlockUseCannotOpenTheEditorButDeniedItemUseAloneCan() throws Exception {
        var event = markerClick();
        when(player.hasPermission(FlightZones.PERMISSION_ADMIN)).thenReturn(true);
        event.setUseInteractedBlock(Event.Result.DENY);
        zones.onInteract(event);
        verify(plugin, never()).showDialog(any(), any());
        event.setUseInteractedBlock(Event.Result.ALLOW);
        event.setUseItemInHand(Event.Result.DENY);
        zones.onInteract(event);
        verify(plugin).showDialog(eq(player), any());
    }
    @Test void grantsAndRevokesOnlyFlightItOwns() throws Exception {
        update(zones); verify(player).setAllowFlight(true);
        when(player.getLocation()).thenReturn(new Location(world, 100, 64, 0)); update(zones); verify(player).setAllowFlight(false);
        assertTrue(this.<Map<UUID, String>>field(zones, "granted").isEmpty());
    }
    @Test void idleTickSkipsPlayersButStillExpiresGraceAndFlushesDirtyGrants() throws Exception {
        this.<Map<String, FlightZones.FlightZone>>field(zones, "zones").clear();
        var grace = this.<Map<UUID, Long>>field(zones, "fallGrace");
        this.<Map<UUID, String>>field(zones, "granted").put(player.getUniqueId(), "removed");
        var quit = mock(org.bukkit.event.player.PlayerQuitEvent.class);
        when(quit.getPlayer()).thenReturn(player);
        zones.onQuit(quit);
        assertEquals(Boolean.TRUE, field(zones, "grantsDirty"));
        grace.put(player.getUniqueId(), 0L);
        try (var bukkit = mockStatic(Bukkit.class)) {
            invoke(zones, "tick");
            bukkit.verifyNoInteractions();
        }
        assertTrue(grace.isEmpty());
        assertEquals(Boolean.FALSE, field(zones, "grantsDirty"));
    }
    @Test void emptyZoneListStillRevokesRecoveredFlight() throws Exception {
        this.<Map<String, FlightZones.FlightZone>>field(zones, "zones").clear();
        this.<Set<UUID>>field(zones, "pendingRevoke").add(player.getUniqueId());
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenAnswer(ignored -> List.of(player));
            invoke(zones, "tick");
        }
        verify(player).setAllowFlight(false);
    }
    @Test void activePlotSkipsUnrelatedZonesButStillChecksPermission() throws Exception {
        update(zones);
        verify(player).setAllowFlight(true);
        var plots = this.<Map<String, FlightZones.FlightZone>>field(zones, "zones");
        var watched = spy(new LinkedHashMap<String, FlightZones.FlightZone>());
        watched.putAll(plots);
        var registry = FlightZones.class.getDeclaredField("zones");
        registry.setAccessible(true); registry.set(zones, watched);
        when(player.getAllowFlight()).thenReturn(true);
        update(zones);
        when(plugin.permission(player, FlightZones.PERMISSION_FLY)).thenReturn(false);
        update(zones);
        verify(watched, never()).values();
        verify(player).setAllowFlight(false);
    }
    @Test void recoveryAndTransferPreserveThePersistedGrantUntilTheLastExit() throws Exception {
        UUID id = player.getUniqueId();
        this.<Set<UUID>>field(zones, "pendingRevoke").add(id);
        when(player.getAllowFlight()).thenReturn(true);
        update(zones);
        var plots = this.<Map<String, FlightZones.FlightZone>>field(zones, "zones");
        var grants = this.<Map<UUID, String>>field(zones, "granted");
        assertEquals("plot", grants.get(id));
        assertEquals(Boolean.FALSE, field(zones, "grantsDirty"));
        plots.put("other", new FlightZones.FlightZone("other", "Overlap", id, "Owner",
                new Lumistones.BlockKey(world.getUID(), 2, 64, 0), 4, 5));
        when(player.getLocation()).thenReturn(new Location(world, 2, 64, 0));
        plots.remove("plot");
        update(zones);
        assertEquals("other", grants.get(id));
        assertEquals(Boolean.FALSE, field(zones, "grantsDirty"));
        verify(player, never()).setAllowFlight(anyBoolean());
        plots.clear();
        update(zones);
        verify(player).setAllowFlight(false);
        assertEquals(Boolean.TRUE, field(zones, "grantsDirty"));
    }
    @Test void externalFlightIsNeverTakenOverOrRevoked() throws Exception {
        when(player.getAllowFlight()).thenReturn(true); update(zones);
        when(player.getLocation()).thenReturn(new Location(world, 100, 64, 0)); update(zones);
        verify(player, never()).setAllowFlight(anyBoolean()); assertTrue(this.<Map<UUID, String>>field(zones, "granted").isEmpty());
    }
    @Test void creativeAndSpectatorFlightSurvivePermissionLoss() throws Exception {
        for (GameMode mode : List.of(GameMode.CREATIVE, GameMode.SPECTATOR)) {
            this.<Map<UUID, String>>field(zones, "granted").put(player.getUniqueId(), "plot"); when(player.getGameMode()).thenReturn(mode); update(zones);
        }
        verify(player, never()).setAllowFlight(false); verify(player, never()).setFlying(false);
    }
    @Test void editsHonorTheFortyCharacterLimitFromTheZoneForm() throws Exception {
        when(plugin.permission(player, FlightZones.PERMISSION_ADMIN)).thenReturn(true);
        var zone = this.<Map<String, FlightZones.FlightZone>>field(zones, "zones").get("plot");
        zones.applyEdit(player, zone, "A".repeat(41), 4, 5);
        assertEquals("A".repeat(40), zone.name);
        zones.applyEdit(player, zone, "B".repeat(39) + Character.toString(0x20000), 4, 5);
        assertEquals("B".repeat(39), zone.name);
        zones.applyEdit(player, zone, " /@ ", 4, 5);
        assertEquals("Flight Plot", zone.name);
    }
    @Test void revocationGivesFallDamageGraceOnce() throws Exception {
        update(zones); when(player.isFlying()).thenReturn(true); when(player.getLocation()).thenReturn(new Location(world, 100, 64, 0)); update(zones);
        var fall = fallEvent(); zones.onFallDamage(fall); verify(fall).setCancelled(true);
        var nextFall = fallEvent(); zones.onFallDamage(nextFall); verify(nextFall, never()).setCancelled(true);
    }
    @Test void persistedGrantIsRecoveredAndRevokedOutsideZone() throws Exception {
        update(zones); var loaded = FlightZones.class.getDeclaredField("loaded"); loaded.setAccessible(true); loaded.set(zones, true);
        invoke(zones, "save");
        FlightZones recovered = new FlightZones(plugin); invoke(recovered, "load");
        assertTrue(this.<Set<UUID>>field(recovered, "pendingRevoke").contains(player.getUniqueId()));
        when(player.getAllowFlight()).thenReturn(true); when(player.getLocation()).thenReturn(new Location(world, 100, 64, 0)); update(recovered);
        verify(player).setAllowFlight(false); assertTrue(this.<Set<UUID>>field(recovered, "pendingRevoke").isEmpty());
    }
    @Test void hereListsAllOverlappingPlotsInThisWorldWithInclusiveBounds() throws Exception {
        when(plugin.permission(player, FlightZones.PERMISSION_ADMIN)).thenReturn(true);
        when(plugin.info(anyString())).thenAnswer(call -> call.getArgument(0));
        when(world.getName()).thenReturn("Build");
        var plots = this.<Map<String, FlightZones.FlightZone>>field(zones, "zones");
        plots.put("alpha", new FlightZones.FlightZone("alpha", "Build Plot", UUID.randomUUID(), "Alex",
                new Lumistones.BlockKey(world.getUID(), -1, 64, 1), 3, 2));
        plots.put("other", new FlightZones.FlightZone("other", "Remote", UUID.randomUUID(), "Steve",
                new Lumistones.BlockKey(UUID.randomUUID(), 0, 64, 0), 4, 5));
        try (var bukkit = mockStatic(Bukkit.class)) {
            zones.handleCommand(player, new String[]{"fz", "HERE"});
            bukkit.verifyNoInteractions();
        }
        var order = inOrder(player);
        order.verify(player).sendMessage("Flight zones here in Build (inclusive block ranges)");
        order.verify(player).sendMessage("alpha - Build Plot (owner Alex) · X -2 to 0, Y 63 to 64, Z 0 to 2");
        order.verify(player).sendMessage("plot - Build Plot (owner Owner) · X -1 to 2, Y 63 to 67, Z -1 to 2");
        verify(player, times(3)).sendMessage(anyString());
        verify(player, never()).setAllowFlight(anyBoolean());
        assertTrue(this.<Map<UUID, String>>field(zones, "granted").isEmpty());
    }
    @Test void hereReportsAnEmptyPositionAtTheExcludedUpperEdge() {
        when(plugin.permission(player, FlightZones.PERMISSION_ADMIN)).thenReturn(true);
        when(plugin.info(anyString())).thenAnswer(call -> call.getArgument(0));
        when(player.getLocation()).thenReturn(new Location(world, 0, 68, 0));
        zones.handleCommand(player, new String[]{"flightzone", "here"});
        verify(player).sendMessage("No flight zones cover your position.");
        assertEquals(List.of("here"), zones.tabComplete(new String[]{"fz", "He"}));
    }
    @Test void hereRequiresAnInGameAdministrator() {
        when(plugin.error(anyString())).thenAnswer(call -> call.getArgument(0));
        zones.handleCommand(player, new String[]{"fz", "here"});
        verify(player).sendMessage("You do not have permission to manage flight zones.");
        verify(player, never()).getLocation();
        var console = mock(org.bukkit.command.CommandSender.class);
        when(plugin.permission(console, FlightZones.PERMISSION_ADMIN)).thenReturn(true);
        zones.handleCommand(console, new String[]{"flightzone", "here"});
        verify(console).sendMessage(contains("/lumistones flightzone list"));
    }
    @Test void widthAndHeightUseHalfOpenBoundsAndMatchWorld() throws Exception {
        var zone = this.<Map<String, FlightZones.FlightZone>>field(zones, "zones").get("plot");
        assertTrue(zone.contains(new Location(world, -1, 63, -1))); assertTrue(zone.contains(new Location(world, 2.99, 67.99, 2.99)));
        assertFalse(zone.contains(new Location(world, 3, 64, 0))); assertFalse(zone.contains(new Location(world, 0, 68, 0))); assertFalse(zone.contains(new Location(world, 0, 62.99, 0)));
        World other = mock(World.class); when(other.getUID()).thenReturn(UUID.randomUUID()); assertFalse(zone.contains(new Location(other, 0, 64, 0)));
    }
    private Map<String, FlightZones.FlightZone> addSecondPlot(String name) throws Exception {
        var plots = this.<Map<String, FlightZones.FlightZone>>field(zones, "zones");
        var second = new FlightZones.FlightZone("abcd1234", name, UUID.randomUUID(), "Owner",
                new Lumistones.BlockKey(world.getUID(), 10, 64, 0), 4, 5);
        plots.put(second.id, second);
        return plots;
    }
    @Test void ambiguousRemovalLeavesBothMarkersIntact() throws Exception {
        var plots = addSecondPlot("Build Plot");
        var console = mock(CommandSender.class);
        when(plugin.permission(console, FlightZones.PERMISSION_ADMIN)).thenReturn(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            zones.handleCommand(console, new String[]{"flightzone", "remove", "Build"});
            zones.handleCommand(console, new String[]{"fz", "delete", "Build", "Plot"});
            assertEquals(Set.of("plot", "abcd1234"), plots.keySet());
            bukkit.verifyNoInteractions();
        }
    }
    @Test void exactMultiWordNameWinsOverLongerNamesForRemoval() throws Exception {
        var plots = addSecondPlot("Build Plot East");
        var console = mock(CommandSender.class);
        when(plugin.permission(console, FlightZones.PERMISSION_ADMIN)).thenReturn(true);
        var marker = mock(Block.class);
        when(world.getBlockAt(0, 64, 0)).thenReturn(marker);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld(world.getUID())).thenReturn(world);
            zones.handleCommand(console, new String[]{"flightzone", "remove", "bUiLd", "Plot"});
            assertEquals(Set.of("abcd1234"), plots.keySet());
            verify(marker).setType(Material.AIR, false);
        }
    }
    @Test void teleportAcceptsAnIdOrUniqueNameAndRejectsAmbiguousFragments() throws Exception {
        addSecondPlot("Build Plot East");
        when(plugin.permission(player, FlightZones.PERMISSION_ADMIN)).thenReturn(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld(world.getUID())).thenReturn(world);
            zones.handleCommand(player, new String[]{"flightzone", "tp", "Build"});
            verify(player, never()).teleport(any(Location.class));
            zones.handleCommand(player, new String[]{"flightzone", "tp", "ABCD1234"});
            zones.handleCommand(player, new String[]{"flightzone", "tp", "Plot", "East"});
            verify(player, times(2)).teleport(new Location(world, 10.5, 65, .5));
        }
    }
    private EntityDamageEvent fallEvent() { EntityDamageEvent event = mock(EntityDamageEvent.class); when(event.getEntity()).thenReturn(player); when(event.getCause()).thenReturn(EntityDamageEvent.DamageCause.FALL); return event; }
    private void update(FlightZones target) throws Exception { var method = FlightZones.class.getDeclaredMethod("updatePlayer", Player.class); method.setAccessible(true); method.invoke(target, player); }
    private void invoke(FlightZones target, String name) throws Exception { var method = FlightZones.class.getDeclaredMethod(name); method.setAccessible(true); method.invoke(target); }
    @SuppressWarnings("unchecked") private <T> T field(FlightZones target, String name) throws Exception { Field field = FlightZones.class.getDeclaredField(name); field.setAccessible(true); return (T)field.get(target); }
}
