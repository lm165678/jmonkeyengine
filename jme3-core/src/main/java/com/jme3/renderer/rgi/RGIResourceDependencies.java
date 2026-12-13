/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.rgi;

import com.jme3.util.NativeObject;
import com.jme3.util.ChangeTracker;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Invalidation generation for a prepared record's native-object dependencies.
 * Subscribed sources notify changes instead of requiring a per-draw walk over
 * all sources. This tracks CPU preparation validity only: it neither retains
 * native handles for GPU execution nor supplies a complete draw-command cache.
 * Ordinary Material rendering is not changed by constructing this helper.
 *
 * <p>Register, prepare, inspect and close on the constructing thread. Mutation
 * callbacks may increment the generation on another thread, but this does not
 * make source storage safe for concurrent reading or mutation. Source ownership
 * and publication rules still apply. Capture the generation BEFORE preparation
 * and publish the result only if that generation remains current afterwards.
 * A callback indicates invalidation, not that a subclass finished its setter.</p>
 *
 * <p>Updates and explicit disposal invalidate the record, including repeated
 * updates while an upload is pending. Clearing an upload flag does not make an
 * old generation current. Subscribe only to sources relevant to this record;
 * keep independently changing data in separate dependency groups. Changes to
 * non-NativeObject state, such as a material's parameter selection or sampler,
 * require {@link #invalidate()}. Untracked custom mutations need the caller's
 * conservative fallback. Closing unsubscribes and drops CPU source references;
 * in-flight GPU resources still need their own retirement protocol.</p>
 *
 * <pre>{@code
 * // 第一步：在所属线程为准备记录建立依赖；普通 Material 不会因此自动启用缓存。
 * RGIResourceDependencies dependencies = new RGIResourceDependencies();
 * dependencies.add(image);
 * dependencies.add(vertexBuffer);
 * // 第二步：先取得版本，再创建准备结果；期间发生失效时不能发布旧结果。
 * long preparedVersion = dependencies.version();
 * prepareResourceBindings();
 * if (!dependencies.isCurrent(preparedVersion)) {
 *     discardPreparedBindings();
 * }
 * // 第三步：后续只检查这个记录的版本；资源修改通过已有更新 API 通知。
 * image.setUpdateNeeded();
 * boolean rebuild = !dependencies.isCurrent(preparedVersion);
 * // 非 NativeObject 依赖变化时调用 dependencies.invalidate()。
 * // 第四步：缓存退出时取消监听；GPU 仍使用的原生资源另行等待完成后回收。
 * dependencies.close();
 * }</pre>
 *
 * @see NativeObject#addUpdateListener(Consumer)
 * @see RGIResourceRetention
 */
public final class RGIResourceDependencies implements AutoCloseable {
    private final Thread owner = Thread.currentThread();
    private final IdentityHashMap<NativeObject, Boolean> sources = new IdentityHashMap<>();
    private final IdentityHashMap<ChangeTracker, Boolean> inputs = new IdentityHashMap<>();
    private final AtomicLong generation = new AtomicLong();
    private final Consumer<NativeObject> invalidated = source -> generation.incrementAndGet();
    private final Runnable inputInvalidated = () -> generation.incrementAndGet();
    private boolean closed;

    /** Subscribes once per source identity and invalidates the previous generation. */
    public void add(NativeObject source) {
        checkOpen();
        Objects.requireNonNull(source, "source");
        if (sources.containsKey(source)) {
            return;
        }
        source.addUpdateListener(invalidated);
        try {
            source.addDisposeListener(invalidated);
            sources.put(source, Boolean.TRUE);
        } catch (RuntimeException | Error failure) {
            source.removeUpdateListener(invalidated);
            source.removeDisposeListener(invalidated);
            throw failure;
        }
        generation.incrementAndGet();
    }

    /**
     * Subscribes to owner-thread parameter/sampler setters. Mutable alias edits
     * require explicit notification; arbitrary vector/array writes are not tracked.
     * <pre>{@code
     * // 第一步：把稳定参数与纹理设置加入记录的依赖组。
     * dependencies.addInput(parameter.getChangeTracker());
     * dependencies.addInput(texture.getChangeTracker());
     * long version = dependencies.version();
     * // 第二步：setter 会使组版本失效；GPU 资源生命周期仍单独管理。
     * parameter.setValue(0.5f);
     * boolean rebuild = !dependencies.isCurrent(version);
     * // 第三步：关闭依赖组会取消所有订阅。
     * dependencies.close();
     * }</pre>
     * @param source change tracker belonging to an input on this thread
     */
    public void addInput(ChangeTracker source) {
        checkOpen();
        Objects.requireNonNull(source, "source");
        if (inputs.containsKey(source)) {
            return;
        }
        source.addListener(inputInvalidated);
        inputs.put(source, Boolean.TRUE);
        generation.incrementAndGet();
    }

    /** Removes a dependency, invalidating any record prepared with the previous set. */
    public void remove(NativeObject source) {
        checkOpen();
        Objects.requireNonNull(source, "source");
        if (sources.remove(source) == null) {
            return;
        }
        source.removeUpdateListener(invalidated);
        source.removeDisposeListener(invalidated);
        generation.incrementAndGet();
    }

    /** Marks a non-native dependency change; does not execute rendering work. */
    public void invalidate() {
        checkOpen();
        generation.incrementAndGet();
    }

    /** @return current invalidation generation, meaningful only for this open group */
    public long version() {
        checkOpen();
        return generation.get();
    }

    /** @return whether the group is open and no dependency invalidation followed the captured generation */
    public boolean isCurrent(long preparedVersion) {
        checkOwner();
        return !closed && generation.get() == preparedVersion;
    }

    /** Unsubscribes on the owner thread; repeated close is harmless. */
    @Override
    public void close() {
        checkOwner();
        if (closed) {
            return;
        }
        closed = true;
        generation.incrementAndGet();
        for (NativeObject source : sources.keySet()) {
            source.removeUpdateListener(invalidated);
            source.removeDisposeListener(invalidated);
        }
        sources.clear();
        for (ChangeTracker source : inputs.keySet()) {
            source.removeListener(inputInvalidated);
        }
        inputs.clear();
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("Prepared dependencies belong to their constructing thread");
        }
    }

    private void checkOpen() {
        checkOwner();
        if (closed) {
            throw new IllegalStateException("Prepared dependencies are closed");
        }
    }
}
