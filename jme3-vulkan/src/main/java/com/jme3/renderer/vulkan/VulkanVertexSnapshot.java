/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.scene.VertexBuffer;
import com.jme3.renderer.rgi.RGIResourceDependencies;

/** Captures membership plus layout/storage validity; custom buffers retain field checks. */
final class VulkanVertexSnapshot implements AutoCloseable {
    private final VertexBuffer[] sources;
    private final long[] revisions;
    private final int[] layouts;
    private final RGIResourceDependencies dependencies;
    private final long preparedVersion;
    private boolean closed;
    private com.jme3.util.ChangeTracker meshChanges;
    private VertexBuffer[] meshAttributes;
    private boolean meshValid = true;
    private final Runnable meshChanged = () -> meshValid = false;

    VulkanVertexSnapshot(VertexBuffer[] attributes, VertexBuffer[] instances,
            VertexBuffer interleaved, VertexBuffer indices) {
        this(attributes, instances, interleaved, indices, false);
    }

    VulkanVertexSnapshot(VertexBuffer[] attributes, VertexBuffer[] instances,
            VertexBuffer interleaved, VertexBuffer indices, boolean observeChanges) {
        sources = new VertexBuffer[attributes.length + (instances == null ? 0 : instances.length) + 2];
        System.arraycopy(attributes, 0, sources, 0, attributes.length);
        if (instances != null) {
            System.arraycopy(instances, 0, sources, attributes.length, instances.length);
        }
        sources[sources.length - 2] = interleaved;
        sources[sources.length - 1] = indices;
        for (VertexBuffer source : sources) {
            // Subclasses can mutate protected fields without calling the setters.
            if (source != null && source.getClass() != VertexBuffer.class) {
                observeChanges = false;
                break;
            }
        }
        if (observeChanges) {
            dependencies = new RGIResourceDependencies();
            try {
                for (VertexBuffer source : sources) {
                    if (source != null) {
                        dependencies.add(source);
                    }
                }
                preparedVersion = dependencies.version();
            } catch (RuntimeException | Error failure) {
                dependencies.close();
                throw failure;
            }
            revisions = null;
            layouts = null;
            return;
        }
        dependencies = null;
        preparedVersion = 0;
        revisions = new long[sources.length];
        layouts = new int[sources.length * 7];
        for (int i = 0; i < sources.length; i++) {
            VertexBuffer source = sources[i];
            if (source != null) {
                revisions[i] = source.getDataRevision();
                int at = i * 7;
                layouts[at] = formatOrdinal(source);
                layouts[at + 1] = source.getNumComponents();
                layouts[at + 2] = source.getStride();
                layouts[at + 3] = source.getOffset();
                layouts[at + 4] = source.getInstanceSpan();
                layouts[at + 5] = source.isNormalized() ? 1 : 0;
                layouts[at + 6] = source.getBufferType().ordinal();
            }
        }
    }

    /** Capture-only opt-in for immutable Mesh membership snapshots. */
    void observeMesh(com.jme3.scene.Mesh mesh, VertexBuffer[] attributes, VertexBuffer[] instances) {
        if (dependencies != null && instances == null && VulkanRetainedMaterial.trackedMesh(mesh)
                && mesh.getBufferList().getArray() == attributes) {
            meshAttributes = attributes;
            meshChanges = mesh.getDrawChanges();
            meshChanges.addListener(meshChanged);
        }
    }

    boolean matches(VertexBuffer[] attributes, VertexBuffer[] instances,
            VertexBuffer interleaved, VertexBuffer indices) {
        if (closed || (dependencies != null && !dependencies.isCurrent(preparedVersion))) {
            return false;
        }
        if (meshChanges != null) {
            return meshValid && meshAttributes == attributes && instances == null
                    && sources[sources.length - 2] == interleaved && sources[sources.length - 1] == indices;
        }
        int count = attributes.length + (instances == null ? 0 : instances.length);
        if (count + 2 != sources.length) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            VertexBuffer source = i < attributes.length ? attributes[i] : instances[i - attributes.length];
            if (!matches(i, source)) {
                return false;
            }
        }
        return matches(count, interleaved) && matches(count + 1, indices);
    }

    private boolean matches(int index, VertexBuffer source) {
        if (sources[index] != source) {
            return false;
        }
        if (source == null) {
            return true;
        }
        if (dependencies != null) {
            return true;
        }
        int at = index * 7;
        return revisions[index] == source.getDataRevision()
                && layouts[at] == formatOrdinal(source)
                && layouts[at + 1] == source.getNumComponents()
                && layouts[at + 2] == source.getStride()
                && layouts[at + 3] == source.getOffset()
                && layouts[at + 4] == source.getInstanceSpan()
                && layouts[at + 5] == (source.isNormalized() ? 1 : 0)
                && layouts[at + 6] == source.getBufferType().ordinal();
    }

    private static int formatOrdinal(VertexBuffer source) {
        // Software skinning can retain empty CPU-only bind-pose buffers. They
        // are not shader inputs, but still participate in mesh membership.
        VertexBuffer.Format format = source.getFormat();
        return format == null ? -1 : format.ordinal();
    }

    @Override
    public void close() {
        if (meshChanges != null) {
            meshChanges.removeListener(meshChanged);
        }
        if (dependencies != null) {
            dependencies.close();
        }
        closed = true;
    }
}
