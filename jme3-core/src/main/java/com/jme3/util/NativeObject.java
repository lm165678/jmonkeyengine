/*
 * Copyright (c) 2009-2021 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.util;

import java.lang.ref.WeakReference;
import java.nio.Buffer;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Describes a native object. An encapsulation of a certain object 
 * on the native side of the graphics or audio library.
 * 
 * This class is used to track when OpenGL and OpenAL native objects are 
 * collected by the garbage collector, and then invoke the proper destructor
 * on the OpenGL library to delete it from memory.
 */
public abstract class NativeObject implements Cloneable {

    public static final int INVALID_ID = -1;
    
    protected static final int OBJTYPE_VERTEXBUFFER = 1,
                               OBJTYPE_TEXTURE      = 2,
                               OBJTYPE_FRAMEBUFFER  = 3,
                               OBJTYPE_SHADER       = 4,
                               OBJTYPE_SHADERSOURCE = 5,
                               OBJTYPE_AUDIOBUFFER  = 6,
                               OBJTYPE_AUDIOSTREAM  = 7,
                               OBJTYPE_FILTER       = 8,
                               OBJTYPE_BO           = 9,
                               OBJTYPE_FENCE = 10;
    
    /**
     * The object manager to which this NativeObject is registered to.
     */
    protected NativeObjectManager objectManager = null;
    
    /**
     * The ID of the object, usually depends on its type.
     * Typically returned from calls like glGenTextures, glGenBuffers, etc.
     */
    protected int id = INVALID_ID;

    /**
     * A reference to a "handle". By hard referencing a certain object, it's
     * possible to find when a certain GLObject is no longer used, and to delete
     * its instance from the graphics library.
     */
    protected Object handleRef = null;

    /**
     * True if the data represented by this GLObject has been changed
     * and needs to be updated before used.
     */
    protected boolean updateNeeded = true;

    private WeakReference<NativeObject> weakRef;
    private volatile CopyOnWriteArrayList<WeakReference<Consumer<NativeObject>>> disposeListeners;
    private volatile CopyOnWriteArrayList<WeakReference<Consumer<NativeObject>>> updateListeners;

    /**
     * Creates a new GLObject. Should be
     * called by the subclasses.
     */
    public NativeObject(){
        this.handleRef = new Object();
    }

    /**
     * Protected constructor that doesn't allocate handle ref.
     * This is used in subclasses for the createDestructableClone().
     *
     * @param id the desired ID
     */
    protected NativeObject(int id){
        this.id = id;
    }

    void setNativeObjectManager(NativeObjectManager objectManager) {
        this.objectManager = objectManager;
    }
    
    /**
     * Sets the ID of the NativeObject. This method is used in Renderer and must
     * not be called by the user.
     * 
     * @param id The ID to set
     */
    public void setId(int id){
        if (this.id != INVALID_ID) {
            throw new IllegalStateException("ID has already been set for this GL object.");
        }
        this.id = id;
    }

    /**
     * @return The ID of the object. Should not be used by user code in most
     * cases.
     */
    public int getId(){
        return id;
    }
    
    /**
     * Internal use only. Indicates that the object has changed
     * and its state needs to be updated.
     */
    public void setUpdateNeeded(){
        updateNeeded = true;
        notifyUpdateListeners();
    }

    /**
     * Invalidates prepared users for a CPU-only binding change without requesting
     * a storage upload. Subclasses call this after changing binding metadata;
     * ordinary storage changes still use {@link #setUpdateNeeded()}.
     */
    protected final void notifyUpdateListeners() {
        CopyOnWriteArrayList<WeakReference<Consumer<NativeObject>>> listeners = updateListeners;
        if (listeners == null) {
            return;
        }
        Throwable failure = null;
        for (WeakReference<Consumer<NativeObject>> reference : listeners) {
            Consumer<NativeObject> listener = reference.get();
            if (listener == null) {
                listeners.remove(reference);
                continue;
            }
            try {
                listener.accept(this);
            } catch (RuntimeException | Error problem) {
                if (failure == null) {
                    failure = problem;
                } else if (failure != problem) {
                    failure.addSuppressed(problem);
                }
            }
        }
        if (failure instanceof RuntimeException) {
            throw (RuntimeException) failure;
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
    }

    /**
     * Observes invalidation requests, allowing prepared resource users to mark
     * their dependencies dirty when a source changes. Every call to
     * {@link #setUpdateNeeded()} notifies observers, even if an upload is already
     * pending. Clearing the upload flag does not notify them. No observers are
     * installed by default; this API neither uploads nor retains GPU resources.
     * Subclasses may also notify CPU-only binding changes without changing the
     * upload flag, such as a VertexBuffer's stride or attribute normalization.
     *
     * <p>The callback runs synchronously on the mutating thread. It must only
     * invalidate prepared state or enqueue work; it must not upload, wait for the
     * GPU, or recursively modify the source. It is an invalidation signal, not a
     * completed mutation snapshot: subclasses may finish updating their revision
     * or storage after this callback. Inspect the source later on its owner thread.
     * Existing source mutation/thread restrictions remain in effect.</p>
     *
     * <p>Observers are weakly referenced; keep a strong reference while subscribed.
     * Subscribe on the source's owner thread before preparing dependent state.
     * Registration does not notify an already dirty source. Clones do not inherit
     * observers. Removal cannot cancel callbacks already in progress. Callbacks
     * should not throw; if one does, the object remains dirty and all observers
     * are attempted before the failure is rethrown. Storage destruction requires
     * a separate {@link #addDisposeListener(Consumer) disposal subscription}.</p>
     *
     * <pre>{@code
     * // 第一步：持有监听器；修改发生时仅使缓存失效，不在回调里调用图形 API。
     * AtomicBoolean stale = new AtomicBoolean(true);
     * Consumer<NativeObject> invalidated = source -> stale.set(true);
     * image.addUpdateListener(invalidated);
     * // 第二步：仍按原有更新约定修改资源；直接写 CPU 像素后标记更新。
     * image.setUpdateNeeded();
     * // 第三步：所属渲染线程处理失效，保留尚被 GPU 使用的旧存储。
     * if (stale.getAndSet(false)) {
     *     refreshPreparedResource(image);
     * }
     * // 第四步：缓存退出时取消监听；普通上传与资源管理方式不变。
     * image.removeUpdateListener(invalidated);
     * }</pre>
     *
     * @param listener weakly held callback, not null; duplicate identities are ignored
     */
    public synchronized void addUpdateListener(Consumer<NativeObject> listener) {
        Objects.requireNonNull(listener, "listener");
        if (updateListeners == null) {
            updateListeners = new CopyOnWriteArrayList<>();
        }
        updateListeners.removeIf(reference -> reference.get() == null);
        for (WeakReference<Consumer<NativeObject>> reference : updateListeners) {
            if (reference.get() == listener) {
                return;
            }
        }
        updateListeners.add(new WeakReference<>(listener));
    }

    /**
     * Stops future invalidation notifications for this observer identity.
     * Already running callbacks may finish; the source's upload state is unchanged.
     *
     * @param listener previously registered callback, not null
     * @see #addUpdateListener(Consumer)
     */
    public synchronized void removeUpdateListener(Consumer<NativeObject> listener) {
        Objects.requireNonNull(listener, "listener");
        if (updateListeners != null) {
            updateListeners.removeIf(reference -> reference.get() == null || reference.get() == listener);
        }
    }

    /**
     * Internal use only. Indicates that the state changes were applied.
     */
    public void clearUpdateNeeded(){
        updateNeeded = false;
    }

    /**
     * Internal use only. Check if {@link #setUpdateNeeded()} was called before.
     *
     * @return true if an update is needed, otherwise false
     */
    public boolean isUpdateNeeded(){
        return updateNeeded;
    }

    @Override
    public String toString(){
        return "Native" + getClass().getSimpleName() + " " + id;
    }

    /**
     * This should create a deep clone. For a shallow clone, use
     * createDestructableClone().
     */
    @Override
    protected NativeObject clone() {
        try {
            NativeObject obj = (NativeObject) super.clone();
            obj.handleRef = new Object();
            obj.objectManager = null;
            obj.id = INVALID_ID;
            obj.updateNeeded = true;
            obj.weakRef = null;
            obj.disposeListeners = null;
            obj.updateListeners = null;
            return obj;
        } catch (CloneNotSupportedException ex) {
            throw new AssertionError();
        }
    }

    /**
     * Deletes any associated native {@link Buffer buffers}.
     * This is necessary because it is unlikely that native buffers
     * will be garbage collected naturally (due to how GC works), therefore
     * the collection must be handled manually.
     * 
     * Only implementations that manage native buffers need to override
     * this method. Note that the behavior that occurs when a 
     * deleted native buffer is used is not defined, therefore this
     * method is protected
     */
    protected void deleteNativeBuffers() {
    }
    
    /**
     * Package-private version of {@link #deleteNativeBuffers() }, to be used
     * from the {@link NativeObjectManager}.
     */
    void deleteNativeBuffersInternal() {
        deleteNativeBuffers();
    }
    
    /**
     * Called when the GL context is restarted to reset all IDs. Prevents
     * "white textures" on display restart.
     */
    public abstract void resetObject();

    /**
     * Deletes the GL object from the GPU when it is no longer used. Called
     * automatically by the GL object manager.
     * 
     * @param rendererObject The renderer to be used to delete the object
     */
    public abstract void deleteObject(Object rendererObject);
    
    /**
     * Creates a shallow clone of this GL Object. The deleteObject method
     * should be functional for this object.
     *
     * @return a new instance
     */
    public abstract NativeObject createDestructableClone();
    
    /**
     * Returns a unique ID for this NativeObject. No other NativeObject shall
     * have the same ID.
     * 
     * @return unique ID for this NativeObject.
     */
    public abstract long getUniqueId();
    
    /**
     * Reclaims native resources used by this NativeObject.
     * It should be safe to call this method or even use the object
     * after it has been reclaimed, unless {@link NativeObjectManager#UNSAFE} is
     * set to true, in that case native buffers are also reclaimed which may
     * introduce instability.
     * Registered disposal observers are notified even when this source has no
     * native ID, allowing queued renderers to retire their independent versions.
     */
    public void dispose() {
        Throwable failure = null;
        try {
            if (objectManager != null) {
                objectManager.enqueueUnusedObject(this);
            }
        } catch (RuntimeException | Error problem) {
            failure = problem;
        }
        CopyOnWriteArrayList<WeakReference<Consumer<NativeObject>>> listeners = disposeListeners;
        if (listeners != null) {
            for (WeakReference<Consumer<NativeObject>> reference : listeners) {
                Consumer<NativeObject> listener = reference.get();
                if (listener == null) {
                    listeners.remove(reference);
                    continue;
                }
                try {
                    listener.accept(this);
                } catch (RuntimeException | Error problem) {
                    if (failure == null) {
                        failure = problem;
                    } else if (failure != problem) {
                        failure.addSuppressed(problem);
                    }
                }
            }
        }
        if (failure instanceof RuntimeException) {
            throw (RuntimeException) failure;
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
    }

    /**
     * Observes explicit disposal, including objects without a native ID. The
     * observer runs on the thread calling {@link #dispose()}, after the ordinary
     * manager has been notified. It must queue owner-thread work instead of
     * issuing graphics/audio calls. All observers are attempted before any
     * callback failure is rethrown. No observers are installed by default.
     * Existing native-manager thread restrictions still apply; observation does
     * not make an uploaded object's manager safe for concurrent disposal.
     *
     * <p>Observers are weakly referenced; keep a strong reference while subscribed.
     * Register before publishing the object to a disposing thread. Removing an
     * observer does not cancel a callback already in progress. Clones do not inherit
     * observers. Disposal still permits subsequent reuse of the source object.</p>
     *
     * <pre>{@code
     * // 第一步：持有监听器，并把释放请求放入所属线程的队列。
     * ConcurrentLinkedQueue<NativeObject> pending = new ConcurrentLinkedQueue<>();
     * Consumer<NativeObject> listener = pending::offer;
     * source.addDisposeListener(listener);
     * // 第二步：dispose 仍按原有方式通知 native manager，同时通知独立镜像的所有者。
     * source.dispose();
     * // 第三步：所属线程处理队列；命令和 GPU 尚在使用的镜像必须延迟销毁。
     * for (NativeObject disposed; (disposed = pending.poll()) != null;) {
     *     retireOwnedVersions(disposed);
     * }
     * // 第四步：停止跟踪时撤销监听；普通原生资源管理不受影响。
     * source.removeDisposeListener(listener);
     * }</pre>
     *
     * @param listener callback to retain weakly, not null; duplicate identities are ignored
     */
    public synchronized void addDisposeListener(Consumer<NativeObject> listener) {
        Objects.requireNonNull(listener, "listener");
        if (disposeListeners == null) {
            disposeListeners = new CopyOnWriteArrayList<>();
        }
        disposeListeners.removeIf(reference -> reference.get() == null);
        for (WeakReference<Consumer<NativeObject>> reference : disposeListeners) {
            if (reference.get() == listener) {
                return;
            }
        }
        disposeListeners.add(new WeakReference<>(listener));
    }

    /**
     * Stops future disposal notifications for this observer identity. An already
     * running callback may finish; ordinary native-manager ownership is unchanged.
     *
     * @param listener previously registered observer, not null
     * @see #addDisposeListener(Consumer)
     */
    public synchronized void removeDisposeListener(Consumer<NativeObject> listener) {
        Objects.requireNonNull(listener, "listener");
        if (disposeListeners != null) {
            disposeListeners.removeIf(reference -> reference.get() == null || reference.get() == listener);
        }
    }

    /**
     * Acquire a weak reference to this NativeObject.
     *
     * @param <T> the type
     * @return a weak reference (possibly a pre-existing one)
     */
    @SuppressWarnings("unchecked")
    public <T> WeakReference<T> getWeakRef() {
        if (weakRef == null) {
            weakRef = new WeakReference<>(this);
        }
        return (WeakReference<T>) weakRef;
    }
}
