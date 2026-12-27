package ca.saboor.lumistones;

import ca.saboor.lumistones.DialogView.*;

import org.bukkit.entity.Player;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.object.ObjectContents;
import java.util.*;

final class Dialogs {
    private static final int DISCOVERIES_PER_PAGE = 16;
    private final Lumistones plugin;
    private static final int DESTINATIONS_PER_PAGE = 16;

    Dialogs(Lumistones plugin) { this.plugin = plugin; }
    static DialogBase base(String title, String message) {
        return new DialogBase(new TextComponent(title))
            .body(List.of(new PlainMessageBody(new TextComponent(message), 350)));
    }
    static ActionButton button(String label, String command, boolean dynamic) {
        return button(label, command, dynamic, Icon.INFO);
    }
    static ActionButton button(String label, String command, boolean dynamic, Icon icon) {
        Action action = new Action(command, dynamic);
        return new ActionButton(new TextComponent(label), action, 300, icon, description(command));
    }
    static String description(String command) {
        if (command.contains(" filter:")) return "Browse available Lumistones by category or owner.";
        if (command.contains(" sort:")) return "Change destination sorting while keeping the current filter.";
        if (command.contains(" discovery-page ")) return "Browse players who discovered this Lumistone.";
        if (command.contains(" forget-player")) return "Remove this player’s discovery of this Lumistone. They can activate it again by visiting; global stones remain available to everyone.";
        if (command.contains("reset")) return "Reset this Lumistone to defaults and clear its discoveries. Confirmation is required.";
        if (command.contains(" discovered-by")) return "Save the name and see who has discovered this waystone.";
        if (command.contains(" back")) return "Return to waystone management with the selected icon saved.";
        if (command.contains("flightzone") && command.contains("save")) return "Save the plot name, width, and height. Players inside the plot can fly.";
        if (command.contains("remove")) return "Remove this flight plot and its flight permissions.";
        if (command.contains("rename")) return "Save the edited waystone name and close this menu. Escape dismisses without saving.";
        if (command.contains("owner-head")) return "Save the name and toggle the owner's head on the waystone model.";
        if (command.contains("private")) return "Save the name and toggle owner-only access. Shared discoverable stones require each player to visit and activate them.";
        if (command.contains("public")) return "Save the name and toggle global access. Global stones are available to everyone without activation; enabling this charges the configured cost.";
        if (command.contains("set-icon")) return "Use this icon beside the waystone in the destination menu.";
        if (command.contains("icon")) return "Save the name and choose the icon shown beside this waystone in the destination menu.";
        if (command.contains("travel")) return "Save the name and open the list of activated destinations. Select a destination to teleport there.";
        if (command.contains("close")) return "Close this menu without travelling.";
        return "Select this destination to teleport there. Travel costs are charged after a successful teleport.";
    }
    static MultiActionDialog menu(DialogBase base, List<ActionButton> actions) {
        return new MultiActionDialog(base, actions, 1, button("Close", "/lumistones close", false, Icon.CLOSE));
    }
    static MultiActionDialog editingMenu(DialogBase base, List<ActionButton> actions, String prefix) {
        return new MultiActionDialog(base.canCloseWithEscape(true), actions.stream().map(action -> new ActionButton(action.label(), new Action(action.action().command() + " $(name)", true), 150, action.icon(), action.lore()).withSprite(action.customSprite())).toList(), 2,
                button("Close", prefix + "rename $(name)", true, Icon.CLOSE));
    }
    void destinations(Player player, Stone source, boolean scroll) {
        destinations(player, source, scroll, null);
    }
    void destinations(Player player, Stone source, boolean scroll, String filter) {
        destinations(player, source, scroll, filter, "default");
    }
    void destinations(Player player, Stone source, boolean scroll, String filter, String sort) {
        destinations(player, source, scroll, filter, sort, 1);
    }
    void destinations(Player player, Stone source, boolean scroll, String filter, String sort, int requestedPage) {
        if (!plugin.worldEnabled(player.getWorld())) { player.sendMessage(plugin.error("Waystones are disabled in this world.")); return; }
        Lumistones.Session session = plugin.session(player, source, scroll);
        DialogBase base = base(source == null ? "Warp Scroll" : source.name(), "Choose a waystone you have visited and activated." + (plugin.getConfig().getLong("teleport.warmup-seconds") > 0 ? " Stay still during the teleport warmup." : ""));
        String selected = filter == null ? "all" : filter;
        boolean categories = selected.equals("categories");
        boolean crossWorld = plugin.getConfig().getBoolean("teleport.cross-world");
        UUID viewer = player.getUniqueId();
        Map<UUID, String> worlds = new HashMap<>();
        List<Stone> available = new ArrayList<>();
        for (Stone target : plugin.stones.values()) {
            if (source != null && source.id().equals(target.id())) continue;
            if (!categories && !destinationMatches(target, viewer, selected)) continue;
            if (!crossWorld && !target.world().equals(player.getWorld().getUID())) continue;
            if (!plugin.listed(player, target)) continue;
            // Cache disabled and unavailable worlds too, only for this menu render.
            if (!worlds.containsKey(target.world())) {
                var world = org.bukkit.Bukkit.getWorld(target.world());
                worlds.put(target.world(), plugin.worldEnabled(world) ? world.getName() : null);
            }
            if (worlds.get(target.world()) != null) available.add(target);
        }

        Map<UUID, String> owners = new HashMap<>();
        if (categories || filter == null && available.size() > 16) {
            Map<UUID, Integer> counts = new HashMap<>();
            for (Stone target : available) counts.merge(target.owner(), 1, Integer::sum);
            counts.forEach((id, count) -> { if (count > 1) owners.put(id, ownerName(id)); });
            plugin.showDialog(player, destinationCategories(base, session.token().toString(), owners, sort));
            return;
        }

        for (Stone stone : available) owners.computeIfAbsent(stone.owner(), Dialogs::ownerName);
        available.sort(destinationOrder(viewer, sort, owners));
        List<ActionButton> actions = new ArrayList<>();
        String prefix = "/lumistones choose " + session.token();
        actions.add(button("Back", prefix + " filter:categories " + sort, false, Icon.HOME));
        String nextSort = switch (sort) {
            case "player" -> "name";
            case "name" -> "icon";
            case "icon" -> "distance";
            default -> "player";
        };
        actions.add(button("Sort by: " + sort, prefix + " sort:" + nextSort + " " + selected, false, Icon.INFO));
        if (available.size() > DESTINATIONS_PER_PAGE && !selected.equals("all")) {
            UUID playerId = player.getUniqueId();
            available = available.stream().filter(stone -> destinationMatches(stone, playerId, selected)).toList();
        }
        int pages = Math.max(1, Math.ceilDiv(available.size(), DESTINATIONS_PER_PAGE));
        int page = Math.clamp(requestedPage, 1, pages);
        String pageCommand = prefix + " filter:" + selected + " " + sort + " ";
        if (pages > 1) {
            String summary = available.size() + " destinations · Page " + page + " of " + pages;
            base.body(List.of(base.body().getFirst(), new PlainMessageBody(new TextComponent(summary), 350)));
            int end = page == pages ? available.size() : page * DESTINATIONS_PER_PAGE;
            available = available.subList((page - 1) * DESTINATIONS_PER_PAGE, end);
        }
        if (page > 1) actions.add(button("Previous page", pageCommand + (page - 1), false, Icon.BOOK));
        for (Stone target : available) {
            actions.add(destinationButton(player, target, scroll, session.token().toString(),
                    owners.get(target.owner()), worlds.get(target.world())));
        }
        if (actions.size() == 2) actions.add(button("No destinations available", "/lumistones close", false));
        if (page < pages) actions.add(button("Next page", pageCommand + (page + 1), false, Icon.BOOK));
        plugin.showDialog(player, menu(base, actions));
    }
    private ActionButton destinationButton(Player player, Stone target, boolean scroll, String token, String ownerName, String worldName) {
        UUID owner = target.owner().equals(new UUID(0, 0)) ? null : target.owner();
        Cost cost = plugin.travelCost(player, target, scroll);
        return new ActionButton(destinationRow(plugin.getConfig(), target, worldName, cost, target.world().equals(player.getWorld().getUID())),
                new Action("/lumistones choose " + token + " " + target.id(), false), 300, target.icon(), "Owner: " + ownerName + ". Select this destination to teleport there." + (cost.levels() > 0 || cost.money() > 0 ? " Travel costs are charged after a successful teleport." : ""), owner, ownerName).withSprite(target.customSprite());
    }
    static MultiActionDialog worldDiscoveryRequired() {
        return menu(base("World discovery required", "You need to discover this world before travelling there with Lumistones. Visit it through a portal or another route first."), List.of(button("OK", "/lumistones close", false, Icon.CLOSE)));
    }
    static String ownerName(UUID owner) {
        if (owner.equals(new UUID(0, 0))) return "Naturally generated";
        String name = org.bukkit.Bukkit.getOfflinePlayer(owner).getName();
        return name == null || name.isBlank() ? owner.toString() : name;
    }
    static MultiActionDialog destinationCategories(DialogBase base, String token) {
        return destinationCategories(base, token, Map.of(), "default");
    }
    static MultiActionDialog destinationCategories(DialogBase base, String token, Map<UUID, String> owners, String sort) {
        String prefix = "/lumistones choose " + token + " filter:";
        List<ActionButton> actions = new ArrayList<>();
        actions.add(button("All Lumistones", prefix + "all " + sort, false, Icon.TRAVEL));
        actions.add(new ActionButton(new TextComponent(" "), null, 1, null, ""));
        actions.add(button("Own Lumistones", prefix + "own " + sort, false, Icon.HOME));
        actions.add(button("Global Lumistones", prefix + "global " + sort, false, Icon.SHARED));
        actions.add(button("Others’ Lumistones", prefix + "others " + sort, false, Icon.OWNER));
        owners.entrySet().stream().sorted(Map.Entry.<UUID, String>comparingByValue(String.CASE_INSENSITIVE_ORDER)
                .thenComparing(Map.Entry.comparingByKey())).forEach(owner -> {
                    if (actions.size() == 5) actions.add(new ActionButton(new TextComponent(" "), null, 1, null, ""));
                    boolean natural = owner.getKey().equals(new UUID(0, 0));
                    Component head = natural ? null : Component.object(ObjectContents.playerHead(owner.getKey()))
                            .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(Component.text("Owner: " + owner.getValue())));
                    actions.add(new ActionButton(new TextComponent(natural ? "Naturally generated Lumistones" : owner.getValue() + "’s Lumistones",
                                    null, null, null, head),
                            new Action(prefix + "player:" + owner.getKey() + " " + sort, false), 300,
                            natural ? Icon.NATURE : null, "Browse this owner’s available Lumistones."));
                });
        return menu(base, actions);
    }
    static boolean validFilter(String filter) {
        if (Set.of("all", "own", "global", "others", "categories").contains(filter)) return true;
        if (!filter.startsWith("player:")) return false;
        try { UUID.fromString(filter.substring(7)); return true; }
        catch (IllegalArgumentException ignored) { return false; }
    }
    static boolean validSort(String sort) { return Set.of("default", "player", "name", "icon", "distance").contains(sort); }
    static boolean destinationMatches(Stone stone, UUID player, String filter) {
        return switch (filter) {
            case "all" -> true;
            case "own" -> stone.owner().equals(player);
            case "global" -> stone.publicAccess();
            case "others" -> !stone.owner().equals(player) && !stone.publicAccess();
            default -> filter.startsWith("player:") && stone.owner().toString().equals(filter.substring(7));
        };
    }
    static Comparator<Stone> destinationOrder(UUID player) {
        return Comparator.comparing((Stone stone) -> !stone.owner().equals(player))
                .thenComparing(Comparator.comparing(Stone::publicAccess).reversed()).thenComparing(Stone::name);
    }
    static Comparator<Stone> destinationOrder(UUID player, String sort, Map<UUID, String> owners) {
        Comparator<Stone> names = Comparator.comparing(Stone::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Stone::id);
        return switch (sort) {
            case "player" -> Comparator.comparing((Stone stone) -> owners.getOrDefault(stone.owner(), stone.owner().toString()), String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(Stone::owner).thenComparing(names);
            case "name" -> names;
            case "icon" -> Comparator.comparing((Stone stone) -> stone.customSprite() == null ? stone.icon().name() : stone.customSprite().stored(), String.CASE_INSENSITIVE_ORDER).thenComparing(names);
            case "distance" -> {
                Player viewer = org.bukkit.Bukkit.getPlayer(player);
                if (viewer == null) yield names;
                var origin = viewer.getLocation();
                UUID world = origin.getWorld().getUID();
                yield Comparator.comparingDouble((Stone stone) -> {
                    if (!world.equals(stone.world())) return Double.POSITIVE_INFINITY;
                    double dx = stone.x() - origin.getX(), dy = stone.y() - origin.getY(), dz = stone.z() - origin.getZ();
                    return dx * dx + dy * dy + dz * dz;
                }).thenComparing(names);
            }
            default -> destinationOrder(player).thenComparing(Stone::id);
        };
    }
    static TextComponent destinationRow(org.bukkit.configuration.Configuration config, Stone stone, String world, Cost cost, boolean sameWorld) {
        TextComponent main = destinationLabel(config, stone.name(), world, cost, true);
        Component text = main.paperText();
        String plain = main.toPlainText();
        Component globalIcon = null;
        if (stone.publicAccess()) {
            plain = "Global · " + plain;
            globalIcon = Component.object(ObjectContents.sprite(Key.key("minecraft:gui"), Key.key("minecraft:icon/language")))
                    .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(Component.text("Global")));
        }
        TextComponent tail = null;
        if (!sameWorld) {
            String alias = worldAlias(config, world);
            Component worldText = Component.text(" · ");
            String sprite = worldSprite(config, world);
            if (sprite != null) worldText = worldText.append(Component.object(ObjectContents.sprite(DialogView.spriteAtlas(), Key.key(sprite)))).append(Component.text(" "));
            tail = new TextComponent(" · " + alias, null, worldText.append(Component.text(alias)));
        }
        return new TextComponent(plain, main.xpLevels(), text, tail, globalIcon);
    }
    static TextComponent destinationLabel(org.bukkit.configuration.Configuration config, String name, String world, Cost cost) {
        return destinationLabel(config, name, world, cost, false);
    }
    static TextComponent destinationLabel(org.bukkit.configuration.Configuration config, String name, String world, Cost cost, boolean sameWorld) {
        TextComponent levels = destinationLabel(config, name, world, cost.levels(), sameWorld);
        if (cost.money() == 0) return levels;
        String suffix = (cost.levels() > 0 ? "" : " · ") + new Cost(0, cost.money()).label() + (cost.levels() > 0 ? " + " : "");
        return new TextComponent(levels.toPlainText() + suffix, levels.xpLevels(), levels.paperText().append(Component.text(suffix)));
    }
    static TextComponent destinationLabel(org.bukkit.configuration.Configuration config, String name, String world, int cost) {
        return destinationLabel(config, name, world, cost, false);
    }
    static TextComponent destinationLabel(org.bukkit.configuration.Configuration config, String name, String world, int cost, boolean sameWorld) {
        String plain = name;
        Component text = Component.text(name);
        if (!sameWorld) {
            String alias = worldAlias(config, world);
            plain += " · " + alias;
            text = Component.text(name + " · ");
            String sprite = worldSprite(config, world);
            if (sprite != null) text = text.append(Component.object(ObjectContents.sprite(DialogView.spriteAtlas(), Key.key(sprite)))).append(Component.text(" "));
            text = text.append(Component.text(alias + (cost > 0 ? " · " : "")));
        } else if (cost > 0) text = text.append(Component.text(" · "));
        if (cost > 0) plain += " · ";
        return new TextComponent(plain, cost > 0 ? cost : null, text);
    }
    static String worldSprite(org.bukkit.configuration.Configuration config, String world) {
        Object configured = Lumistones.worldSetting(config, world, ".sprite");
        String sprite = configured instanceof String value ? value : switch (world) {
            case "world" -> "minecraft:item/compass_16";
            case "world_nether" -> "minecraft:item/nether_star";
            case "world_the_end" -> "minecraft:item/ender_eye";
            default -> "";
        };
        if (sprite.isBlank()) return null;
        try { return Key.key(sprite).asString(); }
        catch (net.kyori.adventure.key.InvalidKeyException exception) { return null; }
    }
    static String worldAlias(org.bukkit.configuration.Configuration config, String world) {
        Object value = Lumistones.worldSetting(config, world, ".name");
        if (value == null) value = Lumistones.worldSetting(config, world, ""); // Legacy string aliases.
        if (value instanceof String alias && !alias.isBlank()) return alias;
        return switch (world) {
            case "world" -> "Overworld";
            case "world_nether" -> "Nether";
            case "world_the_end" -> "The End";
            default -> world;
        };
    }
    void manage(Player player, Stone stone) {
        var session = plugin.session(player, stone, false, Lumistones.Menu.MANAGEMENT);
        DialogBase base = base("Manage " + stone.name(), "Rename your waystone. Shift-right-click with a block to change its body material. Break either wall block to retrieve it. Every button saves the name. Escape dismisses without saving. Private stones can only be activated and used by their owner. Global stones are available to everyone without activation. Public stones require each player to visit and activate them.");
        base.inputs(List.of(new TextInput("name", new TextComponent("Name")).initial(stone.name()).maxLength(TravelRules.WAYSTONE_NAME_LIMIT)));
        List<ActionButton> actions = new ArrayList<>(); String prefix = "/lumistones edit " + session.token() + " ";
        actions.add(button("Change icon", prefix + "icon", false, stone.icon()).withSprite(stone.customSprite()));
        actions.add(button("Travel", prefix + "travel", false, Icon.TRAVEL));
        actions.add(button("Discovered by", prefix + "discovered-by", false, Icon.OWNER));
        actions.add(button("Visibility · " + (stone.privateAccess() ? "Private" : stone.publicAccess() ? "Global" : "Public"), prefix + "visibility", false, stone.privateAccess() ? Icon.PRIVATE : Icon.SHARED));
        if (!stone.owner().equals(new UUID(0, 0)))
            actions.add(button(stone.ownerHead() ? "Hide owner head" : "Show owner head", prefix + "owner-head", false, Icon.OWNER));
        actions.add(button("Reset Lumistone", prefix + "reset", false, Icon.RETRIEVE));
        plugin.showDialog(player, editingMenu(base, actions, prefix));
    }
    void visibility(Player player, Stone stone, String token) {
        plugin.showDialog(player, visibilityMenu(stone, token,
                plugin.getConfig().getBoolean("waystones.public.enabled", false), plugin.publicCost().label()));
    }
    static MultiActionDialog visibilityMenu(Stone stone, String token, boolean globalEnabled, String globalCost) {
        String prefix = "/lumistones edit " + token + " ";
        String selected = stone.privateAccess() ? "Private" : stone.publicAccess() ? "Global" : "Public";
        return new MultiActionDialog(base("Visibility · " + stone.name(),
                "Private: only the owner can activate and use it. Public: players must discover it before use. Global: everyone can use it without discovery. Current: " + selected + "."
                        + (globalEnabled ? "" : " Global waystones are disabled.")),
                List.of(button("Private" + (selected.equals("Private") ? " (selected)" : ""), prefix + "set-private", false, Icon.PRIVATE),
                        button("Public" + (selected.equals("Public") ? " (selected)" : ""), prefix + "set-public", false, Icon.SHARED),
                        button("Global" + (selected.equals("Global") ? " (selected)" : globalEnabled ? " · " + globalCost : " (disabled)"), prefix + "set-global", false, Icon.SHARED)),
                1, button("Back", prefix + "back", false, Icon.CLOSE));
    }
    void discoveredBy(Player player, Stone stone, String token, int page) {
        Map<UUID, String> names = new HashMap<>();
        plugin.discoveries.forEach((id, stones) -> {
            if (stones.contains(stone.id())) {
                String name = org.bukkit.Bukkit.getOfflinePlayer(id).getName();
                names.put(id, name == null || name.isBlank() ? id.toString() : name);
            }
        });
        plugin.showDialog(player, discoveryDetails(stone, token, names, page));
    }
    static MultiActionDialog discoveryDetails(Stone stone, String token, Map<UUID, String> names) {
        return discoveryDetails(stone, token, names, 1);
    }
    static MultiActionDialog discoveryDetails(Stone stone, String token, Map<UUID, String> names, int requestedPage) {
        int pages = 1 + Math.max(0, names.size() - 1) / DISCOVERIES_PER_PAGE;
        int page = Math.clamp(requestedPage, 1, pages);
        var players = names.entrySet().stream()
                .sorted(Map.Entry.<UUID, String>comparingByValue(String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(Map.Entry.comparingByKey()))
                .skip((long)(page - 1) * DISCOVERIES_PER_PAGE).limit(DISCOVERIES_PER_PAGE).toList();
        String message;
        if (names.isEmpty()) message = "No players have discovered this Lumistone yet.";
        else {
            message = pages == 1 ? "Discovered by (" + names.size() + "):\n" + String.join("\n", players.stream().map(Map.Entry::getValue).toList())
                    : names.size() + " players · Page " + page + " of " + pages;
            message += "\nRemove a discovery below. Players can discover this stone again by visiting and activating it. Global stones remain available to everyone.";
        }
        String prefix = "/lumistones edit " + token + " ";
        List<ActionButton> actions = new ArrayList<>();
        actions.add(button("Back", prefix + "back", false, Icon.CLOSE));
        if (page > 1) actions.add(button("Previous page", prefix + "discovery-page " + (page - 1), false, Icon.BOOK));
        for (var entry : players) actions.add(button("Remove · " + entry.getValue(),
                prefix + "forget-player " + entry.getKey() + (page == 1 ? "" : " " + page), false, Icon.RETRIEVE));
        if (page < pages) actions.add(button("Next page", prefix + "discovery-page " + (page + 1), false, Icon.BOOK));
        return menu(base("Discovered by · " + stone.name(), message), actions);
    }
    static MultiActionDialog resetConfirmation(Stone stone, String token) {
        String prefix = "/lumistones edit " + token + " ";
        return new MultiActionDialog(base("Reset Lumistone?", "Reset " + stone.name()
                + "? This restores its generated name, default privacy, polished andesite body, travel icon, and hidden owner head. "
                + "All discoveries of this stone and its global status will be cleared. Its owner and location stay the same. "
                + "Global upgrade costs will not be refunded. This cannot be undone."),
                List.of(button("Confirm · Reset Lumistone", prefix + "confirm-reset", false, Icon.RETRIEVE)), 1,
                button("Cancel", prefix + "back", false, Icon.CLOSE));
    }
    void confirmLocal(Player player, Stone stone, String token) {
        plugin.showDialog(player, localConfirmation(stone, token));
    }
    static MultiActionDialog localConfirmation(Stone stone, String token) {
        String prefix = "/lumistones edit " + token + " ";
        return new MultiActionDialog(base("Make public?", "Make " + stone.name() + " public? Players will need to discover it to use it. The currency and XP paid to make it global will not be refunded."),
                List.of(button("Confirm · Make public", prefix + "confirm-local", false, Icon.SHARED)), 1,
                button("Cancel", prefix + "back", false, Icon.CLOSE));
    }
    void confirmPrivate(Player player, Stone stone, String token) {
        plugin.showDialog(player, privateConfirmation(stone, token));
    }
    static MultiActionDialog privateConfirmation(Stone stone, String token) {
        String prefix = "/lumistones edit " + token + " ";
        return new MultiActionDialog(base("Make private?", "Make " + stone.name() + " private? This removes its global status and only its owner will be able to use it. The currency and XP paid to make it global will not be refunded."),
                List.of(button("Confirm · Make private", prefix + "confirm-private", false, Icon.PRIVATE)), 1,
                button("Cancel", prefix + "back", false, Icon.CLOSE));
    }
    void icons(Player player, Stone stone) {
        var session = plugin.session(player, stone, false, Lumistones.Menu.MANAGEMENT);
        plugin.showDialog(player, iconMenu(stone, session.token().toString()));
    }
    static MultiActionDialog iconMenu(Stone stone, String token) {
        List<ActionButton> actions = new ArrayList<>(Arrays.stream(Icon.values()).map(icon -> new ActionButton(
                new TextComponent(""), new Action("/lumistones edit " + token + " set-icon " + icon.name(), false), 20, icon,
                icon.name().replace('_', ' ') + (stone.customSprite() == null && icon == stone.icon() ? " (selected). " : ". ")
                        + "Use this icon beside the waystone in the destination menu.")).toList());
        actions.add(new ActionButton(new TextComponent("Custom"), new Action("/lumistones edit " + token + " custom-icon", false), 50, Icon.INFO, "Define an atlas sprite and preview it before applying."));
        return new MultiActionDialog(base("Waystone icon", "Choose the icon for " + stone.name() + "."), actions, 14,
                button("Back", "/lumistones edit " + token + " back", false, Icon.CLOSE));
    }

    static MultiActionDialog customIconMenu(Stone stone, String token, Sprite preview, String error) {
        Sprite current = preview != null ? preview : stone.customSprite();
        String prefix = "/lumistones edit " + token + " ";
        DialogBase base = base("Custom waystone icon", error != null ? error :
                "Enter atlas and sprite IDs. Preview before applying. Missing textures require a matching client resource pack. Java clients display the sprite; Bedrock forms show its ID.");
        base.inputs(List.of(new TextInput("atlas", new TextComponent("Atlas ID")).maxLength(256)
                        .initial(current == null ? DialogView.spriteAtlas().asString() : current.atlas().asString()),
                new TextInput("sprite", new TextComponent("Sprite ID")).maxLength(256)
                        .initial(current == null ? "minecraft:item/diamond" : current.texture().asString())));
        List<ActionButton> actions = new ArrayList<>();
        actions.add(button("Preview", prefix + "preview-icon $(atlas) $(sprite)", true, Icon.SPYGLASS));
        if (preview != null) actions.add(new ActionButton(new TextComponent("Apply · " + preview.texture().asString()),
                new Action(prefix + "apply-icon " + preview.atlas().asString() + " " + preview.texture().asString(), false),
                300, null, "Save this custom sprite as the waystone icon.").withSprite(preview));
        return new MultiActionDialog(base, actions, 1, button("Back", prefix + "icon", false, Icon.CLOSE));
    }
}
