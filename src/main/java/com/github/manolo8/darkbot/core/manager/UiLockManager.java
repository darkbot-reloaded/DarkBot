package com.github.manolo8.darkbot.core.manager;

import com.github.manolo8.darkbot.Main;
import com.github.manolo8.darkbot.extensions.features.FeatureDefinition;
import eu.darkbot.api.API;
import eu.darkbot.api.extensions.PluginInfo;
import org.jetbrains.annotations.Nullable;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Semaphore that serializes game-ui actions between features (modules, behaviours & tasks).
 *
 * <p>Bot-internal code is never affected: only actions performed while a feature is running
 * (inside a scope created by {@link #enterFeature(Object)}) take part in the lock. The first
 * action of a feature takes the lock for the {@link Action#getHoldMillis() hold time} of that
 * action, and any other feature trying to act during that window gets its action deferred
 * instead of dropped: it's re-executed as soon as the ui is free (see {@link #tick()}), so a
 * plugin that calls {@code setVisible}/{@code click} once and ignores the result still works.</p>
 *
 * <p>Deferred actions expire after {@link #pendingExpiryMillis}, and are deduplicated by
 * feature + target + action (+ coordinates or value), so a plugin retrying on every tick
 * doesn't queue hundreds of actions.</p>
 *
 * <p>A feature may keep acting while it owns the lock (each action renews it). If another
 * feature is kept waiting for more than {@link #MAX_CONTINUOUS_HOLD} ms, the owner is forced
 * to yield one turn so the waiting feature can act (no deadlock, no indefinite wait).</p>
 */
public class UiLockManager implements API.Singleton {

    public enum Action {
        /** Opening, closing or toggling any game window. */
        VISIBILITY(1000, true),
        /** Mouse clicks, including clicks inside a window. */
        CLICK(1000, false),
        /** Keyboard input: key binds, text & actions. */
        KEY(1000, true),
        /** Hovering / moving the mouse. */
        HOVER(1000, false);

        private final long holdMillis;
        private final boolean singlePending;

        Action(long holdMillis, boolean singlePending) {
            this.holdMillis = holdMillis;
            this.singlePending = singlePending;
        }

        public long getHoldMillis() {
            return holdMillis;
        }

        /** Whether only the latest deferred action of this kind should be kept per target. */
        public boolean isSinglePending() {
            return singlePending;
        }
    }

    private static final long MAX_CONTINUOUS_HOLD = 3000;
    private static final long BLOCK_LOG_INTERVAL = 1000;
    private static final long DEFAULT_PENDING_EXPIRY = 3000;

    private static UiLockManager INSTANCE;

    private final ThreadLocal<Scope> scope = new ThreadLocal<>();
    private final Map<Key, Pending> pending = new LinkedHashMap<>();

    // Overridable in tests, so time & logging are deterministic
    LongSupplier clock = System::currentTimeMillis;
    Consumer<String> logger = System.out::println;
    long pendingExpiryMillis = DEFAULT_PENDING_EXPIRY;

    private long lockedUntil;
    private long holdStart;
    private long lastBlockLog;
    private @Nullable Object holder;
    private @Nullable Action heldAction;

    public UiLockManager() {
        if (INSTANCE == null) INSTANCE = this;
    }

    public static UiLockManager getInstance() {
        if (INSTANCE == null) INSTANCE = new UiLockManager();
        return INSTANCE;
    }

    /**
     * Guard helper for ui entry points. Runs the operation right away if no other feature is
     * using the ui, or defers it until the ui is free (it's never silently dropped).
     *
     * @return whether the operation was executed right away
     */
    public static boolean run(Action action, Object target, long tag, Runnable operation) {
        UiLockManager lock = INSTANCE;
        if (lock == null) {
            operation.run();
            return true;
        }
        return lock.submit(action, target, tag, operation);
    }

    /** Packs two coordinates into a key tag. */
    public static long tag(int x, int y) {
        return ((long) x << 32) ^ (y & 0xFFFFFFFFL);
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

    public boolean submit(Action action, Object target, long tag, Runnable operation) {
        if (tryAcquire(action)) {
            dropSuperseded(getCurrentFeature(), target, action, tag);
            operation.run();
            return true;
        }

        Object feature = getCurrentFeature();
        if (feature == null) {
            // Bot internals can never be refused by tryAcquire, this is just a safety net
            operation.run();
            return true;
        }

        synchronized (this) {
            dropSuperseded(feature, target, action, tag);
            Key key = new Key(feature, target, action, tag);
            Pending entry = pending.get(key);
            if (entry == null) pending.put(key, entry = new Pending(key, action, feature, target, operation));
            entry.operation = operation;
            entry.submittedAt = clock.getAsLong(); // a retrying feature keeps its action alive
        }
        return false;
    }

    /**
     * Executes one deferred action if the ui is free. Must be called from the bot main loop.
     *
     * @return whether a deferred action was executed
     */
    public boolean tick() {
        Pending next;
        synchronized (this) {
            long now = clock.getAsLong();
            dropExpired(now);
            if (pending.isEmpty() || now < lockedUntil) return false;

            Map.Entry<Key, Pending> first = pending.entrySet().iterator().next();
            next = first.getValue();
            pending.remove(first.getKey());
        }

        try (Scope ignored = enterFeature(next.feature)) {
            if (!tryAcquire(next.action)) {
                synchronized (this) {
                    pending.put(next.key, next);
                }
                return false;
            }
            try {
                next.operation.run();
            } catch (Throwable t) {
                logger.accept("UiLock: deferred " + next.action + " from " + ownerName(next.feature) +
                        " failed: " + t);
            }
        }
        return true;
    }

    /**
     * @return whether another feature is currently using the game ui
     */
    public boolean isBusy() {
        synchronized (this) {
            if (clock.getAsLong() >= lockedUntil) return false;
            Scope current = scope.get();
            return current == null || current.feature != holder;
        }
    }

    public synchronized long getRemainingMillis() {
        return Math.max(0, lockedUntil - clock.getAsLong());
    }

    public @Nullable String getHolder() {
        return ownerName(holder);
    }

    public @Nullable Action getHeldAction() {
        return heldAction;
    }

    public int getPendingCount() {
        synchronized (this) {
            return pending.size();
        }
    }

    public boolean tryAcquire(Action action) {
        Scope current = scope.get();
        if (current == null) return true;

        long now = clock.getAsLong();
        Object blockedBy;
        long remaining;

        synchronized (this) {
            if (now < lockedUntil && current.feature != holder) {
                // Another feature owns the ui: defer this action
                if (now - lastBlockLog < BLOCK_LOG_INTERVAL) return false;
                lastBlockLog = now;
                blockedBy = holder;
                remaining = lockedUntil - now;
            } else {
                // Keep holdStart while the same feature renews its own hold, so a feature acting
                // non-stop is still forced to yield eventually. It only resets when the ui changes
                // hands, which is what keeps waiters from waiting forever.
                if (current.feature != holder) holdStart = now;
                if (now - holdStart >= MAX_CONTINUOUS_HOLD && hasPendingFromOther(current.feature)) {
                    // The owner has been hogging the ui, make it yield a turn so waiters can act
                    unlock();
                    return false;
                }
                holder = current.feature;
                heldAction = action;
                lockedUntil = now + action.getHoldMillis();
                return true;
            }
        }

        // Resolving names touches the feature registry, so it happens outside our lock
        logger.accept("UiLock: deferring " + action + " from " + ownerName(current.feature) +
                ", " + ownerName(blockedBy) + " is using the game ui (" + remaining + "ms left)");
        return false;
    }

    private void dropSuperseded(@Nullable Object feature, Object target, Action action, long tag) {
        if (feature == null || pending.isEmpty()) return;
        synchronized (this) {
            pending.values().removeIf(p -> p.feature == feature && p.target == target && p.action == action &&
                    (action.isSinglePending() || p.key.tag == tag));
        }
    }

    private void dropExpired(long now) {
        Iterator<Map.Entry<Key, Pending>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            Pending entry = it.next().getValue();
            if (now - entry.submittedAt > pendingExpiryMillis) it.remove();
        }
    }

    private boolean hasPendingFromOther(Object feature) {
        for (Pending entry : pending.values())
            if (entry.feature != feature) return true;
        return false;
    }

    private void unlock() {
        lockedUntil = 0;
        holdStart = 0;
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

    private static final class Key {
        private final Object feature;
        private final Object target;
        private final Action action;
        private final long tag;

        private Key(Object feature, Object target, Action action, long tag) {
            this.feature = feature;
            this.target = target;
            this.action = action;
            this.tag = tag;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Key)) return false;
            Key key = (Key) o;
            return feature == key.feature && target == key.target &&
                    action == key.action && tag == key.tag;
        }

        @Override
        public int hashCode() {
            int hash = System.identityHashCode(feature);
            hash = 31 * hash + System.identityHashCode(target);
            hash = 31 * hash + action.ordinal();
            return 31 * hash + Long.hashCode(tag);
        }
    }

    private static final class Pending {
        private final Key key;
        private final Action action;
        private final Object feature;
        private final Object target;
        private Runnable operation;
        private long submittedAt;

        private Pending(Key key, Action action, Object feature, Object target, Runnable operation) {
            this.key = key;
            this.action = action;
            this.feature = feature;
            this.target = target;
            this.operation = operation;
        }
    }
}
