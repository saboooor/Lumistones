package ca.saboor.lumistones;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import java.util.function.BooleanSupplier;

final class TravelPayment {
    private TravelPayment() {}
    static boolean complete(Player player, Location destination, Cost cost, ItemStack scroll) {
        return complete(player, destination, cost, scroll, () -> {});
    }

    static boolean complete(Player player, Location destination, Cost cost, ItemStack scroll, Runnable onArrival) {
        return complete(player, destination, cost, scroll, () -> true, onArrival);
    }

    static boolean complete(Player player, Location destination, Cost cost, ItemStack scroll,
                            BooleanSupplier beforeTeleport, Runnable onArrival) {
        if (!EconomyPayment.affordable(player, cost)
                || !EconomyPayment.transaction("withdrawPlayer", player, cost.money())) return false;
        boolean arrived = false;
        try {
            if (!beforeTeleport.getAsBoolean()) return false;
            arrived = player.teleport(destination, PlayerTeleportEvent.TeleportCause.PLUGIN);
        } finally {
            if (!arrived && cost.money() > 0) EconomyPayment.refund(player, new Cost(0, cost.money()));
        }
        if (!arrived) return false;

        // A later inventory or XP callback cannot undo a successful teleport.
        onArrival.run();
        if (cost.levels() > 0) player.giveExpLevels(-cost.levels());
        if (scroll != null && player.getGameMode() != GameMode.CREATIVE) scroll.setAmount(scroll.getAmount() - 1);
        return true;
    }
}
