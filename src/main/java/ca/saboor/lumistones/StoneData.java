package ca.saboor.lumistones;

import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import java.util.*;

/** Portable stone metadata, stored on the retrieved item across server restarts. */
record StoneData(Stone stone, Set<UUID> discoverers) {
    String encode() {
        var data = new YamlConfiguration();
        data.set("id", stone.id().toString()); data.set("owner", stone.owner().toString());
        data.set("name", stone.name()); data.set("private", stone.privateAccess());
        data.set("public", stone.publicAccess()); data.set("body", stone.bodyBlock().name());
        data.set("height", stone.anchorHeight()); data.set("head", stone.ownerHead());
        data.set("icon", stone.menuIcon());
        data.set("discoverers", discoverers.stream().map(UUID::toString).sorted().toList());
        return data.saveToString();
    }
    private static UUID savedId(Object value) {
        if (!(value instanceof String text)) throw new IllegalArgumentException("Expected a UUID");
        UUID id = UUID.fromString(text);
        if (!id.toString().equalsIgnoreCase(text)) throw new IllegalArgumentException("Incomplete UUID");
        return id;
    }
    static StoneData decode(String encoded, UUID world, int x, int y, int z) {
        try {
            var data = new YamlConfiguration(); data.loadFromString(encoded);
            if (!data.isString("name") || data.getString("name").isBlank() || !data.isInt("height")
                    || data.getInt("height") < 1 || data.getInt("height") > 16
                    || !data.isBoolean("private") || !data.isBoolean("public") || !data.isList("discoverers")
                    || (data.contains("head") && !data.isBoolean("head"))
                    || (data.contains("icon") && !data.isString("icon")))
                throw new IllegalArgumentException("Incomplete saved lumistone");
            var stone = new Stone(savedId(data.get("id")), savedId(data.get("owner")),
                    world, x, y, z, data.getString("name"), data.getBoolean("private"),
                    Material.valueOf(data.getString("body")), data.getInt("height"),
                    data.getBoolean("head"), data.getBoolean("public"), data.getString("icon"));
            Set<UUID> discoverers = new HashSet<>();
            for (Object id : data.getList("discoverers")) discoverers.add(savedId(id));
            return new StoneData(stone, Set.copyOf(discoverers));
        } catch (Exception exception) { throw new IllegalArgumentException("Invalid saved lumistone", exception); }
    }
}
