package com.github.manolo8.darkbot.core.objects.facades;

import com.github.manolo8.darkbot.core.itf.Updatable;
import com.github.manolo8.darkbot.core.objects.SpriteObject;
import com.github.manolo8.darkbot.core.objects.swf.FlashMap;
import eu.darkbot.api.game.other.Point;

import java.util.Map;
import java.util.Optional;

import static com.github.manolo8.darkbot.Main.API;

/**
 * The feature menu, the bars of square icons that open windows.
 * <p>
 * Some windows are only created when they are opened for the first time after logging in, until then their icon is
 * the only way to open them. The bars can be moved and their icons change with events, so an icon is looked up when
 * asked for, nothing is read on every tick.
 */
public class FeaturesMenuMediator extends Updatable {
    /** From the corner of an icon to its middle, icons are squares of about 36 pixels. */
    private static final int ICON_CENTER = 18;

    /** Menu buttons, mapped to the description of what they open. */
    private final FlashMap<Long, Long> buttons = FlashMap.of(Long.class, Long.class);
    /** Menu bars, mapped to their description. */
    private final FlashMap<Long, Long> bars = FlashMap.of(Long.class, Long.class);
    private final SpriteObject sprite = new SpriteObject();

    @Override
    public void update() {
    }

    /**
     * @param featureId id of the window the icon opens, the same as its key in the window registry
     * @return the middle of the icon in screen coordinates, or empty if the menu doesn't show it,
     * for example because the feature is not available right now
     */
    public Optional<Point> getIconPosition(String featureId) {
        if (address == 0 || featureId == null) return Optional.empty();

        buttons.update(readAtom(0x70));
        for (Map.Entry<Long, Long> button : buttons.entrySet()) {
            long item = button.getValue();
            if (!featureId.equals(API.readString(item, 0x28)) || !API.readBoolean(item, 0x20)) continue;

            long bar = findBar(API.readString(item, 0x30));
            return bar == 0 ? Optional.empty() : iconCenter(button.getKey(), bar);
        }
        return Optional.empty();
    }

    private long findBar(String barId) {
        if (barId == null) return 0;

        bars.update(readAtom(0x50));
        for (Map.Entry<Long, Long> bar : bars.entrySet()) {
            if (barId.equals(API.readString(bar.getValue(), 0x20))) return bar.getKey();
        }
        return 0;
    }

    /** Adds up the positions of the display objects the icon is nested in, from the bar down to the button. */
    private Optional<Point> iconCenter(long button, long bar) {
        long list = API.readAtom(bar + 0xC8);
        if (list == 0) return Optional.empty();

        long[] nesting = {
                API.readAtom(bar + 0xA8),
                API.readAtom(list + 0xA8),
                API.readAtom(list + 0xE8),
                API.readAtom(button + 0xA8)
        };
        int x = ICON_CENTER, y = ICON_CENTER;
        for (long displayObject : nesting) {
            if (displayObject == 0) return Optional.empty();
            sprite.update(displayObject);
            sprite.update();
            x += sprite.x();
            y += sprite.y();
        }
        return Optional.of(Point.of(x, y));
    }
}
