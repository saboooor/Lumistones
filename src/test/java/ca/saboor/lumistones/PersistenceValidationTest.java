package ca.saboor.lumistones;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersistenceValidationTest {
    private static final String ID = "4ce45219-f725-4896-a668-df639dade137";
    @TempDir Path directory;
    private final Lumistones plugin = mock(Lumistones.class, CALLS_REAL_METHODS);

    @BeforeEach void setup() throws Exception {
        doReturn(directory.toFile()).when(plugin).getDataFolder();
        doReturn("Lumistones").when(plugin).getName();
        doReturn("lumistones").when(plugin).namespace();
        doReturn(new YamlConfiguration()).when(plugin).getConfig();
        for (var entry : Map.of("stones", new LinkedHashMap<>(), "discoveries", new HashMap<>(),
                "worldDiscoveries", new WorldDiscoveries()).entrySet()) {
            var field = Lumistones.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(plugin, entry.getValue());
        }
    }

    private void load(Object target) throws Exception {
        var method = target.getClass().getDeclaredMethod("load");
        method.setAccessible(true);
        try { method.invoke(target); }
        catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException problem) throw problem;
            throw e;
        }
    }

    @ParameterizedTest @ValueSource(strings = {
            "stones: [broken]", "discoveries: wrong", "world-discoveries: [broken]",
            "discoveries:\n  " + ID + ": not-a-list",
            "discoveries:\n  " + ID + ": [1-2-3-4-5]",
            "world-discoveries:\n  " + ID + ": [{bad: record}]",
            "world-discoveries:\n  invalid-player: []",
            "stones:\n  " + ID + ": {owner: " + ID + ", world: " + ID + ", x: 1, z: 3}",
            "stones:\n  " + ID + ": {owner: " + ID + ", world: " + ID + ", x: 1, y: 2, z: 3, private: wrong}"
    })
    void malformedStoneDataCannotBeSilentlyRewritten(String content) throws Exception {
        Path file = Files.writeString(directory.resolve("stones.yml"), content);
        assertThrows(IllegalStateException.class, () -> load(plugin));
        plugin.persist();
        assertEquals(content, Files.readString(file));
    }

    @ParameterizedTest @ValueSource(strings = {
            "zones: [broken]", "zones:\n  plot: invalid", "granted-flight: invalid",
            "granted-flight: [" + ID + ", {bad: record}]",
            "zones:\n  plot: {owner: " + ID + ", world: " + ID + ", x: 1, y: 2, z: 3, width: broken}",
            "zones:\n  plot: {owner: " + ID + ", world: " + ID + ", x: 1, y: 2, z: 3, height: 4.5}",
            "zones:\n  plot: {owner: " + ID + ", world: " + ID + ", x: 1, y: 2, z: 3.5}"
    })
    void malformedZoneDataCannotLoseMarkersOrGrants(String content) throws Exception {
        Path file = Files.writeString(directory.resolve("flight-zones.yml"), content);
        var zones = new FlightZones(plugin);
        assertThrows(IllegalStateException.class, () -> load(zones));
        assertEquals(content, Files.readString(file));
    }

    @Test void legacyDimensionsCanBeAbsentButInvalidValuesCannotBecomeDefaults() {
        var data = new YamlConfiguration();
        assertEquals(2, DataFiles.dimension(data, "anchor-height", 2));
        data.set("anchor-height", 5);
        assertEquals(5, DataFiles.dimension(data, "anchor-height", 2));
        data.set("anchor-height", 0);
        assertThrows(IllegalStateException.class, () -> DataFiles.dimension(data, "anchor-height", 2));
    }

    @Test void malformedGenerationHistoryIsRejectedBeforeRegisteringEvents() throws Exception {
        Path file = Files.writeString(directory.resolve("natural-generation.yml"), "finished: invalid");
        NaturalWaystones generation = new NaturalWaystones(plugin);
        assertThrows(IllegalStateException.class, generation::enable);
        generation.disable();
        assertEquals("finished: invalid", Files.readString(file));
    }

    @Test void caseVariantsCannotOverwriteAnotherPlayersDiscoveryList() throws Exception {
        Files.writeString(directory.resolve("stones.yml"), "discoveries:\n  " + ID + ": [" + ID + "]\n  "
                + ID.toUpperCase(Locale.ROOT) + ": []");
        assertThrows(IllegalStateException.class, () -> load(plugin));
    }

    @Test void aSecondZoneCannotSilentlyTakeOverAnExistingMarker() throws Exception {
        String marker = "{owner: " + ID + ", world: " + ID + ", x: -1, y: 0, z: 8}";
        Files.writeString(directory.resolve("flight-zones.yml"), "zones:\n  one: " + marker + "\n  two: " + marker);
        assertThrows(IllegalStateException.class, () -> load(new FlightZones(plugin)));
    }

    @Test void oldSavesMayOmitOptionalSectionsAndRetainMutableDiscoveries() throws Exception {
        Files.writeString(directory.resolve("stones.yml"), "discoveries:\n  " + ID + ": [" + ID + "]");
        load(plugin);
        assertTrue(plugin.discoveries.get(UUID.fromString(ID)).remove(UUID.fromString(ID)));
        Files.writeString(directory.resolve("flight-zones.yml"), "zones: {}");
        load(new FlightZones(plugin));
    }
}
