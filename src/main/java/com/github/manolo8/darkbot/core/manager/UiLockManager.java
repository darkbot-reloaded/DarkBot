package com.github.manolo8.darkbot.core.manager;

import eu.darkbot.api.API;
import org.jetbrains.annotations.Nullable;

/**
 * Serializes game-ui actions between features (modules, behaviours & tasks). The feature
 * taking an action holds the ui for a minimum time; later actions are skipped, never queued.
 * A feature holding the ui continuously is forced to yield to whoever is waiting.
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

    private static final long MAX_CONTINUOUS_HOLD_MILLIS = 30_000;
    private static final long YIELD_COOLDOWN_MILLIS = 30_000;
    private static final long CONTENTION_MEMORY_MILLIS = 10_000;

    private static final UiLockManager INSTANCE = new UiLockManager();

    private final ThreadLocal<Scope> scope = new ThreadLocal<>();

    private long lockedUntil;
    private long holdStart;
    private long yieldedUntil;
    private long lastContention = NO_CONTENTION;
    private @Nullable Object holder;
    private @Nullable Object yieldedFeature;

    public static UiLockManager getInstance() {
        return INSTANCE;
    }

    public static boolean tryAcquire(Action action) {
        return getInstance().acquire(action);
    }

    public static boolean tryAcquire(Action action, long holdMillis) {
        return getInstance().acquire(action, holdMillis);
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
        return acquire(action, action.getHoldMillis());
    }

    public boolean acquire(Action action, long holdMillis) {
        Scope current = scope.get();
        if (current == null || current.feature == null) {
            return true;
        }

        long now = System.nanoTime();
        long hold = Math.max(holdMillis, action.getHoldMillis()) * 1_000_000L;
        synchronized (this) {
            if (yieldedFeature != null && now - yieldedUntil >= 0) {
                yieldedFeature = null;
                yieldedUntil = 0;
            }
            if (yieldedFeature == current.feature) {
                return false;
            }

            if (isLocked(now)) {
                if (holder != current.feature) {
                    lastContention = now;
                    return false;
                }
                if (now - holdStart >= MAX_CONTINUOUS_HOLD_MILLIS * 1_000_000L && recentlyContended(now)) {
                    yieldLock(current.feature, now);
                    return false;
                }
            } else {
                holdStart = now;
            }

            holder = current.feature;
            lockedUntil = Math.max(lockedUntil, now + hold);
            return true;
        }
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
