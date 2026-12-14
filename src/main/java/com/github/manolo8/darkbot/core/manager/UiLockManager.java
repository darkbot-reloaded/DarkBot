package com.github.manolo8.darkbot.core.manager;

import eu.darkbot.api.API;
import org.jetbrains.annotations.Nullable;

/**
 * Serializes game-ui actions between modules, behaviours and their deferred actions. The feature
 * taking an action holds the ui for a minimum time; later actions are skipped, never queued.
 * A feature holding the ui continuously is forced to yield to whoever is waiting.
 */
public class UiLockManager implements API.Singleton {

    public enum Action {
        VISIBILITY(1000),
        MOVE(500),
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
    private @Nullable Scope activeOperation;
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

    public synchronized @Nullable Object getHolder() {
        return isLocked(System.nanoTime()) ? holder : null;
    }

    public boolean execute(Action action, Runnable operation) {
        Scope current = scope.get();
        if (current == null || current.feature == null) {
            operation.run();
            return true;
        }

        Scope previous;
        synchronized (this) {
            if (!acquire(action)) return false;
            previous = activeOperation;
            activeOperation = current;
        }
        try {
            operation.run();
            return true;
        } finally {
            synchronized (this) {
                activeOperation = previous;
            }
        }
    }

    public boolean acquire(Action action) {
        return acquire(action, action.getHoldMillis());
    }

    public boolean acquire(Action action, long holdMillis) {
        Scope current = scope.get();
        if (current == null || current.feature == null) {
            return true;
        }

        long hold = Math.max(holdMillis, action.getHoldMillis()) * 1_000_000L;
        synchronized (this) {
            // A drag must finish even if the hold expires between mouseDown and mouseUp.
            if (activeOperation != null) return activeOperation == current;
            long now = System.nanoTime();
            if (yieldedFeature != null && now - yieldedUntil >= 0) {
                yieldedFeature = null;
                yieldedUntil = 0;
            }
            if (yieldedFeature == current.feature) {
                return false;
            }

            boolean locked = isLocked(now);
            if (locked && holder != current.feature) {
                lastContention = now;
                return false;
            }

            // The same feature may run first on every tick, just after its hold expires.
            if (holder != current.feature || (!locked && !recentlyContended(now))) {
                holdStart = now;
                lastContention = NO_CONTENTION;
            } else if (recentlyContended(now) && now - holdStart >= MAX_CONTINUOUS_HOLD_MILLIS * 1_000_000L) {
                // Preserve the remaining animation time before another feature can act.
                yieldedFeature = current.feature;
                yieldedUntil = now + YIELD_COOLDOWN_MILLIS * 1_000_000L;
                return false;
            }

            holder = current.feature;
            lockedUntil = locked ? Math.max(lockedUntil, now + hold) : now + hold;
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

    private boolean isLocked(long now) {
        return activeOperation != null || (holder != null && now - lockedUntil < 0);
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
