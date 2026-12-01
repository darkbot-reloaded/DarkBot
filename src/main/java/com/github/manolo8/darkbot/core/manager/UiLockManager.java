package com.github.manolo8.darkbot.core.manager;

import com.github.manolo8.darkbot.Main;
import com.github.manolo8.darkbot.extensions.features.FeatureDefinition;
import eu.darkbot.api.API;
import eu.darkbot.api.extensions.PluginInfo;
import org.jetbrains.annotations.Nullable;

import java.util.function.LongSupplier;

/**
 * Semaphore that stops two features (modules, behaviours & queued tasks) from acting on the game
 * ui at the same time.
 *
 * <p>A feature acting on the ui (opening a window, clicking inside one, pressing a ui key bind)
 * keeps the ui locked for the {@link Action#getHoldMillis() hold time} of that action, and any
 * other feature trying to act during that window is simply <b>not allowed to act</b>: the action
 * isn't performed and {@code false} is returned, so the feature can check the result and retry on
 * a later tick with fresh state. Nothing is queued or replayed, so game input never runs with
 * coordinates or values captured before the wait.</p>
 *
 * <p>Bot-internal code is never affected: only actions performed while a feature is running
 * (inside a scope created by {@link #enterFeature(Object)}) take part in the lock, so login,
 * refresh, revive and the bot's own window closers always act immediately and are never blocked
 * by a plugin.</p>
 *
 * <p>A feature may keep acting while it owns the lock (each action renews it); the lock is
 * released as soon as nobody acts for the hold time of the last action.</p>
 */
public class UiLockManager implements API.Singleton {

    public enum Action {
        /** Opening, closing or toggling any game window. */
        VISIBILITY(1000),
        /** Mouse clicks and drags inside a game window. */
        CLICK(400),
        /** Ui key binds, like zoom, chat focus or the window toggles. */
        KEY(300);

        private final long holdMillis;

        Action(long holdMillis) {
            this.holdMillis = holdMillis;
        }

        public long getHoldMillis() {
            return holdMillis;
        }
    }

    private static UiLockManager INSTANCE;

    private final ThreadLocal<Scope> scope = new ThreadLocal<>();

    // Overridable in tests, so time is deterministic
    LongSupplier clock = System::nanoTime;

    private long lockedUntil;
    private @Nullable Object holder;
    private @Nullable Action heldAction;

    public static UiLockManager getInstance() {
        UiLockManager instance = INSTANCE;
        if (instance == null) {
            synchronized (UiLockManager.class) {
                if (INSTANCE == null) INSTANCE = new UiLockManager();
                instance = INSTANCE;
            }
        }
        return instance;
    }

    /**
     * Acquires the ui for the feature running in this thread.
     *
     * @return false if another feature is still using the ui, the caller should skip its action
     * and retry on a later tick
     */
    public static boolean tryAcquire(Action action) {
        return getInstance().acquire(action);
    }

    /**
     * Runs the operation right away if the ui is free, or skips it (it's never queued) when
     * another feature is using the ui.
     *
     * @return whether the operation was executed
     */
    public static boolean run(Action action, Runnable operation) {
        return getInstance().execute(action, operation);
    }

    /** Releases the ui if a feature that's being unloaded or replaced happens to hold it. */
    public static void forgetFeature(@Nullable Object feature) {
        if (feature != null) getInstance().forget(feature);
    }

    /**
     * Marks the start of a feature (module, behaviour or task) execution, so ui actions
     * performed in this thread are attributed to that feature. Always close the scope.
     */
    public Scope enterFeature(Object feature) {
        Scope next = new Scope(feature, scope.get());
        scope.set(next);
        return next;
    }

    /**
     * @return the feature currently executing in this thread, or null if this is bot-internal code
     */
    public @Nullable Object getCurrentFeature() {
        Scope current = scope.get();
        return current == null ? null : current.feature;
    }

    public boolean execute(Action action, Runnable operation) {
        if (!acquire(action)) return false;
        operation.run();
        return true;
    }

    public boolean acquire(Action action) {
        Scope current = scope.get();
        // Bot internals have priority over every feature and are never delayed nor locked out
        if (current == null) return true;

        long now = clock.getAsLong();
        synchronized (this) {
            if (isLocked(now) && holder != current.feature) return false;

            holder = current.feature;
            heldAction = action;
            lockedUntil = now + action.getHoldMillis() * 1_000_000L;
            return true;
        }
    }

    /**
     * @return whether another feature is currently using the game ui
     */
    public boolean isBusy() {
        synchronized (this) {
            if (!isLocked(clock.getAsLong())) return false;
            Scope current = scope.get();
            return current == null || current.feature != holder;
        }
    }

    public synchronized long getRemainingMillis() {
        return Math.max(0, (lockedUntil - clock.getAsLong()) / 1_000_000L);
    }

    public @Nullable String getHolder() {
        return ownerName(holder);
    }

    public @Nullable Action getHeldAction() {
        return heldAction;
    }

    public void forget(Object feature) {
        synchronized (this) {
            if (holder == feature) unlock();
        }
    }

    private boolean isLocked(long now) {
        return holder != null && now - lockedUntil < 0;
    }

    private void unlock() {
        lockedUntil = 0;
        holder = null;
        heldAction = null;
    }

    private static String ownerName(@Nullable Object feature) {
        if (feature == null) return "unknown";
        Main main = Main.INSTANCE;
        if (main != null && main.featureRegistry != null) {
            FeatureDefinition<?> fd = main.featureRegistry.getFeatureDefinition(feature);
            if (fd != null) {
                PluginInfo plugin = fd.getPluginInfo();
                String name = fd.getClazz().getSimpleName();
                return plugin == null ? "DarkBot/" + name : plugin.getName() + "/" + name;
            }
        }
        return feature.getClass().getSimpleName();
    }

    public final class Scope implements AutoCloseable {
        private final Object feature;
        private final @Nullable Scope parent;
        private boolean closed;

        private Scope(Object feature, @Nullable Scope parent) {
            this.feature = feature;
            this.parent = parent;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (parent == null) scope.remove();
            else scope.set(parent);
        }
    }
}
