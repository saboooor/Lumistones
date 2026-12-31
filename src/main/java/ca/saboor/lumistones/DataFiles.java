package ca.saboor.lumistones;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import java.io.File;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;
import java.util.function.Supplier;

final class DataFiles {
    private DataFiles() {}
    static YamlConfiguration read(File file) {
        YamlConfiguration yaml = new YamlConfiguration();
        if (file.exists()) try { yaml.load(file); }
        catch (Exception e) { throw new IllegalStateException("Cannot read " + file + "; refusing to overwrite data", e); }
        return yaml;
    }

    // Bukkit's convenience getters silently return empty collections or zero for wrong types.
    // Missing optional sections are valid on first run and when upgrading older saves.
    static ConfigurationSection section(ConfigurationSection data, String path) {
        var section = data.getConfigurationSection(path);
        if (section == null && data.contains(path)) throw invalid(path, "a mapping");
        return section;
    }

    static int coordinate(ConfigurationSection data, String path) {
        if (!data.isInt(path)) throw invalid(path, "an integer coordinate");
        return data.getInt(path);
    }

    static int dimension(ConfigurationSection data, String path, int fallback) {
        if (!data.contains(path)) return fallback;
        if (!data.isInt(path) || data.getInt(path) < 1) throw invalid(path, "a positive integer");
        return data.getInt(path);
    }

    static boolean flag(ConfigurationSection data, String path) {
        if (data.contains(path) && !data.isBoolean(path)) throw invalid(path, "a boolean");
        return data.getBoolean(path);
    }

    static UUID uuid(Object value, String path) {
        if (value instanceof String text) {
            try {
                UUID id = UUID.fromString(text);
                if (id.toString().equalsIgnoreCase(text)) return id;
            } catch (IllegalArgumentException ignored) { }
        }
        throw invalid(path, "a UUID");
    }

    static Set<UUID> ids(ConfigurationSection data, String path) {
        Set<UUID> ids = new HashSet<>();
        if (!data.contains(path)) return ids;
        List<?> values = data.getList(path);
        if (values == null) throw invalid(path, "a list of UUIDs");
        for (Object value : values) ids.add(uuid(value, path));
        return ids;
    }

    static Map<UUID, Set<UUID>> discoveries(ConfigurationSection data, String path) {
        Map<UUID, Set<UUID>> result = new HashMap<>();
        var section = section(data, path);
        if (section != null) for (String player : section.getKeys(false)) {
            UUID id = uuid(player, path);
            if (result.putIfAbsent(id, ids(data, path + "." + player)) != null)
                throw invalid(path, "unique player IDs");
        }
        return result;
    }

    private static IllegalStateException invalid(String path, String expected) {
        return new IllegalStateException("Invalid " + path + ", expected " + expected + "; refusing to overwrite data");
    }

    /** One server-thread retry per file. Always rebuild from the latest live data. */
    static final class Writer {
        private static final long RETRY_TICKS = 5L * 20;
        private final JavaPlugin plugin;
        private final Path path;
        private final Supplier<YamlConfiguration> snapshot;
        private BukkitTask retry;
        private boolean closed;

        Writer(JavaPlugin plugin, File file, Supplier<YamlConfiguration> snapshot) {
            this.plugin = plugin;
            this.path = file.toPath();
            this.snapshot = snapshot;
        }

        boolean pending() { return retry != null; }

        void save() {
            if (closed) return;
            if (tryWrite(plugin, path, snapshot.get())) {
                cancelRetry();
            } else if (!pending()) {
                retry = plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                    retry = null;
                    save();
                }, RETRY_TICKS);
            }
        }

        void close(boolean forceSave) {
            if (closed) return;
            closed = true;
            if (forceSave || pending()) {
                cancelRetry();
                tryWrite(plugin, path, snapshot.get());
            }
        }

        private void cancelRetry() {
            if (retry == null) return;
            retry.cancel();
            retry = null;
        }
    }

    private static boolean tryWrite(JavaPlugin plugin, Path path, YamlConfiguration yaml) {
        try {
            Path temp = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(temp, yaml.saveToString());
            try { Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING); }
            return true;
        } catch (IOException e) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE, "Could not save " + path, e);
            return false;
        }
    }
}
