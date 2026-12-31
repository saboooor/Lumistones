package ca.saboor.lumistones;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TravelPaymentTest {
    private record Receipt(boolean transactionSuccess) {}

    private org.mockito.MockedStatic<EconomyPayment> vault(Player player, boolean approved) {
        var bridge = mockStatic(EconomyPayment.class, CALLS_REAL_METHODS);
        bridge.when(() -> EconomyPayment.invoke("has", player, 12.5)).thenReturn(true);
        bridge.when(() -> EconomyPayment.invoke("withdrawPlayer", player, 12.5)).thenReturn(new Receipt(approved));
        bridge.when(() -> EconomyPayment.invoke("depositPlayer", player, 12.5)).thenReturn(new Receipt(true));
        return bridge;
    }

    @Test void declinedWithdrawalNeverTeleportsOrDeposits() {
        Player player = mock(Player.class);
        when(player.getLevel()).thenReturn(4);
        try (var bridge = vault(player, false)) {
            assertFalse(TravelPayment.complete(player, new Location(null, 0, 0, 0), new Cost(2, 12.5), null));
            bridge.verify(() -> EconomyPayment.invoke("withdrawPlayer", player, 12.5));
            bridge.verify(() -> EconomyPayment.invoke("depositPlayer", player, 12.5), never());
            verify(player, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
            verify(player, never()).giveExpLevels(anyInt());
        }
    }

    @Test void deniedOrThrowingTeleportReturnsOnlyTheWithdrawnMoneyOnce() {
        Player player = mock(Player.class);
        when(player.getLevel()).thenReturn(4);
        var scroll = mock(ItemStack.class);
        var landing = new Location(null, 3, 64, 5);
        when(player.teleport(landing, PlayerTeleportEvent.TeleportCause.PLUGIN))
                .thenReturn(false).thenThrow(new IllegalStateException("teleport failed"));
        var cost = new Cost(2, 12.5);
        try (var bridge = vault(player, true)) {
            assertFalse(TravelPayment.complete(player, landing, cost, scroll));
            bridge.verify(() -> EconomyPayment.invoke("depositPlayer", player, 12.5));
            assertThrows(IllegalStateException.class, () -> TravelPayment.complete(player, landing, cost, scroll));
            bridge.verify(() -> EconomyPayment.invoke("depositPlayer", player, 12.5), times(2));
            bridge.verify(() -> EconomyPayment.invoke("withdrawPlayer", player, 12.5), times(2));
            verify(player, never()).giveExpLevels(anyInt());
            verify(scroll, never()).setAmount(anyInt());
        }
    }

    @Test void successfulArrivalIsNotRefundedIfAnItemCallbackThrows() {
        Player player = mock(Player.class);
        when(player.getLevel()).thenReturn(4);
        var landing = new Location(null, 3, 64, 5);
        when(player.teleport(landing, PlayerTeleportEvent.TeleportCause.PLUGIN)).thenReturn(true);
        var scroll = mock(ItemStack.class);
        when(scroll.getAmount()).thenReturn(2);
        doThrow(new IllegalStateException("item changed")).when(scroll).setAmount(1);
        try (var bridge = vault(player, true)) {
            var onArrival = mock(Runnable.class);
            assertThrows(IllegalStateException.class,
                    () -> TravelPayment.complete(player, landing, new Cost(2, 12.5), scroll, onArrival));
            verify(onArrival).run();
            verify(player).giveExpLevels(-2);
            bridge.verify(() -> EconomyPayment.invoke("withdrawPlayer", player, 12.5));
            bridge.verify(() -> EconomyPayment.invoke("depositPlayer", player, 12.5), never());
        }
    }

    @Test void structuredCostDoesNotChargeLevelsWhenTeleportCancelled() {
        Player player = mock(Player.class);
        when(player.getLevel()).thenReturn(5);
        assertFalse(TravelPayment.complete(player, new Location(null, 1, 2, 3), new Cost(2, 0), null));
        verify(player, never()).giveExpLevels(anyInt());
    }
    @Test void unavailableMoneyProviderDoesNotChargeLevelsOrTeleport() {
        Player player = mock(Player.class);
        when(player.getLevel()).thenReturn(5);
        assertFalse(TravelPayment.complete(player, new Location(null, 1, 2, 3), new Cost(2, 10), null));
        verify(player, never()).giveExpLevels(anyInt());
        verify(player, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
    }
    @Test void deniedTeleportDoesNotChargeExperienceOrConsumeScroll() {
        Player player = mock(Player.class); ItemStack scroll = mock(ItemStack.class); Location destination = new Location(null, 1, 2, 3);
        when(player.getLevel()).thenReturn(5);
        when(player.teleport(destination, PlayerTeleportEvent.TeleportCause.PLUGIN)).thenReturn(false);
        assertFalse(TravelPayment.complete(player, destination, new Cost(3, 0), scroll));
        verify(player, never()).giveExpLevels(anyInt()); verify(scroll, never()).setAmount(anyInt());
    }
    @Test void successfulTeleportChargesOnceAfterTeleport() {
        Player player = mock(Player.class); ItemStack scroll = mock(ItemStack.class); Location destination = new Location(null, 1, 2, 3);
        when(player.getLevel()).thenReturn(5);
        when(player.teleport(destination, PlayerTeleportEvent.TeleportCause.PLUGIN)).thenReturn(true);
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL); when(scroll.getAmount()).thenReturn(4);
        assertTrue(TravelPayment.complete(player, destination, new Cost(2, 0), scroll));
        var order = inOrder(player, scroll); order.verify(player).teleport(destination, PlayerTeleportEvent.TeleportCause.PLUGIN);
        order.verify(player).giveExpLevels(-2); order.verify(scroll).setAmount(3);
    }
    @Test void creativeFreeTravelKeepsScroll() {
        Player player = mock(Player.class); ItemStack scroll = mock(ItemStack.class); Location destination = new Location(null, 1, 2, 3);
        when(player.getLevel()).thenReturn(5);
        when(player.teleport(destination, PlayerTeleportEvent.TeleportCause.PLUGIN)).thenReturn(true); when(player.getGameMode()).thenReturn(GameMode.CREATIVE);
        assertTrue(TravelPayment.complete(player, destination, new Cost(0, 0), scroll));
        verify(player, never()).giveExpLevels(anyInt()); verify(scroll, never()).setAmount(anyInt());
    }
}
