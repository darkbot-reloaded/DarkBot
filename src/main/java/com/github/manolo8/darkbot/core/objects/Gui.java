package com.github.manolo8.darkbot.core.objects;

import com.github.manolo8.darkbot.core.api.Capability;
import com.github.manolo8.darkbot.core.manager.UiLockManager;
import com.github.manolo8.darkbot.core.objects.swf.FlashListLong;
import com.github.manolo8.darkbot.utils.Offsets;
import eu.darkbot.api.API;

import java.util.function.LongConsumer;

import static com.github.manolo8.darkbot.Main.API;

public class Gui extends SpriteObject implements API, eu.darkbot.api.game.other.Gui {

    protected final Point pos = new Point();
    protected final Point size = new Point();
    protected final Point minimized = new Point();

    public long addressInfo, featureWindowDefinition;
    public boolean visible;

    @Deprecated public int x;
    @Deprecated public int y;
    public int width;
    public int height;

    protected boolean isTweening; // If it's in the middle of an animation
    protected long time;
    protected long update;

    private long lastReset;

    private FlashListLong tempArray;
    private FlashListLong tempChildArray;
    private boolean minimizable, closable;

    public void update() {
        if (address == 0) return;
        super.update();

        pos.update(API.readLong(addressInfo + 9 * 8));
        size.update(API.readLong(addressInfo + 10 * 8));
        // 11 * 8 = FeatureDefinitionVo
        // 12 * 8 = help text
        // 13 * 8 = tool tip
        minimized.update(API.readLong(addressInfo + 14 * 8));

        width = (int) Math.round(size.x);
        height = (int) Math.round(size.y);
        // Set pos relative to window size
        //x = (int) Math.round((MapManager.clientWidth - size.x) * 0.01 * pos.x);
        //y = (int) Math.round((MapManager.clientHeight - size.y) * 0.01 * pos.y);
        x = super.x;
        y = super.y;

        visible = API.readBoolean(addressInfo + 32); // Maximized
        // API.readMemoryBoolean(addressInfo + 36); // Toggle maximize (set to true/false when pressing H to show/hide)
        // API.readMemoryBoolean(addressInfo + 40); // Maximized changed (set to true when toggling maximized)
        // API.readMemoryBoolean(addressInfo + 44); // Settings on server
        // API.readMemoryBoolean(addressInfo + 48); // show on top

        isTweening = API.readBoolean(address + 0xC4);
        minimizable = API.readBoolean(featureWindowDefinition + 40);
        closable = API.readBoolean(featureWindowDefinition + 32);
    }

    @Override
    public void update(long address) {
        if (address == 0) {
            reset();
            // assign here so reset() can be used outside
            lastReset = System.currentTimeMillis();
        } else {
            super.update(address);
            this.addressInfo = API.readLong(address + 496);
            this.featureWindowDefinition = API.readLong(addressInfo + 88);
            this.update = System.currentTimeMillis();
            this.lastReset = 0;
        }
    }

    public void reset() {
        this.addressInfo = 0;
        this.address = 0;
        this.visible = false;
        this.height = 0;
        this.width = 0;
        this.update = 0;
        this.lastReset = 0;
    }

    @Deprecated
    public boolean lastUpdatedIn(long time) {
        return lastUpdatedOver(time);
    }

    public boolean lastUpdatedOver(long time) {
        return update != 0 && System.currentTimeMillis() - update > time;
    }

    public boolean lastResetOver(long time) {
        return lastReset != 0 && System.currentTimeMillis() - lastReset > time;
    }

    @Override
    public void click(int plusX, int plusY) {
        // Coordinates are resolved when the click runs, and dropped if the window is gone by then
        UiLockManager.run(UiLockManager.Action.CLICK, () -> {
            if (visible) API.mouseClick(x + plusX, y + plusY);
        });
    }

    @Override
    public void hover(int plusX, int plusY) {
        if (visible) API.mouseMove(x + plusX, y + plusY);
    }

    public void moveWindow(int newX, int newY) {
        UiLockManager.run(UiLockManager.Action.CLICK, () -> {
            if (!visible) return;
            API.mouseDown(x + 50, y + 10);
            API.mouseMove(newX + 50, newY + 10);
            API.mouseUp(newX + 50, newY + 10);
        });
    }

    /**
     * @return true only if the window is already in the desired state & the animation finished,
     * false if a toggle was needed (it may still be animating) or if another feature is using
     * the ui (nothing is toggled, retry on a later tick)
     */
    public boolean show(boolean value) {
        // Nothing to do: don't take the ui lock just to confirm the current state
        if (value == visible && isAnimationDone()) return true;
        // Another feature is acting on the ui: skip the toggle, the caller retries on a later tick
        if (!UiLockManager.tryAcquire(UiLockManager.Action.VISIBILITY)) return false;
        showInternal(value);
        return false;
    }

    private void showInternal(boolean value) {
        if (!trySetShowing(value)) return; // visibility state == value or still animating

        // visibility state != value
        if (minimizable && toggleVisibility())
            return;
        // closable windows can only be closed, but for now we are going to redirect to legacyToggle
        if (!value && closable && close())
            return;

        legacyToggle(value);
    }

    // without checking #isAnimationDone()
    public void hide() {
        if (!visible) return;
        setVisible(false);
    }

    protected void legacyToggle(boolean show) {
        if (show || minimized.address != 0) clickMinimized();
        else click(5, 5);
    }

    private void clickMinimized() {
        if (minimized.address != 0)
            API.mouseClick((int) minimized.x + 5, (int) minimized.y + 5);
    }

    protected boolean close() {
        // 0 = without close animation, 1 = with close animation(250ms)
        return API.hasCapability(Capability.DIRECT_CALL_METHOD)
            && API.callMethodChecked(true, "23(cleanup)(262?)11167211000", 162, address, 0);
    }

    private boolean toggleVisibility() {
        return API.hasCapability(Capability.DIRECT_CALL_METHOD)
                && API.callMethodChecked(true, "23(toggleVisibility)(2626?)1116321600", 186, address);
    }

    /**
     * @param value Desired visibility status
     * @return If action should be taken to change the visibility status. False when the window
     * is already in that state or its animation hasn't finished yet. Features go through
     * {@link #show(boolean)}, which also serializes the toggle with other features.
     */
    public boolean trySetShowing(boolean value) {
        if (value != visible && isAnimationDone()) {
            time = System.currentTimeMillis();
            return true;
        }
        return false;
    }

    protected int animationTime() {
        return 1000;
    }

    public boolean isAnimationDone() {
        return !isTweening && System.currentTimeMillis() - animationTime() > time;
    }

    /**
     * Doing action for each child of sprite after reading a wrapper.
     *
     * @param spriteAddress address of Sprite or object which extends Sprite
     * @param consumer to be executed every child.
     */
    public void forEachSpriteChild(long spriteAddress, LongConsumer consumer) {
        if (tempChildArray == null) tempChildArray = FlashListLong.ofSprite();

        tempChildArray.update(spriteAddress);
        tempChildArray.forEach(l -> consumer.accept(API.readLong(l, 216)));
    }

    /**
     * Get child of sprite
     * index of sprite must be known.
     *
     * @param childIndex set -1 to get last.
     */
    public long getSpriteChild(long spriteAddress, int childIndex) {
        return API.readLong(getSpriteChildWrapper(spriteAddress, childIndex), 0xD8 + Offsets.SPRITE_OFFSET);
    }

    /**
     * Get child of sprite wrapped in a object
     * index of sprite must be known.
     *
     * @param childIndex set -1 to get last.
     */
    public long getSpriteChildWrapper(long spriteAddress, int childIndex) {
        if (tempChildArray == null) tempChildArray = FlashListLong.ofSprite();

        tempChildArray.update(spriteAddress);
        return childIndex != -1 ? tempChildArray.getOrDefault(childIndex, 0) : tempChildArray.getLastElement();
    }

    /**
     * Sprite Object with id at 168 offset.
     */
    public long getSpriteElement(int elementsListId, int elementId) {
        long listAddr = getElementsList(elementsListId);
        return getSpriteElement(listAddr, elementId);
    }

    public long getSpriteElement(long elementsListAddress, int elementId) {
        if (elementsListAddress == 0) return 0;
        if (tempArray == null) tempArray = FlashListLong.ofArray();

        tempArray.update(API.readLong(elementsListAddress, 184));
        for (int i = 0; i < tempArray.size(); i++) {
            long addr = tempArray.getLong(i);
            if (API.readInt(addr, 168) == elementId)
                return addr;
        }

        return 0;
    }

    /**
     * An Array of Sprites Array with ids.
     */
    public long getElementsList(int elementsListId) {
        if (tempArray == null) tempArray = FlashListLong.ofArray();

        tempArray.update(API.readLong(address, 400));
        for (int i = 0; i < tempArray.size(); i++) {
            long addr = tempArray.getLong(i);
            if (API.readInt(addr, 172) == elementsListId)
                return addr;
        }
        return 0;
    }

    @Override
    public double getWidth() {
        return width;
    }

    @Override
    public double getHeight() {
        return height;
    }

    @Override
    public boolean isVisible() {
        return visible;
    }

    @Override
    public boolean setVisible(boolean visible) {
        return show(visible);
    }

    @Override
    public String toString() {
        return "Gui{" +
                "address=" + address +
                ", visible=" + visible +
                ", x=" + x +
                ", y=" + y +
                ", width=" + width +
                ", height=" + height +
                '}';
    }
}