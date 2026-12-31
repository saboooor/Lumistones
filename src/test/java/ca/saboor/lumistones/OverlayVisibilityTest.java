package ca.saboor.lumistones;

import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.mockito.Mockito.*;

class OverlayVisibilityTest {
    @Test void unactivatedPlayerCannotSeeOverlay() {
        var plugin = mock(Lumistones.class); var player = mock(Player.class); var overlay = mock(TextDisplay.class);
        var stone = new Stone(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0, 64, 0, "Hidden", false);
        when(overlay.isValid()).thenReturn(true);
        StoneModel.updateVisibility(plugin, player, stone, List.of(overlay));
        verify(player).hideEntity(plugin, overlay); verify(player, never()).showEntity(any(), any());
    }
    @Test void activationShowsOverlayAndRevokedAccessHidesItAgain() {
        var plugin = mock(Lumistones.class); var player = mock(Player.class); var overlay = mock(TextDisplay.class);
        var stone = new Stone(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0, 64, 0, "Home", false);
        when(plugin.canSeeOverlays(player, stone)).thenReturn(true, false);
        when(overlay.isValid()).thenReturn(true);
        StoneModel.updateVisibility(plugin, player, stone, List.of(overlay));
        StoneModel.updateVisibility(plugin, player, stone, List.of(overlay));
        var order = inOrder(player); order.verify(player).showEntity(plugin, overlay); order.verify(player).hideEntity(plugin, overlay);
    }
    @Test void allFacesShareOneAccessCheckAndInvalidEntitiesAreIgnored() {
        var plugin = mock(Lumistones.class); var player = mock(Player.class);
        var stone = new Stone(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0, 64, 0, "Home", false);
        var faces = new ArrayList<TextDisplay>();
        for (int i = 0; i < 8; i++) {
            TextDisplay face = mock(TextDisplay.class);
            when(face.isValid()).thenReturn(true);
            faces.add(face);
        }
        TextDisplay removed = mock(TextDisplay.class);
        faces.add(removed);
        when(plugin.canSeeOverlays(player, stone)).thenReturn(true);
        StoneModel.updateVisibility(plugin, player, stone, faces);
        verify(plugin).canSeeOverlays(player, stone);
        for (TextDisplay face : faces.subList(0, 8)) verify(player).showEntity(plugin, face);
        verifyNoMoreInteractions(player);
    }
    @Test void refreshIsLimitedToTheSelectedStoneOrWorld() throws Exception {
        var plugin = mock(Lumistones.class); var player = mock(Player.class);
        var model = mock(StoneModel.class, CALLS_REAL_METHODS);
        var home = new Stone(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0, 64, 0, "Home", false);
        var other = new Stone(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0, 64, 0, "Other", false);
        var first = mock(TextDisplay.class); var second = mock(TextDisplay.class);
        when(first.isValid()).thenReturn(true); when(second.isValid()).thenReturn(true);
        var stones = Lumistones.class.getDeclaredField("stones");
        stones.setAccessible(true); stones.set(plugin, Map.of(home.id(), home, other.id(), other));
        for (var entry : Map.of("plugin", plugin, "overlays", Map.of(home.id(), List.of(first), other.id(), List.of(second))).entrySet()) {
            var field = StoneModel.class.getDeclaredField(entry.getKey());
            field.setAccessible(true); field.set(model, entry.getValue());
        }
        model.refresh(player, home);
        verify(player).hideEntity(plugin, first);
        verifyNoMoreInteractions(player);
        model.refreshWorld(player, other.world());
        verify(player).hideEntity(plugin, second);
        verifyNoMoreInteractions(player);
    }
}
