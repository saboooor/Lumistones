package ca.saboor.lumistones;

import org.bukkit.util.BoundingBox;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class TravelRulesTest {
    @Test void landingRequiresSupportUnderfoot() {
        assertFalse(TravelRules.supportsLanding(List.of()));
        var openTrapdoor = new BoundingBox(0, 0, 0, 1, 1, 0.1875);
        assertFalse(TravelRules.supportsLanding(List.of(openTrapdoor)));
        var lowerSlab = new BoundingBox(0, 0, 0, 1, 0.5, 1);
        assertTrue(TravelRules.supportsLanding(List.of(lowerSlab)));
        var closedTrapdoor = new BoundingBox(0, 0.8125, 0, 1, 1, 1);
        assertTrue(TravelRules.supportsLanding(List.of(closedTrapdoor)));
    }

    @Test void collisionAboveTheFloorCannotOverlapThePlayersFeet() {
        var floor = new BoundingBox(0, 0, 0, 1, 1, 1);
        var fence = new BoundingBox(0.375, 0, 0.375, 0.625, 1.5, 0.625);
        var edgePost = new BoundingBox(0, 0, 0, 0.125, 1.5, 0.125);
        var offset = new BoundingBox(0.25, 0, 0, 0.4, 1.5, 0.4);
        assertFalse(TravelRules.supportsLanding(List.of(fence)));
        assertFalse(TravelRules.supportsLanding(List.of(floor, offset)));
        assertFalse(TravelRules.supportsLanding(List.of(offset, floor)));
        assertTrue(TravelRules.supportsLanding(List.of(floor, edgePost)));
    }

    @Test void crossDimensionCostsSupportMoneyAndLegacySettings() {
        var config = new org.bukkit.configuration.file.YamlConfiguration();
        assertEquals(new Cost(3, 0), Lumistones.crossDimensionCost(config));
        config.set("xp.cross-world-levels", 7);
        assertEquals(new Cost(7, 0), Lumistones.crossDimensionCost(config));
        config.set("xp.cross-world-cost.money", 20);
        assertEquals(new Cost(0, 20), Lumistones.crossDimensionCost(config));
        config.set("xp.cross-dimension-cost.levels", 5);
        config.set("xp.cross-dimension-cost.money", 50);
        assertEquals(new Cost(5, 50), Lumistones.crossDimensionCost(config));
    }

    @Test void distanceCostsRoundUpAndRespectCaps() {
        assertEquals(1, TravelRules.cost(0, false, 1000, 1, 3, 3));
        assertEquals(1, TravelRules.cost(1000, false, 1000, 1, 3, 3));
        assertEquals(2, TravelRules.cost(1000.01, false, 1000, 1, 3, 3));
        assertEquals(3, TravelRules.cost(1_000_000, false, 1000, 1, 3, 3));
        assertEquals(7, TravelRules.cost(0, true, 1000, 1, 3, 7));
    }
    @Test void malformedConfigurationCannotCreateNegativeOrInfiniteCosts() {
        assertEquals(0, TravelRules.cost(1000, false, 0, -1, -3, -3));
        assertEquals(3, TravelRules.cost(1000, false, 0, 7, 3, 3));
        assertEquals(0, TravelRules.cost(0, true, 0, -1, -3, -3));
    }
    @Test void spacingAppliesOnlyWithinWorldAndAllowsExactBoundary() {
        var world = java.util.UUID.randomUUID();
        assertTrue(TravelRules.tooClose(world, 0, 64, 0, world, 63, 64, 0, 64));
        assertFalse(TravelRules.tooClose(world, 0, 64, 0, world, 64, 64, 0, 64));
        assertFalse(TravelRules.tooClose(world, 0, 64, 0, java.util.UUID.randomUUID(), 0, 64, 0, 64));
        assertFalse(TravelRules.tooClose(world, 0, 64, 0, world, 0, 64, 0, 0));
    }
    @Test void userNamesCannotInjectFormattingOrControlCharacters() {
        assertEquals("Spawn kill e", TravelRules.cleanName(" Spawn\n /kill @e § "));
        assertEquals("Café 世界", TravelRules.cleanName("Café 世界"));
        assertEquals(32, TravelRules.cleanName("x".repeat(100)).length());
        assertEquals("", TravelRules.cleanName("§\n/@"));
    }
    @Test void truncationKeepsWholeUnicodeLettersAndProducesReadableYaml() throws Exception {
        String letter = Character.toString(0x20000);
        String prefix = "a".repeat(31);
        String name = TravelRules.cleanName(prefix + letter + " extra");
        var saved = new org.bukkit.configuration.file.YamlConfiguration();
        saved.set("name", name);
        var loaded = new org.bukkit.configuration.file.YamlConfiguration();
        loaded.loadFromString(saved.saveToString());
        assertEquals(prefix, loaded.getString("name"));
        assertEquals("a".repeat(30) + letter, TravelRules.cleanName("a".repeat(30) + letter + "x"));
        assertEquals(prefix, TravelRules.cleanName(prefix + " extra"));
    }
}
