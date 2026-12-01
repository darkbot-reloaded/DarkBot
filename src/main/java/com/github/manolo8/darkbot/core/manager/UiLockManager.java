package com.github.manolo8.darkbot.core.manager;

import com.github.manolo8.darkbot.Main;
import com.github.manolo8.darkbot.extensions.features.FeatureDefinition;
import eu.darkbot.api.API;
import eu.darkbot.api.extensions.PluginInfo;
import org.jetbrains.annotations.Nullable;

/**
 * Serializes game-ui actions between features (modules, behaviours & tasks). An
 * action is skipped
 * when another feature is acting, never queued; bot-internal code doesn't take
 * part in the lock.
 * A feature that keeps renewing its own hold is forced to yield after a while
 * when another feature
 * is waiting, so it can't monopolize the ui.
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

    private static final long NO_CONTENTION = Long.MIN_VALUE;

    private static final long MAX_CONTINUOUS_HOLD_MILLIS = 60_000;
    private static final long YIELD_COOLDOWN_MILLIS = 60_000;
    private static final long CONTENTION_MEMORY_MILLIS = 10_000;

    private static UiLockManager INSTANCE;

    private final ThreadLocal<Scope> scope = new ThreadLocal<>();

    private long lockedUntil;
    private long holdStart;
    private long yieldedUntil;
    private long lastContention = NO_CONTENTION;
    private @Nullable Object holder;
    private @Nullable Object yieldedFeature;
    private @Nullable Action heldAction;

    public static UiLockManager getInstance() {
        UiLockManager instance = INSTANCE;
        if (instance == null) {
            synchronized (UiLockManager.class) {
                if (INSTANCE == null) {
                    INSTANCE = new UiLockManager();
                }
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
        if (feature != null) {
            getInstance().forget(feature);
        }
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
        if (!acquire(action)) {
            return false;
        }
        operation.run();
        return true;
    }

    public boolean acquire(Action action) {
        Scope current = scope.get();
        if (current == null) {
            return true;
        }

        long now = System.nanoTime();
        synchronized (this) {
            if (yieldedFeature == current.feature && now - yieldedUntil < 0)
                return false;

            if (isLocked(now) && holder != current.feature) {
                lastContention = now;
                return false;
            }

            if (holder != current.feature || !isLocked(now)) {
                holdStart = now;
            }

            if (now - holdStart >= MAX_CONTINUOUS_HOLD_MILLIS * 1_000_000L && recentlyContended(now)) {
                yieldLock(current.feature, now);
                return false;
            }

            holder = current.feature;
            heldAction = action;
            lockedUntil = Math.max(lockedUntil, now + action.getHoldMillis() * 1_000_000L);
            return true;
        }
    }

    public boolean isBusy() {
        synchronized (this) {
            if (!isLocked(System.nanoTime())) {
                return false;
            }
            Scope current = scope.get();
            return current == null || current.feature != holder;
        }
    }

    public synchronized long getRemainingMillis() {
        return Math.max(0, (lockedUntil - System.nanoTime()) / 1_000_000L);
    }

    public @Nullable String getHolder() {
        return ownerName(holder);
    }

    public @Nullable Action getHeldAction() {
        return heldAction;
    }

    public void forget(Object feature) {
        synchronized (this) {
            if (holder == feature) {
                unlock();
            }
            if (yieldedFeature == feature) {
                yieldedFeature = null;
                yieldedUntil = 0;
            }
        }
    }

    private boolean recentlyContended(long now) {
        return lastContention != NO_CONTENTION &&
                now - lastContention < CONTENTION_MEMORY_MILLIS * 1_000_000L;
    }

    private void yieldLock(Object feature, long now) {
        unlock();
        yieldedFeature = feature;
        yieldedUntil = now + YIELD_COOLDOWN_MILLIS * 1_000_000L;
    }

    private boolean isLocked(long now) {
        return holder != null && now - lockedUntil < 0;
    }

    private void unlock() {
        lockedUntil = 0;
        holdStart = 0;
        holder = null;
        heldAction = null;
    }

    private static String ownerName(@Nullable Object feature) {
        if (feature == null) {
            return "unknown";
        }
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
            if (closed) {
                return;
            }
            closed = true;
            if (parent == null) {
                scope.remove();
            } else {
                scope.set(parent);
            }
        }
    }
}
