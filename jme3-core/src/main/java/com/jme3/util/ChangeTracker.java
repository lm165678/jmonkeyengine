/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.util;

import java.util.Arrays;
import java.util.Objects;

/**
 * Owner-thread invalidation notifications for mutable render inputs.
 * This is not a GPU fence, a value snapshot or a synchronization primitive.
 * Sources allocate a tracker lazily; cloning a source must not copy subscriptions.
 * Listeners should only mark dependent records dirty, never render or mutate the
 * source. Remove them when the dependent cache is disposed. Mutations of aliased
 * arrays/vectors must be published through the source setter or explicit update
 * notification; caches do not poll these values.
 *
 * <pre>{@code
 * // 第一步：在源对象所属线程订阅；通知只标记失效，不提交绘制。
 * ChangeTracker changes = parameter.getChangeTracker();
 * Runnable invalidate = () -> cache.markDirty();
 * changes.addListener(invalidate);
 * long version = changes.getRevision();
 * // 第二步：普通 setter 自动通知；直接修改可变值后也可以显式通知。
 * parameter.setValue(0.5f);
 * boolean changed = changes.getRevision() != version;
 * // 第三步：销毁缓存时解除订阅；克隆对象使用独立的 tracker。
 * changes.removeListener(invalidate);
 * }</pre>
 */
public final class ChangeTracker {
    private static final Runnable[] EMPTY = new Runnable[0];
    // Most parameter sources have one subscriber, including scoped replacements.
    private Runnable firstListener;
    private Runnable[] listeners = EMPTY;
    private long revision;
    private boolean notificationPending;

    /** Returns the generation of this source; compare only on its owning thread. */
    public long getRevision() {
        return revision;
    }

    /** Registers once per listener identity. No immediate callback is made. */
    public void addListener(Runnable listener) {
        Objects.requireNonNull(listener, "listener");
        if (firstListener == null) {
            firstListener = listener;
            return;
        }
        if (firstListener == listener) {
            return;
        }
        for (Runnable current : listeners) {
            if (current == listener) {
                return;
            }
        }
        Runnable[] next = Arrays.copyOf(listeners, listeners.length + 1);
        next[listeners.length] = listener;
        listeners = next;
    }

    /** Removes this identity; repeated removal is harmless. */
    public void removeListener(Runnable listener) {
        if (listener == firstListener) {
            if (listeners.length == 0) {
                firstListener = null;
            } else {
                firstListener = listeners[0];
                listeners = listeners.length == 1 ? EMPTY : Arrays.copyOfRange(listeners, 1, listeners.length);
            }
            return;
        }
        for (int i = 0; i < listeners.length; i++) {
            if (listeners[i] == listener) {
                Runnable[] next = listeners.length == 1 ? EMPTY : new Runnable[listeners.length - 1];
                System.arraycopy(listeners, 0, next, 0, i);
                System.arraycopy(listeners, i + 1, next, i, next.length - i);
                listeners = next;
                return;
            }
        }
    }

    /** Invalidates prepared values. Calls every listener even if one fails. */
    public void invalidate() {
        revision++;
        dispatch();
    }

    /**
     * Advances the revision on every edit but publishes one callback until
     * acknowledge() is called on the owner thread. Consumers must also compare
     * revisions, including after a failed validation or a late subscription.
     * <pre>{@code
     * // 第一步：订阅只标记 dirty；多个 setter 合并为一次通知。
     * ChangeTracker changes = new ChangeTracker();
     * java.util.concurrent.atomic.AtomicBoolean dirty = new java.util.concurrent.atomic.AtomicBoolean();
     * changes.addListener(() -> dirty.set(true));
     * changes.invalidateCoalesced();
     * changes.invalidateCoalesced();
     * // 第二步：消费当前版本后重新允许通知；同帧后续编辑不能被吞掉。
     * long consumed = changes.getRevision();
     * changes.acknowledge();
     * changes.invalidateCoalesced();
     * boolean changedAgain = consumed != changes.getRevision();
     * }</pre>
     */
    public void invalidateCoalesced() {
        revision++;
        if (!notificationPending) {
            notificationPending = true;
            dispatch();
        }
    }

    /** Allows the next coalesced edit to publish; does not reset the revision. */
    public void acknowledge() {
        notificationPending = false;
    }

    private void dispatch() {
        Runnable first = firstListener;
        Runnable[] remaining = listeners;
        // The usual single-owner binding needs no exception aggregation. Keep
        // the listener snapshot semantics when a callback changes subscriptions.
        if (remaining.length == 0) {
            if (first != null) {
                first.run();
            }
            return;
        }
        RuntimeException failure = first == null ? null : invoke(first, null);
        for (Runnable listener : remaining) {
            failure = invoke(listener, failure);
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static RuntimeException invoke(Runnable listener, RuntimeException failure) {
        try {
            listener.run();
        } catch (RuntimeException error) {
            if (failure == null) {
                return error;
            }
            if (failure != error) {
                failure.addSuppressed(error);
            }
        }
        return failure;
    }
}
