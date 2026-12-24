package com.jme3.scene.plugins.sdf;

import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.mesh.IndexBuffer;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.Texture;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * One immutable input range per mesh occurrence in a triangle page. Data
 * addresses are 32-bit words shared by TriangleInputs.comp and the terrain
 * centroid vertex shader. The ranges hold page and mesh starts, attribute
 * offsets and strides, TRS, flags and packed material factors. Payload
 * offsets are relative to the end of the range table.
 * Zero offsets denote absent attributes or sequential triangle vertices.
 */
final class SdfGiTriangleInputs {
    static final int STRIDE = 28;
    final BufferObject source = new BufferObject();
    private final ArrayList<Consumer<ByteBuffer>> payload = new ArrayList<>();
    private final Map<VertexBuffer, Integer> vertices = new IdentityHashMap<>();
    private final Map<Mesh, Map<Integer, Integer>> topology = new IdentityHashMap<>();
    private final Map<Texture, Map<Float, Integer>> mips = new IdentityHashMap<>();
    private int[] ranges = new int[STRIDE * 16];
    private int words = 1;
    private int count;
    private int triangles;

    private int attribute(VertexBuffer buffer) {
        if (buffer == null || !(buffer.getData() instanceof FloatBuffer)) {
            return 0;
        }
        return vertices.computeIfAbsent(buffer, ignored -> {
            FloatBuffer values = ((FloatBuffer) buffer.getData()).duplicate().rewind();
            int address = words;
            words += values.remaining();
            payload.add(data -> {
                data.asFloatBuffer().put(values);
                data.position(data.position() + values.limit() * Float.BYTES);
            });
            return address;
        });
    }

    private int indices(SdfGiMeshBudget.Entry entry) {
        Mesh mesh = entry.geometry.getMesh();
        if (entry.level == 0 && mesh.getMode() == Mesh.Mode.Triangles
                && mesh.getBuffer(VertexBuffer.Type.Index) == null) {
            return 0;
        }
        return topology.computeIfAbsent(mesh, key -> new HashMap<>()).computeIfAbsent(entry.level, lod -> {
            IndexBuffer list = entry.indices();
            int address = words;
            words += list.size();
            payload.add(data -> {
                IntBuffer target = data.asIntBuffer();
                for (int i = 0; i < list.size(); i++) {
                    target.put(list.get(i));
                }
                data.position(data.position() + list.size() * Integer.BYTES);
            });
            return address;
        });
    }

    private int mip(Texture texture, VertexBuffer uv, float power) {
        if (texture == null || uv == null || !(uv.getData() instanceof FloatBuffer)
                || uv.getNumComponents() < 2) {
            return 0;
        }
        return mips.computeIfAbsent(texture, key -> new HashMap<>()).computeIfAbsent(power, key -> {
            SdfGiAlbedo mip = SdfGiAlbedo.create(texture, uv, power);
            if (mip == null) {
                return 0;
            }
            int address = words;
            words += mip.words();
            payload.add(mip::writeMip);
            return address;
        });
    }

    int add(SdfGiMeshBudget.Entry entry, int start, int length, boolean card,
            float[] color, Texture albedo, Texture emission, float power, boolean phong, boolean terrain) {
        Geometry geometry = entry.geometry;
        Mesh mesh = geometry.getMesh();
        VertexBuffer position = mesh.getBuffer(VertexBuffer.Type.Position);
        VertexBuffer uv = mesh.getBuffer(VertexBuffer.Type.TexCoord);
        Transform transform = geometry.getWorldTransform();
        Vector3f scale = transform.getScale();
        Quaternion rotation = transform.getRotation();
        Vector3f translation = transform.getTranslation();
        int first = count * STRIDE;
        if (first >= ranges.length) {
            ranges = java.util.Arrays.copyOf(ranges, first * 2);
        }
        ranges[first] = triangles;
        ranges[first + 1] = start;
        ranges[first + 2] = indices(entry);
        ranges[first + 3] = attribute(position);
        ranges[first + 4] = attribute(uv);
        ranges[first + 5] = position.getNumComponents();
        ranges[first + 6] = uv == null ? 0 : uv.getNumComponents();
        ranges[first + 7] = uv == null ? 0 : uv.getNumElements();
        vector(first + 8, scale);
        int flip = scale.x * scale.y * scale.z < 0f ? 1 : 0;
        ranges[first + 11] = flip | (phong ? 2 : 0) | (card ? 4 : 0);
        ranges[first + 12] = Float.floatToRawIntBits(rotation.getX());
        ranges[first + 13] = Float.floatToRawIntBits(rotation.getY());
        ranges[first + 14] = Float.floatToRawIntBits(rotation.getZ());
        ranges[first + 15] = Float.floatToRawIntBits(rotation.getW());
        vector(first + 16, translation);
        ranges[first + 19] = mip(albedo, uv, 0f);
        for (int i = 0; i < 3; i++) {
            ranges[first + 20 + i] = Float.floatToRawIntBits(color[i]);
        }
        ranges[first + 23] = mip(emission, uv, power);
        ranges[first + 24] = terrain ? attribute(mesh.getBuffer(VertexBuffer.Type.Normal)) : 0;
        ranges[first + 25] = terrain ? attribute(mesh.getBuffer(VertexBuffer.Type.Tangent)) : 0;
        // A signed destination delta lets a compact update target a hole.
        ranges[first + 26] = 0;
        ranges[first + 27] = 0;
        triangles += length;
        count++;
        return first;
    }

    void target(int descriptor, int destination, int priority) {
        ranges[descriptor + 26] = destination - ranges[descriptor];
        ranges[descriptor + 27] = priority;
    }

    void erase(int destination, int length) {
        int first = count * STRIDE;
        if (first >= ranges.length) {
            ranges = java.util.Arrays.copyOf(ranges, first * 2);
        }
        ranges[first] = triangles;
        ranges[first + 3] = 0; // No position stream. Emit degenerate triangles.
        target(first, destination, 0);
        triangles += length;
        count++;
    }

    int triangleCount() {
        return triangles;
    }

    private void vector(int address, Vector3f value) {
        ranges[address] = Float.floatToRawIntBits(value.x);
        ranges[address + 1] = Float.floatToRawIntBits(value.y);
        ranges[address + 2] = Float.floatToRawIntBits(value.z);
    }

    int upload() {
        int header = count * STRIDE;
        int bytes = Math.multiplyExact(header + words, Integer.BYTES);
        if (source.getDataSize() != bytes) {
            source.initializeEmpty(bytes);
        }
        ByteBuffer data = source.getData().duplicate().order(java.nio.ByteOrder.nativeOrder());
        data.clear();
        data.asIntBuffer().put(ranges, 0, header);
        data.position((header + 1) * Integer.BYTES);
        for (Consumer<ByteBuffer> write : payload) {
            write.accept(data);
        }
        source.setUpdateNeeded();
        reset();
        return bytes;
    }

    int rangeCount() {
        return count;
    }

    void reset() {
        words = 1;
        count = 0;
        triangles = 0;
        payload.clear();
        vertices.clear();
        topology.clear();
        mips.clear();
    }
}
