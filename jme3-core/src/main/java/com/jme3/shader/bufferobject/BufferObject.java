/*
 * Copyright (c) 2009-2024 jMonkeyEngine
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
package com.jme3.shader.bufferobject;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import com.jme3.export.InputCapsule;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.export.OutputCapsule;
import com.jme3.export.Savable;
import com.jme3.renderer.Renderer;
import com.jme3.util.ByteBufferUtils;
import com.jme3.util.BufferUtils;
import com.jme3.util.NativeObject;

/**
 * A generic memory buffer that can be divided in logical regions
 * 
 * @author Riccardo Balbo
 */
public class BufferObject extends NativeObject implements Savable {
    /**
     * Hint to suggest the renderer how to access this buffer
     */
    public static enum AccessHint {
        /**
         * The data store contents will be modified once and used many times.
         */
        Static,
        /**
         * The data store contents will be modified once and used at most a few
         * times.
         */
        Stream,
        /**
         * The data store contents will be modified repeatedly and used many
         * times.
         */
        Dynamic,
        /**
         * Used only by the cpu.
         */
        CpuOnly
    }

    /**
     * Hint to suggest the renderer how the data should be used
     */
    public static enum NatureHint {
        /**
         * The data store contents are modified by the application, and used as
         * the source for GL drawing and image specification commands.
         */
        Draw,
        /**
         * The data store contents are modified by reading data from the GL, and
         * used to return that data when queried by the application.
         */
        Read,
        /**
         * The data store contents are modified by reading data from the GL, and
         * used as the source for GL drawing and image specification commands.
         */
        Copy
    }

    private AccessHint accessHint = AccessHint.Dynamic;
    private NatureHint natureHint = NatureHint.Draw;

    private transient int binding = -1;
    protected transient DirtyRegionsIterator dirtyRegionsIterator;

    protected ByteBuffer data = null;
    protected ArrayList<BufferRegion> regions = new ArrayList<BufferRegion>();
    private String name;
    private transient long dataRevision;

    /**
     * Returns the revision of CPU storage replacements and update notifications,
     * independent of the dirty flag consumed by a renderer. This value is not serialized and does not
     * describe GPU writes. Compare it only together with this object's identity.
     * CPU writes must still mark the affected regions and call setUpdateNeeded.
     * Capture and mutation require exclusive access to this buffer.
     *
     * <pre>{@code
     * // 第一步：记录当前 CPU 版本；不以 isUpdateNeeded 判断是否产生新数据。
     * long previous = buffer.getDataRevision();
     * // 第二步：修改 CPU 内容，通知整个缓冲需要更新。
     * buffer.getData().putFloat(0, 0.5f);
     * buffer.setUpdateNeeded();
     * // 第三步：录制器据版本变化准备独立上传数据；清 dirty 不会回退版本。
     * boolean changed = previous != buffer.getDataRevision();
     * // GPU 写入的存储使用后端资源版本与完成信号，不能靠本计数判断。
     * }</pre>
     * @return the CPU storage/update-notification revision
     */
    public long getDataRevision() {
        return dataRevision;
    }

    public BufferObject() {
        super();
    }

  
    protected BufferObject(int id) {
        super(id);
    }

  
    /**
     * Internal use only. Indicates that the object has changed and its state
     * needs to be updated. Mark all the regions as dirty.
     */
    public final void setUpdateNeeded() {
        setUpdateNeeded(true);
    }

    /**
     * Indicates that the object has changed and its state needs to be updated.
     * 
     * @param dirtyAll
     *            mark all regions for update
     */
    public void setUpdateNeeded(boolean dirtyAll) {
        dataRevision++;
        if (dirtyAll) {
            markAllRegionsDirty();
        }
        updateNeeded = true;
    }


    /**
     * Get binding point
     * 
     * @return the binding point
     */
    public int getBinding() {
        return binding;
    }


    /**
     * Initialize an empty buffer object of the given length. Replacing storage
     * advances its CPU revision; call setUpdateNeeded to request a renderer upload.
     * A failed allocation leaves the old storage available.
     * 
     * @param length expected length of the buffer object
     */
    public void initializeEmpty(int length) {
        ByteBuffer replacement = BufferUtils.createByteBuffer(length);
        try {
            if (data != null) {
                BufferUtils.destroyDirectBuffer(data);
            }
        } catch (RuntimeException | Error failure) {
            discardReplacement(replacement, failure);
            throw failure;
        }
        data = replacement;
        dataRevision++;
    }


    /**
     * Transfer remaining bytes of passed buffer to the internal buffer of this buffer object.
     * Replacing storage advances its CPU revision; call setUpdateNeeded to request
     * a renderer upload. The input position is consumed, except for a self-alias.
     * 
     * @param data ByteBuffer containing the data to pass
     */
    public void setData(ByteBuffer data) {
        if (data == null) {
            if (this.data != null) {
                BufferUtils.destroyDirectBuffer(this.data);
                this.data = null;
                dataRevision++;
            }
            return;
        }
        ByteBuffer source = data == this.data ? ByteBufferUtils.duplicate(data) : data;
        ByteBuffer oldData = this.data;

        ByteBuffer replacement = BufferUtils.createByteBuffer(source.remaining()).order(source.order());
        try {
            replacement.put(source);
            if (oldData != null) {
                BufferUtils.destroyDirectBuffer(oldData);
            }
        } catch (RuntimeException | Error failure) {
            discardReplacement(replacement, failure);
            throw failure;
        }
        this.data = replacement;
        dataRevision++;
    }

    private static void discardReplacement(ByteBuffer replacement, Throwable failure) {
        try {
            BufferUtils.destroyDirectBuffer(replacement);
        } catch (RuntimeException | Error cleanup) {
            if (cleanup != failure) {
                failure.addSuppressed(cleanup);
            }
        }
    }

    /**
     * Returns the byte length required by the current data limit and region layout,
     * without allocating storage, rewinding data, or changing the update revision.
     * This is a producer-thread sizing query, not a capacity or GPU-content query.
     * The layout must remain exclusively owned until the subsequent data read.
     *
     * <pre>{@code
     * // 第一步：在生产线程检查完整 CPU 数据的大小，不触发延迟分配。
     * int bytes = buffer.getDataSize();
     * // 第二步：先验证预算，再准备并读取数据；getData 保留其 rewind 语义。
     * if (bytes > maximumUploadBytes) {
     *     throw new IllegalArgumentException("Upload budget exceeded");
     * }
     * ByteBuffer contents = buffer.getData();
     * }</pre>
     * @return the required byte length, including any not-yet-allocated regions
     */
    public int getDataSize() {
        long length = data == null ? 0 : data.limit();
        if (!regions.isEmpty()) {
            length = Math.max(length, (long) regions.get(regions.size() - 1).getEnd() + 1);
        }
        if (length > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Buffer layout exceeds the Java buffer size limit");
        }
        return (int) length;
    }

    /**
     * Rewind and return buffer data, preparing storage for the region layout if
     * necessary. Growth preserves all existing bytes from zero to the old limit
     * and advances the CPU revision. An ordinary rewind does not change it.
     * 
     * @return
     */
    public ByteBuffer getData() {
        int length = getDataSize();
        if (data == null) {
            data = BufferUtils.createByteBuffer(length);
            dataRevision++;
        } else if (data.limit() < length) {
            ByteBuffer newData = BufferUtils.createByteBuffer(length).order(data.order());
            try {
                // Region growth preserves the complete old upload span, not just remaining bytes.
                ByteBuffer contents = ByteBufferUtils.duplicate(data);
                contents.rewind();
                newData.put(contents);
                BufferUtils.destroyDirectBuffer(data);
            } catch (RuntimeException | Error failure) {
                discardReplacement(newData, failure);
                throw failure;
            }
            data = newData;
            dataRevision++;
        }
        data.rewind();
        return data;
    }

    /**
     * Get dirty regions
     * 
     * @return Helper object to iterate through dirty regions
     */
    public DirtyRegionsIterator getDirtyRegions() {
        if (dirtyRegionsIterator == null) dirtyRegionsIterator = new DirtyRegionsIterator(this);
        dirtyRegionsIterator.rewind();
        return dirtyRegionsIterator;
    }

    /**
     * Reset layour definition
     */
    public void unsetRegions() {
        regions.clear();
        regions.trimToSize();
    }

    /**
     * Add a region at the end of the layout
     * 
     * @param lr
     */
    public void setRegions(List<BufferRegion> lr) {
        regions.clear();
        regions.addAll(lr);
        regions.trimToSize();
        setUpdateNeeded();
    }

  
    /**
     * Return all the regions of this layout
     * 
     * @return ordered list of regions
     */
    public BufferRegion getRegion(int i) {
        BufferRegion region = regions.get(i);
        region.bo = this;
        return region;
    }

    /**
     * Mark all regions as dirty
     */
    public void markAllRegionsDirty() {
        for (BufferRegion r : regions) r.markDirty();
    }


    /**
     * Forgets the native allocation and schedules a complete CPU re-upload on
     * the next bind. CPU contents/revision are unchanged. GPU-only writes are
     * not recoverable through this CPU upload state.
     */
    @Override
    public void resetObject() {
        this.id = -1;
        markAllRegionsDirty();
        super.setUpdateNeeded();
    }

    @Override
    protected void deleteNativeBuffers() {
        super.deleteNativeBuffers();
        if (data != null) BufferUtils.destroyDirectBuffer(data);
    }

    @Override
    public void deleteObject(final Object rendererObject) {
        if (!(rendererObject instanceof Renderer)) {
            throw new IllegalArgumentException("This bo can't be deleted from " + rendererObject);
        }
        ((Renderer) rendererObject).deleteBuffer(this);
    }

    @Override
    public NativeObject createDestructableClone() {
        return new BufferObject(getId());
    }

    @Override
    public long getUniqueId() {
        return ((long) OBJTYPE_BO << 32) | (0xffffffffL & (long) id);
    }

    /**
     * Set binding point
     * @param binding binding point
     */
    public void setBinding(final int binding) {
        this.binding = binding;
    }

    public AccessHint getAccessHint() {
        return accessHint;
    }

    /**
     * Set AccessHint to hint the renderer on how to access this data. 
     * 
     * @param accessHint the access hint
     */
    public void setAccessHint(AccessHint accessHint) {
        this.accessHint = accessHint;
        setUpdateNeeded();
    }

    public NatureHint getNatureHint() {
        return natureHint;
    }

    /**
     * Set NatureHint to hint the renderer on how to use this data. 
     * 
     * @param natureHint
     */
    public void setNatureHint(NatureHint natureHint) {
        this.natureHint = natureHint;
        setUpdateNeeded();
    }

    @Override
    public void write(JmeExporter ex) throws IOException {
        OutputCapsule oc = ex.getCapsule(this);
        oc.write(accessHint.ordinal(), "accessHint", 0);
        oc.write(natureHint.ordinal(), "natureHint", 0);
        oc.writeSavableArrayList(regions, "regions", null);
        oc.write(data, "data", null);
    }

    @Override
    public void read(JmeImporter im) throws IOException {
        InputCapsule ic = im.getCapsule(this);
        accessHint = AccessHint.values()[ic.readInt("accessHint", 0)];
        natureHint = NatureHint.values()[ic.readInt("natureHint", 0)];
        @SuppressWarnings("unchecked")
        ArrayList<BufferRegion> readRegions = (ArrayList<BufferRegion>) (ArrayList<?>) ic.readSavableArrayList("regions", null);
        if (readRegions != null) {
            regions.addAll(readRegions);
        }
        data = ic.readByteBuffer("data", null);
        setUpdateNeeded(true);
    }

    @Override
    public BufferObject clone() {
        BufferObject clone = (BufferObject) super.clone();
        clone.binding = -1;
        clone.data = BufferUtils.clone(data);
        clone.regions = new ArrayList<BufferRegion>();
        assert clone.regions != regions;
        for (BufferRegion r : regions) {
            clone.regions.add(r.clone());
        }
        clone.dirtyRegionsIterator = null;

        clone.setUpdateNeeded();
        return clone;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append(getClass().getSimpleName()).append("{\n");
        for (BufferRegion r : regions) {
            sb.append("    ").append(r).append("\n");
        }
        sb.append("}");
        return sb.toString();
    }

    /**
     * Get name of the buffer object
     * 
     * @return the name of this buffer object, can be null
     */
    public String getName() {
        return name;
    }

    /**
     * Set name for debugging purposes
     * 
     * @param name
     *            the name of this buffer object
     */
    public void setName(String name) {
        this.name = name;
    }
}
