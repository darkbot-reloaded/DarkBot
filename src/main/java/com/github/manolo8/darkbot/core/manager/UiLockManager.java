package com.github.manolo8.darkbot.core.manager;

import org.jetbrains.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Stops two features (modules & behaviours) from toggling the same game window at the same time:
 * the feature that starts a toggle keeps that window claimed while it animates, so a feature
 * ticking right after it can't immediately revert the change.
 *
 * <p>Claims are per target and never global, and nothing is queued: a refused toggle returns
 * false and the caller retries on a later tick, so game input is never replayed with stale
 * coordinates. Actions executed outside a feature scope (bot internals) are never refused.</p>
 */
public final class UiLockManager {

    private static final UiLockManager INSTANCE = new UiLockManager();
    private static final int MAX_CLAIMS = 64;

    private final ThreadLocal<Object> currentFeature = new ThreadLocal<>();
    private final Map<Object, Claim> claims = new IdentityHashMap<>();

    private UiLockManager() {}

    public static UiLockManager getInstance() {
        return INSTANCE;
    }

    /**
     * Claims {@code target} for the feature running in this thread.
     *
     * @return false if another feature is still using that target, the caller should skip its
     * action and retry on a later tick
     */
    public static boolean tryClaim(Object target, long holdMillis) {
        return INSTANCE.claim(target, holdMillis);
    }

    private boolean claim(Object target, long holdMillis) {
        Object feature = currentFeature.get();
        if (feature == null) return true;

        long now = System.currentTimeMillis();
        synchronized (claims) {
            Claim claim = claims.get(target);
            if (claim == null) {
                if (claims.size() >= MAX_CLAIMS) dropExpired(now);
                claim = new Claim();
                claims.put(target, claim);
            } else if (claim.until > now && claim.owner != feature) {
                return false;
            }
            claim.owner = feature;
            claim.until = now + holdMillis;
            return true;
        }
    }

    /**
     * Marks the start of a feature (module or behaviour) execution, so ui actions performed in
     * this thread are attributed to it. Always close the scope.
     */
    public Scope enterFeature(Object feature) {
        Scope scope = new Scope(currentFeature.get());
        currentFeature.set(feature);
        return scope;
    }

    private void dropExpired(long now) {
        claims.values().removeIf(claim -> claim.until <= now);
    }

    public final class Scope implements AutoCloseable {
        private final @Nullable Object previous;
        private boolean closed;

        private Scope(@Nullable Object previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (previous == null) currentFeature.remove();
            else currentFeature.set(previous);
        }
    }

    private static final class Claim {
        private Object owner;
        private long until;
    }
}
