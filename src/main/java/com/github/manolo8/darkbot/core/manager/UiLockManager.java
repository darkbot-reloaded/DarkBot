package com.github.manolo8.darkbot.core.manager;

import com.github.manolo8.darkbot.Main;
import com.github.manolo8.darkbot.extensions.features.FeatureDefinition;
import eu.darkbot.api.API;
import eu.darkbot.api.extensions.PluginInfo;
import org.jetbrains.annotations.Nullable;

import java.util.function.LongSupplier;

/**
 * Serializes game-ui actions between features (modules, behaviours & tasks). An action is skipped
 * when another feature is acting, never queued; bot-internal code doesn't take part in the lock.
 */
public class UiLockManager implements API.Singleton {

    public enum Action {
        VISIBILITY(1000),
        CLICK(400),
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

    public static boolean tryAcquire(Action action) {
        return getInstance().acquire(action);
    }

    public static boolean run(Action action, Runnable operation) {
        return getInstance().execute(action, operation);
    }

    public static void forgetFeature(@Nullable Object feature) {
        if (feature != null) getInstance().forget(feature);
    }

    public Scope enterFeature(Object feature) {
        Scope next = new Scope(feature, scope.get());
        scope.set(next);
        return next;
    }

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
