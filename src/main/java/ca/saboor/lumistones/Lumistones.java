package ca.saboor.lumistones;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.event.world.*;
import org.bukkit.inventory.*;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import java.io.File;
import java.util.*;
import java.util.function.Consumer;

public final class Lumistones extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    final StoneIndex index = new StoneIndex();
    final Map<UUID, Stone> stones = index.byId;
    final Map<UUID, Set<UUID>> discoveries = new HashMap<>();
    final WorldDiscoveries worldDiscoveries = new WorldDiscoveries();
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private long nextCooldownCleanup;
    private final Map<UUID, PendingTravel> pending = new HashMap<>();
    NamespacedKey entityKey, itemKey;
    private DataFiles.Writer stoneWriter;
    private NaturalWaystones generation;
    private StoneModel model;
    private Dialogs dialogs;
    private WaystoneEffects effects;
    private FlightZones flightZones;
    private BedrockForms bedrockForms;
    private final Set<UUID> retrieving = new HashSet<>();
    private final Map<UUID, Stone> placing = new HashMap<>();
    private static final class PendingTravel {
        final Session session;
        final Stone target;
        final Location start;
        final Cost quoted;
        final BukkitTask task;
        final World destinationWorld;
        boolean completing;

        PendingTravel(Session session, Stone target, Location start, Cost quoted, BukkitTask task, World destinationWorld) {
            this.session = session;
            this.target = target;
            this.start = start;
            this.quoted = quoted;
            this.task = task;
            this.destinationWorld = destinationWorld;
        }
    }
    private record TravelOffer(Stone stone, Cost cost) {}
    record BlockKey(UUID worldId, int x, int y, int z) {
        static BlockKey from(Block block) { return new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ()); }
    }
    enum Menu { TRAVEL, MANAGEMENT, RESET }
    record Session(UUID token, UUID source, boolean scroll, long expires, Menu menu) {
        boolean remote() { return source == null && !scroll; }
        boolean allows(String command, String action) {
            return switch (menu) {
                case TRAVEL -> command.equals("choose");
                case MANAGEMENT -> command.equals("edit") && !action.equals("confirm-reset");
                case RESET -> command.equals("edit") && (action.equals("confirm-reset") || action.equals("back"));
            };
        }
    }

    @Override public void onEnable() {
        saveDefaultConfig(); entityKey = new NamespacedKey(this, "stone"); itemKey = new NamespacedKey(this, "item");
        model = new StoneModel(this); dialogs = new Dialogs(this); load(); recipes();
        bedrockForms = new BedrockForms(this); bedrockForms.refresh();
        flightZones = new FlightZones(this); flightZones.enable();
        generation = new NaturalWaystones(this); generation.enable();
        effects = new WaystoneEffects(this); effects.enable();
        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("lumistones")).setExecutor(this); getCommand("lumistones").setTabCompleter(this);
        for (Player player : Bukkit.getOnlinePlayers()) discoverWorld(player);
        for (World world : Bukkit.getWorlds()) for (Chunk chunk : world.getLoadedChunks()) model.reconcile(chunk);
    }
    @Override public void onDisable() {
        pending.values().forEach(trip -> trip.task.cancel()); pending.clear();
        sessions.clear();
        placing.clear();
        if (stoneWriter != null) stoneWriter.close(true);
        if (generation != null) generation.disable();
        if (flightZones != null) flightZones.disable();
        if (model != null) for (World world : Bukkit.getWorlds()) for (Chunk chunk : world.getLoadedChunks()) {
            if (!chunk.isEntitiesLoaded()) continue;
            for (Entity entity : chunk.getEntities()) if (model.stoneId(entity) != null) entity.remove();
        }
    }
    private void load() {
        File file = new File(getDataFolder(), "stones.yml");
        YamlConfiguration data = DataFiles.read(file);
        // A plugin manager can enable the same instance after a restore or a failed startup.
        Map<UUID, Stone> loaded = new LinkedHashMap<>();
        var section = DataFiles.section(data, "stones");
        if (section != null) for (String id : section.getKeys(false)) try {
            String root = "stones." + id + ".";
            // Before the private flag existed, public did not represent a global upgrade.
            boolean global = DataFiles.flag(data, root + "public") && data.contains(root + "private");
            Stone stone = new Stone(DataFiles.uuid(id, "stones"), DataFiles.uuid(data.get(root + "owner"), root + "owner"),
                    DataFiles.uuid(data.get(root + "world"), root + "world"), DataFiles.coordinate(data, root + "x"),
                    DataFiles.coordinate(data, root + "y"), DataFiles.coordinate(data, root + "z"),
                    data.getString(root + "name", "Waystone"), DataFiles.flag(data, root + "private"),
                    bodyMaterial(data.getString(root + "body-block", "POLISHED_ANDESITE")),
                    Math.min(16, DataFiles.dimension(data, root + "anchor-height", anchorHeight())),
                    DataFiles.flag(data, root + "owner-head"), global,
                    data.getString(root + "menu-icon", "TRAVEL"));
            if (loaded.putIfAbsent(stone.id(), stone) != null) throw new IllegalStateException("Duplicate stone ID");
        } catch (RuntimeException e) { throw new IllegalStateException("Invalid waystone record " + id + "; refusing to overwrite data", e); }
        var activations = DataFiles.discoveries(data, "discoveries");
        worldDiscoveries.load(data);
        // Replace the live index and install its writer only after validating every section.
        stones.clear();
        stones.putAll(loaded);
        discoveries.clear();
        discoveries.putAll(activations);
        stoneWriter = new DataFiles.Writer(this, file, this::stoneSnapshot);
    }
    private void save() {
        if (stoneWriter != null) stoneWriter.save();
    }
    private YamlConfiguration stoneSnapshot() {
        YamlConfiguration data = new YamlConfiguration();
        for (Stone stone : stones.values()) {
            String root = "stones." + stone.id() + ".";
            data.set(root + "owner", stone.owner().toString()); data.set(root + "world", stone.world().toString());
            data.set(root + "x", stone.x()); data.set(root + "y", stone.y()); data.set(root + "z", stone.z());
            data.set(root + "menu-icon", stone.customSprite() == null ? stone.icon().name() : stone.customSprite().stored()); data.set(root + "public", stone.publicAccess()); data.set(root + "owner-head", stone.ownerHead()); data.set(root + "anchor-height", stone.anchorHeight()); data.set(root + "body-block", stone.bodyBlock().name()); data.set(root + "name", stone.name()); data.set(root + "private", stone.privateAccess());
        }
        discoveries.forEach((player, ids) -> data.set("discoveries." + player, ids.stream().map(UUID::toString).toList()));
        worldDiscoveries.save(data);
        return data;
    }
    private ItemStack item(String type) {
        ItemStack item = new ItemStack(type.equals("waystone") ? parseMaterial(getConfig().getString("waystone-material", "LODESTONE"), Material.LODESTONE, "waystone-material") : Material.PAPER);
        var meta = item.getItemMeta(); meta.displayName(TextStyles.component("\u00a7d" + (type.equals("waystone") ? "Lumistone" : "Warp Scroll")));
        meta.lore((type.equals("waystone") ? List.of("\u00a77" + "Place, activate, and travel.", "\u00a77" + "Break to retrieve; sneak-click to manage.", "\u00a77" + "Sneak-click with a block to change material.") : List.of("\u00a77" + "Travel to an activated waystone.", "\u00a77" + "Consumed after successful travel.")).stream().map(TextStyles::component).toList());
        if (type.equals("waystone")) meta.setEnchantmentGlintOverride(getConfig().getBoolean("waystones.item-glint", true));
        meta.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, type); item.setItemMeta(meta); return item;
    }
    private StoneData placementData(ItemStack item, Block block, Player player) {
        var tags = item.getItemMeta().getPersistentDataContainer();
        UUID world = block.getWorld().getUID();
        String encoded = tags.get(new NamespacedKey(this, "stone_data"), PersistentDataType.STRING);
        if (encoded != null) {
            StoneData saved = StoneData.decode(encoded, world, block.getX(), block.getY(), block.getZ());
            if (!isBlock(saved.stone().bodyBlock())) throw new IllegalArgumentException("Invalid saved body block");
            return saved;
        }
        String body = tags.get(new NamespacedKey(this, "body_block"), PersistentDataType.STRING);
        UUID id = UUID.randomUUID();
        Stone stone = new Stone(id, player.getUniqueId(), world, block.getX(), block.getY(), block.getZ(),
                WaystoneNames.forStone(id), getConfig().getBoolean("waystones.private-by-default", false),
                body == null ? Material.POLISHED_ANDESITE : bodyMaterial(body), anchorHeight());
        return new StoneData(stone, Set.of());
    }
    private ItemStack bodyItem(Material material) { return colorItem(item("waystone"), material); }
    ItemStack savedItem(Stone stone) {
        Set<UUID> players = new HashSet<>();
        discoveries.forEach((player, ids) -> { if (ids.contains(stone.id())) players.add(player); });
        ItemStack item = bodyItem(stone.bodyBlock());
        var meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(new NamespacedKey(this, "stone_data"), PersistentDataType.STRING,
                new StoneData(stone, players).encode());
        meta.displayName(TextStyles.component(stone.name()));
        item.setItemMeta(meta); return item;
    }
    private ItemStack colorItem(ItemStack original, Material material) {
        ItemStack result = original.clone(); result.setAmount(1);
        var meta = result.getItemMeta();
        meta.setEnchantmentGlintOverride(getConfig().getBoolean("waystones.item-glint", true));
        meta.getPersistentDataContainer().set(new NamespacedKey(this, "body_block"), PersistentDataType.STRING, material.name());
        List<net.kyori.adventure.text.Component> lore = new ArrayList<>(meta.lore() == null ? List.of() : meta.lore());
        lore.removeIf(line -> net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(line).startsWith("Body block: "));
        lore.add(TextStyles.component("\u00a77Body block: " + material.name())); meta.lore(lore); result.setItemMeta(meta);
        return result;
    }
    private boolean isItem(ItemStack item, String type) {
        if (item == null || !item.hasItemMeta() || itemKey == null) return false;
        var data = item.getItemMeta().getPersistentDataContainer();
        return type.equals(data.get(itemKey, PersistentDataType.STRING));
    }
    boolean isAir(Material material) {
        return material == null || material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR;
    }
    boolean isBlock(Material material) {
        if (isAir(material)) return false;
        try { return material.isBlock(); }
        catch (Throwable ignored) { return material != Material.STICK && !material.name().endsWith("_SHARD") && !material.name().endsWith("_INGOT"); }
    }
    private void recipes() {
        NamespacedKey stoneKey = new NamespacedKey(this, "waystone"), scrollKey = new NamespacedKey(this, "scroll");
        Bukkit.removeRecipe(stoneKey); Bukkit.removeRecipe(scrollKey);
        NamespacedKey bodyKey = new NamespacedKey(this, "body_block");
        Bukkit.removeRecipe(bodyKey);
        if (getConfig().getBoolean("recipe.enabled", true)) {
            try {
                RecipeSettings settings = RecipeSettings.read(getConfig());
                if (settings.ingredients().values().stream().anyMatch(material -> !material.isItem())) throw new IllegalArgumentException("Recipe ingredients must be obtainable items");
                ShapedRecipe stone = new ShapedRecipe(stoneKey, item("waystone")); stone.shape(settings.shape().toArray(String[]::new));
                settings.ingredients().forEach(stone::setIngredient); Bukkit.addRecipe(stone);
            } catch (IllegalArgumentException e) { getLogger().warning("Waystone recipe disabled: " + e.getMessage()); }
        }
        if (getConfig().getBoolean("scroll.enabled")) {
            ShapedRecipe scroll = new ShapedRecipe(scrollKey, item("scroll")); scroll.shape(" P ", "PEP", " P ");
            scroll.setIngredient('P', Material.PAPER); scroll.setIngredient('E', Material.ENDER_PEARL); Bukkit.addRecipe(scroll);
        }
        for (Player player : Bukkit.getOnlinePlayers()) { if (Bukkit.getRecipe(stoneKey) != null) player.discoverRecipe(stoneKey); else player.undiscoverRecipe(stoneKey); if (getConfig().getBoolean("scroll.enabled")) player.discoverRecipe(scrollKey); }
    }
    @EventHandler public void join(PlayerJoinEvent event) {
        discoverWorld(event.getPlayer());
        model.refresh(event.getPlayer());
        if (Bukkit.getRecipe(new NamespacedKey(this, "waystone")) != null) event.getPlayer().discoverRecipe(new NamespacedKey(this, "waystone"));
        if (getConfig().getBoolean("scroll.enabled")) event.getPlayer().discoverRecipe(new NamespacedKey(this, "scroll"));
    }
    @EventHandler public void changedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        if (discoverWorld(player) && getConfig().getBoolean("teleport.require-world-discovery", false))
            model.refreshWorld(player, player.getWorld().getUID());
    }
    boolean discoverWorld(Player player) {
        // Track even while the requirement is disabled, so enabling it preserves visits.
        if (!worldDiscoveries.visit(player.getUniqueId(), player.getWorld().getUID())) return false;
        save();
        return true;
    }
    boolean worldDiscovered(Player player, UUID world) {
        return !getConfig().getBoolean("teleport.require-world-discovery", false)
                || player.getWorld().getUID().equals(world) || worldDiscoveries.visited(player.getUniqueId(), world);
    }
    static boolean worldEnabled(org.bukkit.configuration.Configuration config, String world) {
        return worldSetting(config, world, "") != null;
    }
    static Object worldSetting(org.bukkit.configuration.Configuration config, String world, String suffix) {
        var worlds = config.getConfigurationSection("enabled-worlds");
        if (worlds == null || world.isEmpty()) return null;
        // An empty path segment can resolve to its parent section in Bukkit.
        if (world.startsWith(".") || world.endsWith(".") || world.contains("..")) return null;
        String path = world + suffix;
        return config.options().copyDefaults() ? worlds.get(path) : worlds.get(path, null);
    }
    boolean worldEnabled(World world) { return world != null && worldEnabled(getConfig(), world.getName()); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void place(BlockPlaceEvent event) {
        if (!isItem(event.getItemInHand(), "waystone")) return;
        Player player = event.getPlayer(); Block block = event.getBlockPlaced();
        if (pendingAt(block)) { event.setCancelled(true); tell(player, "A waystone is being placed here."); return; }
        if (!worldEnabled(block.getWorld())) { event.setCancelled(true); tell(player, "Waystones are disabled in this world."); return; }
        if (!permission(player, "lumistones.place")) { event.setCancelled(true); tell(player, "You cannot place waystones."); return; }
        StoneData placement;
        try { placement = placementData(event.getItemInHand(), block, player); }
        catch (IllegalArgumentException exception) { event.setCancelled(true); tell(player, "This lumistone has invalid saved data."); return; }
        Stone placedStone = placement.stone();
        int clearance = Math.max(3, placedStone.anchorHeight());
        if (block.getY() + clearance > block.getWorld().getMaxHeight() || !block.getRelative(0, -1, 0).getType().isSolid()
                || !clearAbove(block, clearance) || occupied(block) != null) {
            event.setCancelled(true); tell(player, "You need solid ground and " + clearance + " clear blocks of space."); return;
        }
        if (tooClose(block.getLocation())) { event.setCancelled(true); tell(player, "Waystones must be at least " + minimumDistance() + " blocks apart."); return; }
        if (stones.containsKey(placedStone.id()) || placing.containsKey(placedStone.id())) { event.setCancelled(true); tell(player, "This lumistone is already placed."); return; }
        placing.put(placedStone.id(), placedStone);
        Material placedMaterial = event.getItemInHand().getType();
        Bukkit.getScheduler().runTask(this, () -> {
            if (placing.get(placedStone.id()) != placedStone) return;
            placing.remove(placedStone.id());
            if (event.isCancelled() || !event.canBuild() || block.getType() != placedMaterial) return;
            createAnchors(placedStone);
            stones.put(placedStone.id(), placedStone);
            for (UUID discoverer : placement.discoverers()) discoveries.computeIfAbsent(discoverer, ignored -> new HashSet<>()).add(placedStone.id());
            // Restoring an item keeps its owner. The placer may be a different player.
            recordActivation(player, placedStone);
            save();
            model.spawn(placedStone);
            if (player.isOnline() && owner(player, placedStone)) dialogs.manage(player, placedStone);
        });
    }
    private Stone occupied(Block block) {
        if (stones.isEmpty()) return null;
        return index.at(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ(), false);
    }
    private Stone anchorAt(Location location) {
        if (stones.isEmpty()) return null;
        return index.at(location.getWorld().getUID(), location.getBlockX(), location.getBlockY(), location.getBlockZ(), true);
    }
    int anchorHeight() { return Math.max(1, Math.min(16, getConfig().getInt("waystones.anchor-height", 2))); }
    int clearanceHeight() { return Math.max(3, anchorHeight()); }
    private boolean clearAbove(Block block, int clearance) {
        for (int dy = 1; dy < clearance; dy++) if (!block.getRelative(0, dy, 0).isEmpty()) return false;
        return true;
    }
    void createAnchors(Stone stone) {
        Block base = stone.location().getBlock();
        for (int dy = 0; dy < stone.anchorHeight() && base.getY() + dy < base.getWorld().getMaxHeight(); dy++) {
            Block block = base.getRelative(0, dy, 0);
            if (dy == 0 || block.getType().isAir()) block.setType(Material.POLISHED_TUFF_WALL, false);
        }
    }
    private void clearAnchors(Stone stone) {
        Block base = stone.location().getBlock();
        for (int dy = 0; dy < stone.anchorHeight() && base.getY() + dy < base.getWorld().getMaxHeight(); dy++) {
            Block block = base.getRelative(0, dy, 0);
            if (block.getType() == Material.POLISHED_TUFF_WALL || block.getType() == Material.BARRIER) block.setType(Material.AIR, false);
        }
    }
    // Air interactions can be pre-cancelled because paper has no vanilla right-click action.
    @EventHandler(priority = EventPriority.HIGHEST) public void blockClick(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.getAction() != Action.RIGHT_CLICK_BLOCK && event.getAction() != Action.RIGHT_CLICK_AIR) return;
        Stone stone = event.getClickedBlock() == null ? null : anchorAt(event.getClickedBlock().getLocation());
        if (stone != null) {
            boolean protectedClick = event.useInteractedBlock() == Event.Result.DENY;
            if (protectedClick && !getConfig().getBoolean("waystones.bypass-claim-protection", true)) return;
            event.setCancelled(true); click(event.getPlayer(), stone, !protectedClick);
        }
        else if (isItem(event.getItem(), "scroll")) { event.setCancelled(true); openScroll(event.getPlayer()); }
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void entityClick(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        Stone stone = stones.get(model.stoneId(event.getRightClicked()));
        if (stone != null) {
            boolean protectedClick = event.isCancelled();
            if (protectedClick && !getConfig().getBoolean("waystones.bypass-claim-protection", true)) return;
            event.setCancelled(true); click(event.getPlayer(), stone, !protectedClick);
        }
    }
    void click(Player player, Stone stone) {
        click(player, stone, true);
    }
    void click(Player player, Stone stone, boolean allowManagement) {
        if (!worldEnabled(player.getWorld())) { tell(player, "Waystones are disabled in this world."); return; }
        if (!permission(player, "lumistones.use")) return;
        if (!near(player, stone)) return;
        if (!canUse(player, stone)) { tell(player, "This waystone is private to its owner."); return; }
        ItemStack held = player.getInventory().getItemInMainHand();
        if (allowManagement && player.isSneaking() && held != null && held.getAmount() > 0 && isBlock(held.getType()) && !isAir(held.getType())
                && !isItem(held, "waystone") && !isItem(held, "scroll")) {
            changeBody(player, stone, held); return;
        }
        activate(player, stone);
        if (allowManagement && (!getConfig().getBoolean("require-sneak-to-manage", true) || player.isSneaking()) && owner(player, stone)) dialogs.manage(player, stone); else dialogs.destinations(player, stone, false);
    }
    void changeBody(Player player, Stone stone, ItemStack held) {
        if (!owner(player, stone)) { tell(player, "You do not own this waystone."); return; }
        if (stone.bodyBlock() == held.getType()) { tell(player, "This waystone already uses that material."); return; }
        Material material = held.getType();
        Stone updated = stone.material(material);
        model.remove(stone); stones.put(stone.id(), updated); model.spawn(updated); save();
        if (player.getGameMode() != GameMode.CREATIVE) held.setAmount(held.getAmount() - 1);
        tell(player, "Waystone material changed to " + material.name().toLowerCase(Locale.ROOT).replace('_', ' ') + ".");
    }
    private void openScroll(Player player) {
        if (!getConfig().getBoolean("scroll.enabled")) { tell(player, "Warp scrolls are disabled."); return; }
        if (permission(player, "lumistones.use")) dialogs.destinations(player, null, true);
    }
    private boolean recordActivation(Player player, Stone stone) {
        if (!canUse(player, stone)) return false;
        return discoveries.computeIfAbsent(player.getUniqueId(), ignored -> new HashSet<>()).add(stone.id());
    }
    void activate(Player player, Stone stone) {
        if (recordActivation(player, stone)) {
            save(); model.refresh(player, stone); tell(player, "Activated " + stone.name() + "."); player.playSound(player.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1, 1);
        }
    }
    boolean canUse(Player player, Stone stone) { return !stone.privateAccess() || stone.owner().equals(player.getUniqueId()); }
    boolean known(Player player, Stone stone) { return worldDiscovered(player, stone.world()) && listed(player, stone); }
    private boolean activated(Player player, Stone stone) {
        return discoveries.getOrDefault(player.getUniqueId(), Set.of()).contains(stone.id());
    }
    boolean listed(Player player, Stone stone) {
        return canUse(player, stone) && (activated(player, stone)
                || stone.publicAccess() && getConfig().getBoolean("waystones.public.enabled", false));
    }
    boolean canSeeOverlays(Player player, Stone stone) {
        // Global travel bypasses activation, but labels and runes still require a personal visit.
        return canUse(player, stone) && activated(player, stone) && worldDiscovered(player, stone.world());
    }
    boolean owner(Player player, Stone stone) { return stone.owner().equals(player.getUniqueId()) || permission(player, "lumistones.admin"); }
    boolean near(Player player, Stone stone) {
        if (!stone.world().equals(player.getWorld().getUID())) return false;
        Location position = player.getLocation();
        // Each wall is an interaction target. Measure to the closest wall's center.
        int offset = Math.clamp((long) position.getBlockY() - stone.y(), 0, stone.anchorHeight() - 1);
        double dx = position.getX() - (stone.x() + .5);
        double dy = position.getY() - (stone.y() + offset + .5);
        double dz = position.getZ() - (stone.z() + .5);
        return dx * dx + dy * dy + dz * dz <= 36;
    }
    Session session(Player player, Stone source, boolean scroll) {
        return session(player, source, scroll, Menu.TRAVEL);
    }
    Session session(Player player, Stone source, boolean scroll, Menu menu) {
        Session session = new Session(UUID.randomUUID(), source == null ? null : source.id(), scroll, System.currentTimeMillis() + 120_000, menu);
        sessions.put(player.getUniqueId(), session);
        return session;
    }
    Cost travelCost(Player player, Stone target, boolean scroll) {
        if (!getConfig().getBoolean("xp.enabled", true) || scroll && !(getConfig().contains("scroll.uses-cost", true) ? getConfig().getBoolean("scroll.uses-cost") : getConfig().getBoolean("scroll.uses-xp")) || player.getGameMode() == GameMode.CREATIVE) return Cost.FREE;
        boolean cross = !target.world().equals(player.getWorld().getUID());
        Cost minimum = Cost.read(getConfig(), "xp.minimum-cost", "xp.minimum-levels", 1);
        Cost maximum = Cost.read(getConfig(), "xp.maximum-cost", "xp.maximum-levels", 3);
        if (cross) return crossDimensionCost(getConfig());
        double distance = player.getLocation().distance(target.location());
        return new Cost(TravelRules.cost(distance, false, getConfig().getDouble("xp.blocks-per-level", 1000), minimum.levels(), maximum.levels(), 0),
                Math.min(maximum.money(), Math.max(Math.min(minimum.money(), maximum.money()), Math.ceil(distance / Math.max(1, getConfig().getDouble("xp.blocks-per-money", 1000))))));
    }
    static Cost crossDimensionCost(org.bukkit.configuration.Configuration config) {
        return config.contains("xp.cross-dimension-cost", true)
                ? Cost.read(config, "xp.cross-dimension-cost", null, 3)
                : Cost.read(config, "xp.cross-world-cost", "xp.cross-world-levels", 3);
    }
    Cost publicCost() { return Cost.read(getConfig(), "waystones.public.cost", null, 0); }
    private Session validSession(Player player, String token) {
        Session session = sessions.get(player.getUniqueId());
        return session != null && session.token().toString().equals(token) && session.expires() >= System.currentTimeMillis() ? session : null;
    }
    private boolean validSource(Player player, Session session) {
        if (!worldEnabled(player.getWorld())) return false;
        if (session.remote()) return getConfig().getBoolean("teleport.command-travel", false);
        if (session.scroll()) return getConfig().getBoolean("scroll.enabled") && isItem(player.getInventory().getItemInMainHand(), "scroll");
        Stone source = stones.get(session.source());
        return source != null && known(player, source) && near(player, source) && intactAnchor(source, player.getWorld());
    }
    private boolean intactAnchor(Stone stone, World world) {
        if (Bukkit.getWorld(stone.world()) != world || stone.y() < world.getMinHeight()
                || (long) stone.y() + stone.anchorHeight() > world.getMaxHeight()) return false;
        // Mining any wall retrieves the stone on the next tick. Its record can still be present.
        for (int dy = 0; dy < stone.anchorHeight(); dy++) {
            if (world.getBlockAt(stone.x(), stone.y() + dy, stone.z()).getType() != Material.POLISHED_TUFF_WALL) return false;
        }
        return true;
    }
    private void travel(Player player, Session session, Stone target) {
        if (!worldEnabled(player.getWorld())) { tell(player, "Waystones are disabled in this world."); return; }
        World destinationWorld = Bukkit.getWorld(target.world());
        if (destinationWorld == null) { tell(player, "The destination world is unavailable."); return; }
        if (!worldEnabled(destinationWorld)) { tell(player, "The destination world is disabled."); return; }
        if (!worldDiscovered(player, target.world())) { showDialog(player, Dialogs.worldDiscoveryRequired()); return; }
        if (!permission(player, "lumistones.use") || !known(player, target) || !validSource(player, session) || target.id().equals(session.source())) { tell(player, "This travel selection is no longer available."); return; }
        if (pending.containsKey(player.getUniqueId())) { tell(player, "A teleport is already in progress."); return; }
        if (cooldowns.getOrDefault(player.getUniqueId(), 0L) > System.currentTimeMillis()) { tell(player, "Your waystone is still recharging."); return; }
        if (!getConfig().getBoolean("teleport.cross-world") && !target.world().equals(player.getWorld().getUID())) { tell(player, "Cross-world travel is disabled."); return; }
        if (player.isInsideVehicle() || player.isGliding()) { tell(player, "Dismount and stop gliding before travelling."); return; }
        Cost quoted = travelCost(player, target, session.scroll());
        if (!EconomyPayment.affordable(player, quoted)) { tell(player, "You cannot pay this cost. Check your XP, balance, and economy provider."); return; }
        Location start = player.getLocation(); sessions.remove(player.getUniqueId());
        long warmup = Math.clamp(getConfig().getLong("teleport.warmup-seconds"), 0, 60);
        BukkitTask task = Bukkit.getScheduler().runTaskLater(this, () -> {
            PendingTravel trip = pending.get(player.getUniqueId());
            if (trip == null || trip.completing || trip.session != session) return;
            try {
                finishTravel(player, trip);
            } finally {
                pending.remove(player.getUniqueId(), trip);
            }
        }, Math.max(1, warmup * 20));
        pending.put(player.getUniqueId(), new PendingTravel(session, target, start, quoted, task, destinationWorld));
        if (warmup > 0) {
            player.sendMessage(TextStyles.component(info("Travelling to " + target.name() + "… Stay still. "))
                    .append(Component.text("[/ls cancel]", NamedTextColor.YELLOW)
                            .clickEvent(ClickEvent.runCommand("/lumistones cancel " + session.token()))));
        }
    }
    private boolean canTravel(Player player, PendingTravel trip, Stone current) {
        return current != null && player.isOnline() && !player.isDead() && !player.isInsideVehicle() && !player.isGliding()
                && permission(player, "lumistones.use") && validSource(player, trip.session)
                && player.getWorld() == trip.start.getWorld() && player.getLocation().distanceSquared(trip.start) <= .04
                && known(player, current);
    }
    private TravelOffer confirmTravel(Player player, PendingTravel trip, Consumer<String> reject) {
        if (pending.get(player.getUniqueId()) != trip) return null;
        // A retrieved stone keeps its ID when placed at a different destination.
        Stone current = currentPlacement(trip.target);
        if (!canTravel(player, trip, current)) { reject.accept("Teleport cancelled."); return null; }
        if (!getConfig().getBoolean("teleport.cross-world") && !current.world().equals(player.getWorld().getUID())) { reject.accept("Cross-world travel is disabled."); return null; }
        if (Bukkit.getWorld(current.world()) != trip.destinationWorld) { reject.accept("The destination world is unavailable."); return null; }
        if (!worldEnabled(trip.destinationWorld)) { reject.accept("The destination world is disabled."); return null; }
        Cost cost = travelCost(player, current, trip.session.scroll());
        if (cost.levels() > trip.quoted.levels() || cost.money() > trip.quoted.money()) {
            reject.accept("The travel cost increased to " + cost.label() + ". Select the destination again to confirm.");
            return null;
        }
        return new TravelOffer(current, cost);
    }
    private void finishTravel(Player player, PendingTravel trip) {
        Consumer<String> reject = reason -> tell(player, reason);
        TravelOffer selected = confirmTravel(player, trip, reject);
        if (selected == null) return;
        if (!EconomyPayment.affordable(player, selected.cost())) { tell(player, "You cannot pay this cost. Check your XP, balance, and economy provider."); return; }
        if (pending.get(player.getUniqueId()) != trip) return;
        if (Bukkit.getWorld(selected.stone().world()) != trip.destinationWorld) { tell(player, "The destination world is unavailable."); return; }
        Location destination = safeLanding(selected.stone(), player, trip.destinationWorld);
        if (pending.get(player.getUniqueId()) != trip) return;
        if (destination == null) { tell(player, "The destination has no safe landing space."); return; }

        // Loading even a neighbouring chunk can change the stone, its price or the held scroll.
        TravelOffer offer = confirmTravel(player, trip, reject);
        if (offer == null) return;
        if (!intactAnchor(offer.stone(), trip.destinationWorld)) { tell(player, "Teleport cancelled."); return; }
        ItemStack paymentScroll = trip.session.scroll() ? player.getInventory().getItemInMainHand() : null;
        if (TravelPayment.complete(player, destination, offer.cost(), paymentScroll,
                () -> beginTeleport(player, trip, offer, destination), () -> startCooldown(player.getUniqueId()))) {
            Stone current = offer.stone();
            effects.arrived(player, trip.start, current.name());
            if (Bukkit.getWorld(current.world()) == trip.destinationWorld) playTeleportSound(current.location().add(.5, .5, .5));
            tell(player, "Arrived at " + current.name() + ".");
        } else if (pending.get(player.getUniqueId()) == trip) tell(player, "Teleport was cancelled.");
    }
    private boolean beginTeleport(Player player, PendingTravel trip, TravelOffer offer, Location destination) {
        // A Vault callback can interrupt travel. Refund before reporting a failed payment.
        if (offer.cost().money() > 0 && (!offer.equals(confirmTravel(player, trip, ignored -> {}))
                || player.getLevel() < offer.cost().levels() || !intactAnchor(offer.stone(), trip.destinationWorld)
                || !safeSpace(destination))) return false;
        // Only our own teleport and its arrival callbacks are exempt from interruption.
        trip.completing = true;
        return true;
    }
    private void startCooldown(UUID player) {
        long now = System.currentTimeMillis();
        if (now >= nextCooldownCleanup) {
            cooldowns.values().removeIf(expires -> expires <= now);
            nextCooldownCleanup = now + 60_000;
        }
        long seconds = getConfig().getLong("teleport.cooldown-seconds");
        if (seconds > 0) cooldowns.put(player, now + Math.min(seconds, (Long.MAX_VALUE - now) / 1000) * 1000);
    }
    private Location safeLanding(Stone stone, Player player, World world) {
        Chunk chunk = world.getChunkAt(stone.x() >> 4, stone.z() >> 4);
        if (!chunk.isLoaded() && !chunk.load()) return null;
        if (!intactAnchor(stone, world)) return null;
        for (int radius = 1; radius <= 3; radius++) for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
            if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
            for (int dy : new int[]{0, 1, -1, 2, -2}) {
                Location location = new Location(world, stone.x() + (dx + .5), stone.y() + dy, stone.z() + (dz + .5));
                if (!safeSpace(location)) continue;
                location.setYaw(player.getLocation().getYaw()); location.setPitch(player.getLocation().getPitch()); return location;
            }
        }
        return null;
    }
    private boolean safeSpace(Location location) {
        if (outsideLandingBounds(location)) return false;
        Block feet = location.getBlock(), head = feet.getRelative(0, 1, 0), floor = feet.getRelative(0, -1, 0);
        return feet.isEmpty() && head.isEmpty() && supportsLanding(floor) && !reserved(feet) && !reserved(head);
    }
    private boolean supportsLanding(Block floor) {
        Material material = floor.getType();
        if (!material.isSolid() || hazardous(material)) return false;
        return material.isOccluding() || TravelRules.supportsLanding(floor.getCollisionShape().getBoundingBoxes());
    }
    private boolean outsideLandingBounds(Location location) {
        World world = location.getWorld();
        return world == null || location.getY() <= world.getMinHeight() || location.getY() + 1 >= world.getMaxHeight()
                || !world.getWorldBorder().isInside(location);
    }
    boolean unsafeMarkerLanding(Location location) {
        if (outsideLandingBounds(location)) return true;
        Block feet = location.getBlock(), marker = feet.getRelative(0, -1, 0);
        return !feet.isEmpty() || !feet.getRelative(0, 1, 0).isEmpty()
                || !marker.isSolid() || marker.isPassable() || hazardous(marker.getType());
    }
    private boolean hazardous(Material material) { return material == Material.MAGMA_BLOCK || material == Material.CACTUS || material == Material.CAMPFIRE || material == Material.SOUL_CAMPFIRE || material == Material.POWDER_SNOW; }
    private void cancel(Player player) {
        PendingTravel trip = pending.get(player.getUniqueId());
        if (trip == null || trip.completing) return;
        pending.remove(player.getUniqueId());
        trip.task.cancel();
        tell(player, "Teleport interrupted.");
    }
    // Teleports have a separate Bukkit handler list, even though they extend PlayerMoveEvent.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void teleport(PlayerTeleportEvent event) {
        move(event);
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void move(PlayerMoveEvent event) {
        if (event.getTo() != null && (event.getFrom().getWorld() != event.getTo().getWorld() || event.getFrom().distanceSquared(event.getTo()) > .0001)) cancel(event.getPlayer());
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void hurt(EntityDamageEvent event) { if (event.getEntity() instanceof Player player) cancel(player); }
    @EventHandler public void quit(PlayerQuitEvent event) { cancel(event.getPlayer()); sessions.remove(event.getPlayer().getUniqueId());  }
    @EventHandler public void death(PlayerDeathEvent event) { cancel(event.getEntity()); sessions.remove(event.getEntity().getUniqueId()); }
    @EventHandler(priority = EventPriority.MONITOR) public void chunkLoad(ChunkLoadEvent event) { model.reconcile(event.getChunk()); }
    @EventHandler(priority = EventPriority.MONITOR) public void entitiesLoad(EntitiesLoadEvent event) {
        model.removeOrphans(event.getChunk(), event.getEntities());
    }
    @EventHandler(priority = EventPriority.MONITOR) public void chunkUnload(ChunkUnloadEvent event) { model.unload(event.getChunk()); }
    @EventHandler public void worldLoad(WorldLoadEvent event) { for (Chunk chunk : event.getWorld().getLoadedChunks()) model.reconcile(chunk); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void breakStone(BlockBreakEvent event) {
        if (pendingAt(event.getBlock())) { event.setCancelled(true); return; }
        Stone stone = anchorAt(event.getBlock().getLocation()); if (stone == null) return;
        if (!owner(event.getPlayer(), stone)) {
            event.setCancelled(true); tell(event.getPlayer(), "You do not own this waystone."); return;
        }
        if (retrieving.contains(stone.id())) return;
        event.setDropItems(false); event.setExpToDrop(0);
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void brokenStone(BlockBreakEvent event) {
        Stone stone = anchorAt(event.getBlock().getLocation());
        if (stone == null || retrieving.contains(stone.id()) || !owner(event.getPlayer(), stone)) return;
        boolean dropItem = event.getPlayer().getGameMode() != GameMode.CREATIVE;
        // Wait for vanilla to remove the block and every protection listener to finish.
        getServer().getScheduler().runTask(this, () -> {
            if (event.isCancelled()) return;
            Stone current = currentPlacement(stone);
            if (current == null) return;
            Material remaining = event.getBlock().getType();
            // A waterlogged wall leaves a water source behind when mined.
            if (!isAir(remaining) && remaining != Material.WATER) return;
            ItemStack retrieved = dropItem ? savedItem(current) : null;
            clearAnchors(current); remove(current);
            if (retrieved != null) event.getBlock().getWorld().dropItemNaturally(current.location().add(.5, .5, .5), retrieved);
        });
    }
    private Stone currentPlacement(Stone original) {
        Stone current = stones.get(original.id());
        if (current == null || !current.world().equals(original.world()) || !current.owner().equals(original.owner())
                || current.x() != original.x() || current.y() != original.y() || current.z() != original.z()
                || current.anchorHeight() != original.anchorHeight()) return null;
        return current;
    }
    void remove(Stone stone) { model.remove(stone); stones.remove(stone.id()); discoveries.values().forEach(ids -> ids.remove(stone.id())); save(); }
    // Reserve the future stack until the placement callback installs its anchors.
    private boolean pendingAt(Block block) {
        if (placing.isEmpty()) return false;
        UUID world = block.getWorld().getUID();
        int x = block.getX(), y = block.getY(), z = block.getZ();
        for (Stone stone : placing.values()) {
            if (stone.world().equals(world) && stone.x() == x && stone.z() == z
                    && y >= stone.y() && y < stone.y() + Math.max(3, stone.anchorHeight())) return true;
        }
        return false;
    }
    private boolean reserved(Block block) { return occupied(block) != null || pendingAt(block); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void protectSpace(BlockPlaceEvent event) {
        boolean overlaps = event instanceof BlockMultiPlaceEvent multi
                ? multi.getReplacedBlockStates().stream().anyMatch(state -> reserved(state.getBlock()))
                : reserved(event.getBlockPlaced());
        if (overlaps && !isItem(event.getItemInHand(), "waystone")) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void piston(BlockPistonExtendEvent event) {
        // The moving head is absent from the list of blocks pushed by the piston.
        if (reserved(event.getBlock().getRelative(event.getDirection())) || event.getBlocks().stream()
                .anyMatch(block -> reserved(block) || reserved(block.getRelative(event.getDirection()))))
            event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void piston(BlockPistonRetractEvent event) { if (event.getBlocks().stream().anyMatch(block -> reserved(block) || reserved(block.getRelative(event.getDirection())))) event.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void explode(EntityExplodeEvent event) { event.blockList().removeIf(this::reserved); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void explode(BlockExplodeEvent event) { event.blockList().removeIf(this::reserved); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void burn(BlockBurnEvent event) { if (reserved(event.getBlock())) event.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void fade(BlockFadeEvent event) { if (reserved(event.getBlock())) event.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void fluid(BlockFromToEvent event) { if (reserved(event.getBlock()) || reserved(event.getToBlock())) event.setCancelled(true); }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload") && permission(sender, "lumistones.reload")) {
            reloadConfig(); boolean modelReloaded = model.reload(); recipes(); flightZones.reload(); bedrockForms.refresh(); for (World world : Bukkit.getWorlds()) for (Chunk chunk : world.getLoadedChunks()) model.reconcile(chunk); sender.sendMessage(modelReloaded ? "Lumistones configuration and model reloaded." : "Configuration reloaded; model.yml is invalid, keeping the previous model. Check the console."); return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("give") && permission(sender, "lumistones.give")) {
            Player target = args.length > 1 ? Bukkit.getPlayerExact(args[1]) : sender instanceof Player player ? player : null; String type = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "waystone";
            if (target == null || !Set.of("waystone", "scroll").contains(type)) { sender.sendMessage("/lumistones give <player> [waystone|scroll]"); return true; }
            ItemStack gift = item(type); if (type.equals("waystone")) gift.setAmount(Math.max(1, Math.min(64, getConfig().getInt("give-amount", 1))));
            target.getInventory().addItem(gift).values().forEach(extra -> target.getWorld().dropItemNaturally(target.getLocation(), extra)); return true;
        }
        if (args.length > 0 && Set.of("flightzone", "fz").contains(args[0].toLowerCase(Locale.ROOT))) { flightZones.handleCommand(sender, args); return true; }
        if (args.length > 0 && args[0].equalsIgnoreCase("list")) {
            list(sender, String.join(" ", Arrays.copyOfRange(args, 1, args.length)).strip());
            return true;
        }
        if (!(sender instanceof Player player)) { sender.sendMessage("/lumistones give <player> [waystone|scroll] | reload"); return true; }
        if (args.length > 0 && args[0].equalsIgnoreCase("cancel")) {
            PendingTravel trip = pending.get(player.getUniqueId());
            if (trip == null) tell(player, "No teleport is in progress.");
            else if (trip.completing) tell(player, "The teleport is already completing.");
            else if (args.length == 1 || args.length == 2 && trip.session.token().toString().equals(args[1])) cancel(player);
            else tell(player, "That teleport is no longer in progress.");
            return true;
        }
        if (args.length == 1 && args[0].equals("close")) { sessions.remove(player.getUniqueId()); return true; }
        if (args.length >= 3 && (args[0].equals("choose") || args[0].equals("edit"))) {
            Session session = validSession(player, args[1]); if (session == null) { tell(player, "This dialog has expired. Open the waystone again."); return true; }
            if (!session.allows(args[0], args[2])) return true;
            if (args[0].equals("choose")) {
                if (args[2].startsWith("filter:") || args[2].startsWith("sort:")) {
                    if (!permission(player, "lumistones.use") || !validSource(player, session)) return true;
                    boolean filtering = args[2].startsWith("filter:");
                    String filter = filtering ? args[2].substring(7) : args.length > 3 ? args[3] : "all";
                    String sort = filtering ? args.length > 3 ? args[3] : "default" : args[2].substring(5);
                    if (!Dialogs.validFilter(filter) || !Dialogs.validSort(sort)) { tell(player, "Invalid destination filter or sort."); return true; }
                    int page = 1;
                    if (args.length > 4) {
                        try { page = Integer.parseInt(args[4]); }
                        catch (NumberFormatException ignored) { page = 0; }
                        if (!filtering || args.length != 5 || page < 1) { tell(player, "Invalid destination page."); return true; }
                    }
                    dialogs.destinations(player, stones.get(session.source()), session.scroll(), filter, sort, page);
                    return true;
                }
                try { Stone target = stones.get(UUID.fromString(args[2])); if (target != null) travel(player, session, target); } catch (IllegalArgumentException ignored) { tell(player, "Invalid destination."); }
            } else {
                Stone stone = stones.get(session.source()); if (stone == null || !owner(player, stone) || !near(player, stone)) return true;
                if (args[2].equals("reset")) {
                    Session confirmation = session(player, stone, false, Menu.RESET);
                    showDialog(player, Dialogs.resetConfirmation(stone, confirmation.token().toString()));
                    return true;
                }
                if (args[2].equals("confirm-reset")) {
                    sessions.remove(player.getUniqueId());
                    Stone updated = stone.reset(getConfig().getBoolean("waystones.private-by-default", false));
                    model.remove(stone);
                    stones.put(stone.id(), updated);
                    discoveries.values().forEach(ids -> ids.remove(updated.id()));
                    model.spawn(updated); save();
                    tell(player, "Lumistone reset. Activate it again to use it.");
                    dialogs.manage(player, updated);
                    return true;
                }
                // All management actions submit the name as their trailing argument.
                if (!args[2].equals("rename") && Set.of("travel", "private", "public", "visibility", "owner-head", "icon", "discovered-by").contains(args[2]) && args.length > 3) {
                    String name = TravelRules.cleanName(String.join(" ", Arrays.copyOfRange(args, 3, args.length)));
                    if (name.isEmpty()) { tell(player, "Enter a name containing letters or numbers."); return true; }
                    if (!name.equals(stone.name())) {
                        model.remove(stone); stone = stone.named(name); stones.put(stone.id(), stone); model.spawn(stone); save();
                    }
                }
                if (args[2].equals("visibility")) { dialogs.visibility(player, stone, session.token().toString()); return true; }
                if (Set.of("set-private", "set-public", "set-global").contains(args[2])) {
                    String choice = args[2];
                    if ((choice.equals("set-private") && stone.privateAccess())
                            || (choice.equals("set-public") && !stone.privateAccess() && !stone.publicAccess())
                            || (choice.equals("set-global") && stone.publicAccess())) {
                        dialogs.manage(player, stone); return true;
                    }
                    if (stone.publicAccess()) {
                        if (choice.equals("set-private")) dialogs.confirmPrivate(player, stone, session.token().toString());
                        else dialogs.confirmLocal(player, stone, session.token().toString());
                        return true;
                    }
                    if (choice.equals("set-global")) {
                        if (!getConfig().getBoolean("waystones.public.enabled", false)) {
                            tell(player, "Global waystones are disabled."); dialogs.visibility(player, stone, session.token().toString()); return true;
                        }
                        if (!EconomyPayment.charge(player, publicCost())) {
                            tell(player, "You cannot pay the global waystone cost. Check your XP, balance, and economy provider.");
                            dialogs.visibility(player, stone, session.token().toString()); return true;
                        }
                    }
                    Stone updated = choice.equals("set-global") ? stone.withPublicAccess(true) : stone.visibility(choice.equals("set-private"));
                    stones.put(stone.id(), updated); model.refresh(updated); save();
                    dialogs.manage(player, updated); return true;
                }
                if (args[2].equals("icon")) { dialogs.icons(player, stone); return true; }
                if (args[2].equals("discovery-page") && args.length == 4) {
                    int page = discoveryPage(args[3]);
                    if (page < 1) tell(player, "Invalid discovery page.");
                    else dialogs.discoveredBy(player, stone, session.token().toString(), page);
                    return true;
                }
                if (args[2].equals("forget-player") && (args.length == 4 || args.length == 5)) {
                    int page = args.length == 5 ? discoveryPage(args[4]) : 1;
                    if (page < 1) { tell(player, "Invalid discovery page."); return true; }
                    try {
                        UUID target = UUID.fromString(args[3]);
                        Set<UUID> known = discoveries.get(target);
                        if (known != null && known.remove(stone.id())) {
                            save();
                            Player affected = Bukkit.getPlayer(target);
                            if (affected != null) model.refresh(affected, stone);
                            tell(player, "Player removed from this Lumistone’s discoveries.");
                        }
                        dialogs.discoveredBy(player, stone, session.token().toString(), page);
                    } catch (IllegalArgumentException exception) { tell(player, "Invalid player ID."); }
                    return true;
                }
                if (args[2].equals("discovered-by")) { dialogs.discoveredBy(player, stone, session.token().toString(), 1); return true; }
                if (args[2].equals("back")) { dialogs.manage(player, stone); return true; }
                if (args[2].equals("custom-icon")) {
                    showDialog(player, Dialogs.customIconMenu(stone, session.token().toString(), null, null)); return true;
                }
                if (Set.of("preview-icon", "apply-icon").contains(args[2])) {
                    try {
                        if (args.length != 5) throw new IllegalArgumentException("Enter valid atlas and sprite IDs without spaces.");
                        var sprite = DialogView.Sprite.parse(args[3], args[4]);
                        if (args[2].equals("preview-icon")) {
                            showDialog(player, Dialogs.customIconMenu(stone, session.token().toString(), sprite, null));
                        } else {
                            Stone updated = stone.withIcon(sprite.stored()); stones.put(stone.id(), updated); save(); dialogs.manage(player, updated);
                        }
                    } catch (IllegalArgumentException exception) {
                        showDialog(player, Dialogs.customIconMenu(stone, session.token().toString(), null, "Invalid atlas or sprite ID. Use namespace:path, for example minecraft:item/diamond."));
                    }
                    return true;
                }
                if (args[2].equals("set-icon") && args.length == 4) {
                    try {
                        DialogView.Icon icon = DialogView.Icon.valueOf(args[3]);
                        Stone updated = stone.withIcon(icon.name()); stones.put(stone.id(), updated); save(); dialogs.manage(player, updated);
                    } catch (IllegalArgumentException ignored) { tell(player, "Invalid waystone icon."); }
                    return true;
                }
                if (args[2].equals("rename") && args.length > 3) {
                    String name = TravelRules.cleanName(String.join(" ", Arrays.copyOfRange(args, 3, args.length)));
                    if (name.isEmpty()) { tell(player, "Enter a name containing letters or numbers."); return true; }
                    model.remove(stone); Stone updated = stone.named(name); stones.put(stone.id(), updated); model.spawn(updated); save();
                } else if (args[2].equals("travel")) { dialogs.destinations(player, stone, false); return true; }
                else if (args[2].equals("private")) {
                    if (stone.publicAccess()) { dialogs.confirmPrivate(player, stone, session.token().toString()); return true; }
                    Stone updated = stone.visibility(!stone.privateAccess()); stones.put(stone.id(), updated); model.refresh(updated); save();
                }
                else if (args[2].equals("confirm-private")) {
                    Stone updated = stone.visibility(true);
                    stones.put(stone.id(), updated); model.refresh(updated); save();
                    dialogs.manage(player, updated); return true;
                }
                else if (args[2].equals("public")) {
                    if (stone.publicAccess()) { dialogs.confirmLocal(player, stone, session.token().toString()); return true; }
                    if (!stone.publicAccess()) {
                        if (!getConfig().getBoolean("waystones.public.enabled", false)) { tell(player, "Global waystones are disabled."); return true; }
                        if (!EconomyPayment.charge(player, publicCost())) { tell(player, "You cannot pay the global waystone cost. Check your XP, balance, and economy provider."); return true; }
                    }
                    Stone updated = stone.withPublicAccess(!stone.publicAccess());
                    stones.put(stone.id(), updated); model.refresh(updated); save();
                    dialogs.manage(player, updated); return true;
                }
                else if (args[2].equals("confirm-local")) {
                    Stone updated = stone.withPublicAccess(false);
                    stones.put(stone.id(), updated); model.refresh(updated); save();
                    dialogs.manage(player, updated); return true;
                }
                else if (args[2].equals("owner-head")) {
                    Stone updated = stone.withOwnerHead(!stone.ownerHead());
                    model.remove(stone); stones.put(stone.id(), updated); model.spawn(updated); save();
                    dialogs.manage(player, updated); return true;
                }
                else if (args[2].equals("remove")) {
                    pickup(player, stone);
                }
                sessions.remove(player.getUniqueId());
            }
            return true;
        }
        if (args.length == 0) {
            if (!getConfig().getBoolean("teleport.command-travel", false)) tell(player, "Click a waystone or use a warp scroll to travel.");
            else if (permission(player, "lumistones.use")) dialogs.destinations(player, null, false);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (Set.of("tp", "teleport").contains(sub) && args.length > 1) {
            if (!getConfig().getBoolean("teleport.command-travel", false)) { tell(player, "Command travel is disabled. Click a waystone or use a warp scroll."); return true; }
            Stone target = findStone(String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
            if (target == null) tell(player, "No unique available waystone matched that ID or name.");
            else travel(player, session(player, null, false), target);
        } else if (sub.equals("rename") && args.length > 1) {
            Block block = player.getTargetBlockExact(8); Stone stone = block == null ? null : occupied(block);
            if (stone == null || !owner(player, stone)) tell(player, "Look at a waystone you own.");
            else rename(player, stone, String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
        } else if (sub.equals("private") && args.length > 2) {
            String privacy = args[args.length - 1];
            Stone stone = findStone(String.join(" ", Arrays.copyOfRange(args, 1, args.length - 1)));
            if (stone == null || !owner(player, stone)) tell(player, "You cannot manage that waystone.");
            else if (!Set.of("true", "false").contains(privacy.toLowerCase(Locale.ROOT))) tell(player, "Use true or false for privacy.");
            else { Stone updated = stone.visibility(Boolean.parseBoolean(privacy)); stones.put(stone.id(), updated); model.refresh(updated); save(); }
        } else if (Set.of("remove", "delete").contains(sub) && args.length > 1) {
            Stone stone = findStone(String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
            if (stone == null) tell(player, "No unique waystone matched that ID or name.");
            else pickup(player, stone);
        } else tell(player, "/lumistones list | tp <id> | rename <name> | private <id> <true|false> | remove <id> | flightzone | reload");
        return true;
    }
    private static int discoveryPage(String input) {
        try { return Integer.parseInt(input); }
        catch (NumberFormatException ignored) { return 0; }
    }
    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 0) return List.of();
        List<String> choices = new ArrayList<>();
        if (args.length == 1) {
            choices.addAll(List.of("list", "tp", "rename", "private", "remove"));
            if (sender instanceof Player) choices.add("cancel");
            for (String admin : List.of("give", "reload")) if (permission(sender, "lumistones." + admin)) choices.add(admin);
            if (permission(sender, "lumistones.flightzone.admin")) choices.add("flightzone");
        } else if (Set.of("flightzone", "fz").contains(args[0].toLowerCase(Locale.ROOT))) {
            return permission(sender, "lumistones.flightzone.admin") ? flightZones.tabComplete(args) : List.of();
        } else if (args.length == 2 && Set.of("tp", "teleport", "private", "remove", "delete").contains(args[0].toLowerCase(Locale.ROOT))) {
            stones.values().stream().filter(stone -> !(sender instanceof Player player) || known(player, stone)).map(stone -> stone.id().toString()).forEach(choices::add);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("give") && permission(sender, "lumistones.give")) Bukkit.getOnlinePlayers().stream().map(Player::getName).forEach(choices::add);
        else if (args.length == 3 && args[0].equalsIgnoreCase("give") && permission(sender, "lumistones.give")) choices.addAll(List.of("waystone", "scroll"));
        else if (args.length >= 3 && args[0].equalsIgnoreCase("private")) choices.addAll(List.of("true", "false"));
        return choices.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(args[args.length - 1].toLowerCase(Locale.ROOT))).toList();
    }
    boolean permission(CommandSender sender, String permission) {
        if (sender.isPermissionSet(permission)) return sender.hasPermission(permission);
        return sender.hasPermission(permission) ||
                (!permission.equals("lumistones.flightzone.fly") && sender.hasPermission("lumistones.admin"));
    }

    String error(String message) { return prefix() + "\u00a7c" + message; }
    String success(String message) { return prefix() + "\u00a7a" + message; }
    String info(String message) { return prefix() + "\u00a77" + message; }
    private String prefix() {
        String value = getConfig().getString("messages.prefix", "&d[Lumistones] &7");
        return TextStyles.prefix(value);
    }
    Material parseMaterial(String name, Material fallback, String setting) {
        Material material = Material.matchMaterial(name == null ? "" : name);
        if (material == null || !material.isBlock() || !material.isItem() || material.isAir() || !material.isSolid()) {
            getLogger().warning("Invalid " + setting + "; using " + fallback); return fallback;
        }
        return material;
    }
    private Material bodyMaterial(String name) {
        Material material = Material.matchMaterial(name);
        if (material == null || !material.isBlock() || material.isAir()) throw new IllegalArgumentException("Invalid body block: " + name);
        return material;
    }
    void showDialog(Player player, DialogView.MultiActionDialog dialog) {
        if (bedrockForms != null && bedrockForms.isBedrock(player)) bedrockForms.show(player, dialog); else player.showDialog(DialogView.paper(dialog));
    }
    void executeUiCommand(Player player, String command) {
        String prefix = "/lumistones ";
        if (!command.startsWith(prefix)) return;
        onCommand(player, getCommand("lumistones"), "lumistones", command.substring(prefix.length()).split(" +"));
    }
    private void list(CommandSender sender, String input) {
        if (!permission(sender, "lumistones.use")) return;
        String query = input.toLowerCase(Locale.ROOT);
        List<Stone> matches = stones.values().stream()
                .filter(stone -> query.isEmpty() || matchesQuery(stone, query))
                .filter(stone -> !(sender instanceof Player player) || known(player, stone))
                .sorted(Comparator.comparing(Stone::name).thenComparing(Stone::id)).toList();
        if (matches.isEmpty()) sender.sendMessage(info(query.isEmpty() ? "No waystones available." : "No matching waystones available."));
        for (Stone stone : matches)
            sender.sendMessage(info(stone.id() + " - " + stone.name() + " (" + (stone.privateAccess() ? "private" : stone.publicAccess() ? "global" : "local") + ")"));
    }
    private static boolean matchesQuery(Stone stone, String query) {
        return stone.id().toString().startsWith(query) || stone.name().toLowerCase(Locale.ROOT).contains(query);
    }
    Stone findStone(String input) {
        if (input.isBlank()) return null;
        List<Stone> matches = stones.values().stream().filter(stone -> stone.id().toString().equalsIgnoreCase(input) || stone.name().equalsIgnoreCase(input)).toList();
        if (matches.size() > 1) return null;
        if (matches.size() == 1) return matches.getFirst();
        String query = input.toLowerCase(Locale.ROOT);
        matches = stones.values().stream().filter(stone -> matchesQuery(stone, query)).toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }
    void rename(Player player, Stone stone, String value) {
        if (!owner(player, stone)) return;
        String name = TravelRules.cleanName(value); if (name.isEmpty()) { tell(player, "Enter a name containing letters or numbers."); return; }
        model.remove(stone); Stone updated = stone.named(name); stones.put(stone.id(), updated);
        if (updated.location().getWorld() != null) model.spawn(updated); save();
    }
    void pickup(Player player, Stone stone) {
        if (!owner(player, stone) || !stones.containsKey(stone.id()) || stone.location().getWorld() == null) return;
        Block block = stone.location().getBlock(); BlockBreakEvent event = new BlockBreakEvent(block, player);
        // Protection callbacks can trigger a separate break by the same player.
        if (!retrieving.add(stone.id())) return;
        try { Bukkit.getPluginManager().callEvent(event); } finally { retrieving.remove(stone.id()); }
        if (event.isCancelled()) { tell(player, "You cannot remove a waystone here."); return; }
        Stone current = currentPlacement(stone);
        if (current == null || !player.isOnline() || !owner(player, current)) return;
        ItemStack retrieved = savedItem(current);
        clearAnchors(current); remove(current);
        player.getInventory().addItem(retrieved).values().forEach(extra -> player.getWorld().dropItemNaturally(player.getLocation(), extra));
    }
    int minimumDistance() { return Math.max(0, getConfig().getInt("minimum-distance-blocks", 64)); }
    boolean tooClose(Location location) {
        int minimum = minimumDistance();
        if (minimum == 0 || stones.isEmpty() && placing.isEmpty()) return false;
        return index.tooClose(location.getWorld().getUID(), location.getBlockX(), location.getBlockY(),
                location.getBlockZ(), minimum, placing.values());
    }
    private void playTeleportSound(Location destination) {
        String configured = getConfig().getString("teleport-sound", "ENTITY_ENDERMAN_TELEPORT");
        if (configured == null || configured.isBlank() || configured.equalsIgnoreCase("NONE")) return;
        for (Sound sound : Registry.SOUNDS) {
            NamespacedKey key = Registry.SOUNDS.getKey(sound);
            if (key != null && (key.toString().equalsIgnoreCase(configured) || key.getKey().equalsIgnoreCase(configured)
                    || key.getKey().replace('.', '_').equalsIgnoreCase(configured))) {
                destination.getWorld().playSound(destination, sound, 1, 1); return;
            }
        }
        getLogger().warning("Unknown teleport-sound: " + configured);
    }
    void persist() { save(); }
    StoneModel models() { return model; }
    private void tell(Player player, String message) { player.sendMessage(info(message)); }
}

