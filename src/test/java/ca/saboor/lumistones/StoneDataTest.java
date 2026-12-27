package ca.saboor.lumistones;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class StoneDataTest {
    @Test void relocationPreservesIdentitySettingsAndDiscoverers() {
        UUID id = UUID.randomUUID(), owner = UUID.randomUUID(), world = UUID.randomUUID();
        Stone original = new Stone(id, owner, world, 1, 64, 2, "Home: upstairs", false,
                Material.DIAMOND_BLOCK, 5, true, true, "DIAMOND");
        Set<UUID> players = Set.of(owner, UUID.randomUUID());
        UUID destination = UUID.randomUUID();
        StoneData restored = StoneData.decode(new StoneData(original, players).encode(), destination, 8, 90, 12);
        assertEquals(new Stone(id, owner, destination, 8, 90, 12, original.name(), false,
                Material.DIAMOND_BLOCK, 5, true, true, "DIAMOND"), restored.stone());
        assertEquals(players, restored.discoverers());
        Stone privateStone = original.withPublicAccess(false).visibility(true);
        assertEquals(privateStone, StoneData.decode(new StoneData(privateStone, players).encode(), world, 1, 64, 2).stone());
    }
    @Test void corruptMetadataIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> StoneData.decode("id: bad", UUID.randomUUID(), 0, 0, 0));
    }
    @Test void shortenedUuidsCannotChangeAnItemsIdentityOrAccessList() {
        UUID world = UUID.randomUUID(), discoverer = UUID.randomUUID();
        var stone = new Stone(UUID.randomUUID(), UUID.randomUUID(), world, 1, 64, 2, "Home", true);
        String encoded = new StoneData(stone, Set.of(discoverer)).encode();
        for (UUID id : List.of(stone.id(), stone.owner(), discoverer)) {
            String bad = encoded.replace(id.toString(), "1-2-3-4-5");
            assertThrows(IllegalArgumentException.class, () -> StoneData.decode(bad, world, 0, 64, 0));
        }
    }
    @Test void malformedPortableFieldsCannotSilentlyChangeOnPlacement() {
        UUID world = UUID.randomUUID();
        var original = new Stone(UUID.randomUUID(), UUID.randomUUID(), world, 1, 64, 2, "Home", true);
        String encoded = new StoneData(original, Set.of()).encode();
        for (String bad : List.of(encoded.replace("name: Home", "name: ''"), encoded.replace("height: 2", "height: 17"),
                encoded.replace("private: true", "private: invalid"), encoded.replace("discoverers: []", "discoverers: [{}]"),
                encoded.replace("head: false", "head: wrong"), encoded.replace("icon: TRAVEL", "icon: []"))) {
            assertNotEquals(encoded, bad);
            assertThrows(IllegalArgumentException.class, () -> StoneData.decode(bad, world, 0, 64, 0));
        }
    }
    @Test void privateConfirmationWarnsAboutGlobalStatusAndRefunds() {
        UUID id = UUID.randomUUID();
        var view = Dialogs.privateConfirmation(new Stone(id, id, id, 0, 0, 0, "Home", false).withPublicAccess(true), "token");
        String message = view.getBase().body().getFirst().contents().toPlainText();
        assertTrue(message.contains("removes its global status"));
        assertTrue(message.contains("will not be refunded"));
        assertEquals("/lumistones edit token confirm-private", view.actions().getFirst().action().command());
        assertEquals("/lumistones edit token back", view.exit().action().command());
    }
    @Test void localConfirmationWarnsAndOffersCancel() {
        UUID id = UUID.randomUUID();
        var view = Dialogs.localConfirmation(new Stone(id, id, id, 0, 0, 0, "Home", false).withPublicAccess(true), "token");
        assertTrue(view.getBase().body().getFirst().contents().toPlainText().contains("will not be refunded"));
        assertEquals("/lumistones edit token confirm-local", view.actions().getFirst().action().command());
        assertEquals("/lumistones edit token back", view.exit().action().command());
    }
}
