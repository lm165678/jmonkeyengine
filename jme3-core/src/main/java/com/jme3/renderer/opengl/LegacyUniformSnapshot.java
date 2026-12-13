/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors may
 *   be used to endorse or promote products derived from this software without
 *   specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.opengl;

import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix3f;
import com.jme3.math.Matrix4f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.shader.Shader;
import com.jme3.shader.Uniform;
import com.jme3.shader.UniformBinding;
import com.jme3.shader.VarType;
import com.jme3.util.BufferUtils;
import com.jme3.util.ListMap;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Objects;

/**
 * Immutable CPU values for a recorded legacy shader submission. Capture reads
 * every typed uniform, including clean or currently optimized-out uniforms.
 * Untyped uniforms have no value to upload and are omitted. Packed upload data
 * is authoritative: a cleared matrix may have a null Java value, and packed
 * lighting arrays need not have an object array at all.
 *
 * <p>Capture must run while the producer owns the shader and its uniforms; it
 * does not synchronize concurrent mutations. After safe publication, execution
 * can create or restore its own uniforms without accessing the source shader.
 * Native locations belong to those execution uniforms and must be reset when
 * their program is relinked. Restoring always marks values dirty, including
 * A-B-A replay and uniforms whose execution location is currently -1.</p>
 *
 * <p>This captures sampler units and all 64 bits of a bindless handle, but does
 * not retain textures or handle residency. Shader buffer blocks, resource
 * contents and program lifetime are separate recording contracts. Returning to
 * immediate rendering also requires the backend to invalidate its native
 * uniform-value cache; source dirty flags cannot describe replayed GPU values.</p>
 *
 * <pre>{@code
 * // 第一步：在生产线程完成材质和世界参数更新后，捕获本次提交的参数。
 * LegacyUniformSnapshot first = LegacyUniformSnapshot.capture(shader);
 * // 第二步：安全发布快照，在执行线程创建独立的 Uniform；源 Shader 不会被修改。
 * Uniform[] execution = first.createExecutionUniforms();
 * // 后端为 execution 解析 location 并上传；不把这些 Uniform 放回源 Shader。
 * // 第三步：重放时恢复数值并强制上传，保留执行侧已解析的 location。
 * first.restoreExecutionUniforms(execution);
 * // 第四步：设备线程完成最后一次 uniform 上传后释放其自有临时内存。
 * LegacyUniformSnapshot.releaseExecutionUniforms(execution);
 * // 若 program 重新链接，先对 execution 中各 Uniform 调用 reset()。
 * // 结束重放后，由后端失效即时路径的参数缓存，再恢复普通 Material 提交。
 * }</pre>
 */
final class LegacyUniformSnapshot {
    private final Entry[] entries;
    private final boolean distinctNames;
    private final long byteSize;

    private LegacyUniformSnapshot(Entry[] entries) {
        this(entries, false);
    }

    private LegacyUniformSnapshot(Entry[] entries, boolean distinctNames) {
        this.entries = entries;
        this.distinctNames = distinctNames;
        long bytes = 0;
        for (Entry entry : entries) {
            bytes += 4L * (entry.floats != null ? entry.floats.length
                    : entry.integers != null ? entry.integers.length : numericComponents(entry.type));
        }
        byteSize = bytes;
    }

    static LegacyUniformSnapshot capture(Shader shader) {
        return capture(shader, null);
    }

    static void validateNumerical(Shader shader) {
        ListMap<String, Uniform> source = shader.getUniformMap();
        for (int i = 0; i < source.size(); i++) {
            validateNumerical(source.getValue(i));
        }
    }

    private static void validateNumerical(Uniform uniform) {
        VarType type = uniform.getVarType();
        if (uniform.hasTextureHandle() || uniform.isBindlessSampler()
                || type != null && !LegacyRecordingBackend.numerical(type)) {
            throw new UnsupportedOperationException("Only numerical uniforms and scalar sampler units are supported: " + uniform.getName());
        }
    }

    /** Reuses immutable entries only after comparing the current source values. */
    static LegacyUniformSnapshot capture(Shader shader, LegacyUniformSnapshot previous) {
        Objects.requireNonNull(shader, "shader");
        ListMap<String, Uniform> uniforms = shader.getUniformMap();
        ArrayList<Entry> captured = new ArrayList<>(uniforms.size());
        for (int i = 0; i < uniforms.size(); i++) {
            Uniform uniform = uniforms.getValue(i);
            if (uniform.getVarType() != null) {
                int index = captured.size();
                Entry older = previous != null && index < previous.entries.length
                        ? previous.entries[index] : null;
                captured.add(older != null && older.matchesSource(uniform) ? older : new Entry(uniform));
            }
        }
        return new LegacyUniformSnapshot(captured.toArray(new Entry[0]));
    }

    /** Keeps logical prefix tails for the fixed linked program's active names. */
    LegacyUniformSnapshot activeValues(java.util.Set<String> activeNames) {
        ArrayList<Entry> selected = new ArrayList<>();
        for (Entry entry : entries) {
            if (activeNames.contains(canonicalName(entry.name))) {
                selected.add(entry);
            }
        }
        return new LegacyUniformSnapshot(selected.toArray(new Entry[0]), distinctNames);
    }

    /** Producer-owned source layout; native reflection names are immutable and safely published. */
    static final class CapturePlan {
        static final int MATCH_LAYOUT = 1;
        static final int MATCH_VALUES = 2;
        final java.util.Set<String> activeNames;
        private final String[] names;
        private final VarType[] types;
        private final int[] selected;

        CapturePlan(Shader shader, java.util.Set<String> activeNames) {
            this.activeNames = activeNames;
            ListMap<String, Uniform> source = shader.getUniformMap();
            names = new String[source.size()];
            types = new VarType[source.size()];
            int[] slots = new int[source.size()];
            int count = 0;
            java.util.HashSet<String> typedNames = new java.util.HashSet<>();
            for (int i = 0; i < names.length; i++) {
                Uniform uniform = source.getValue(i);
                validateNumerical(uniform);
                names[i] = uniform.getName();
                types[i] = uniform.getVarType();
                if (types[i] != null) {
                    String logical = canonicalName(names[i]);
                    if (!typedNames.add(logical)) {
                        throw invalid(names[i], "multiple CPU values alias one logical uniform");
                    }
                    if (activeNames.contains(logical)) {
                        slots[count++] = i;
                    }
                }
            }
            selected = java.util.Arrays.copyOf(slots, count);
        }

        boolean matches(Shader shader) {
            ListMap<String, Uniform> source = shader.getUniformMap();
            if (source.size() != names.length) {
                return false;
            }
            for (int i = 0; i < names.length; i++) {
                Uniform uniform = source.getValue(i);
                if (!names[i].equals(uniform.getName()) || types[i] != uniform.getVarType()) {
                    return false;
                }
            }
            return true;
        }

        /** Validates all flags even after a layout mismatch; inactive names are not exempt. */
        boolean matchesAndValidate(Shader shader) {
            return (validateAndMatch(shader, null) & MATCH_LAYOUT) != 0;
        }

        /** Checks the recurring draw's values during the mandatory source-layout traversal. */
        int validateAndMatch(Shader shader, LegacyUniformSnapshot candidate) {
            ListMap<String, Uniform> source = shader.getUniformMap();
            boolean matching = source.size() == names.length;
            boolean valuesMatch = candidate != null && candidate.entries.length == selected.length;
            int selectedIndex = 0;
            for (int i = 0; i < source.size(); i++) {
                Uniform uniform = source.getValue(i);
                if (matching && (!names[i].equals(uniform.getName()) || types[i] != uniform.getVarType())) {
                    matching = false;
                }
                if (!matching) {
                    validateNumerical(uniform);
                } else if (uniform.hasTextureHandle() || uniform.isBindlessSampler()) {
                    // The immutable type was validated when the plan was built;
                    // handle flags can still change without a layout change.
                    throw new UnsupportedOperationException("Only numerical uniforms and scalar sampler units are supported: "
                            + uniform.getName());
                }
                if (valuesMatch && matching && selectedIndex < selected.length && selected[selectedIndex] == i) {
                    valuesMatch = candidate.entries[selectedIndex++].matchesSource(uniform);
                }
            }
            return matching ? MATCH_LAYOUT | (valuesMatch ? MATCH_VALUES : 0) : 0;
        }

        /** Caller must verify matches immediately before capture on the producer. */
        LegacyUniformSnapshot captureMatched(Shader shader, LegacyUniformSnapshot previous) {
            Entry[] result = selected.length == previous.entries.length ? null : new Entry[selected.length];
            ListMap<String, Uniform> source = shader.getUniformMap();
            for (int i = 0; i < selected.length; i++) {
                Uniform uniform = source.getValue(selected[i]);
                Entry older = i < previous.entries.length ? previous.entries[i] : null;
                Entry captured = older != null && older.matchesSource(uniform) ? older : new Entry(uniform);
                if (result == null && captured != older) {
                    result = previous.entries.clone();
                }
                if (result != null) {
                    result[i] = captured;
                }
            }
            return result == null ? previous : new LegacyUniformSnapshot(result, true);
        }

        /** A complete previous-batch value can be reused only after checking every source bit. */
        boolean matchesValues(Shader shader, LegacyUniformSnapshot candidate) {
            return firstValueMismatch(shader, candidate) == null;
        }

        String firstValueMismatch(Shader shader, LegacyUniformSnapshot candidate) {
            if (candidate.entries.length != selected.length) {
                return "<layout>";
            }
            ListMap<String, Uniform> source = shader.getUniformMap();
            for (int i = 0; i < selected.length; i++) {
                if (!candidate.entries[i].matchesSource(source.getValue(selected[i]))) {
                    return source.getValue(selected[i]).getName();
                }
            }
            return null;
        }
    }

    /** Reads a newly linked mirror once, before any draw values have been uploaded. */
    static LegacyUniformSnapshot captureInitial(GL gl, int program, GLProgramReflection layout, long maximumBytes) {
        ArrayList<Entry> captured = new ArrayList<>();
        long bytes = 0;
        for (GLProgramReflection.UniformInfo uniform : layout.uniforms()) {
            String base = canonicalName(uniform.name);
            boolean array = uniform.arraySize > 1 || !base.equals(uniform.name);
            boolean sampler = samplerType(uniform.type) != null || LegacyImageBindings.supportedNativeType(uniform.type);
            if (uniform.location < 0 || uniform.isBlockMember() || base.indexOf('[') >= 0
                    || sampler && array) {
                throw invalid(uniform.name, "unsupported initial-value layout");
            }
            VarType type = sampler ? VarType.Int : numericalType(uniform.type, array, uniform.name);
            int components = numericComponents(type);
            int count = Math.multiplyExact(uniform.arraySize, components);
            bytes = Math.addExact(bytes, Math.multiplyExact((long) count, 4L));
            if (bytes > maximumBytes) {
                throw new IllegalStateException("Legacy program initial-uniform budget exhausted");
            }
            boolean integer = type == VarType.Int || type == VarType.Boolean || type == VarType.IntArray;
            float[] floats = integer ? null : new float[count];
            int[] integers = integer ? new int[count] : null;
            for (int element = 0; element < uniform.arraySize; element++) {
                int location = element == 0 ? uniform.location
                        : gl.glGetUniformLocation(program, base + "[" + element + "]");
                if (location < 0) {
                    throw invalid(uniform.name, "missing location within active initial-value span");
                }
                if (integer) {
                    int[] value = new int[components];
                    gl.glGetUniformiv(program, location, value);
                    System.arraycopy(value, 0, integers, element * components, components);
                } else {
                    float[] value = new float[components];
                    gl.glGetUniformfv(program, location, value);
                    System.arraycopy(value, 0, floats, element * components, components);
                }
            }
            captured.add(new Entry(uniform.name, type, floats, integers));
        }
        return new LegacyUniformSnapshot(captured.toArray(new Entry[0]));
    }

    /** Missing CPU values always restore link-time values, never a previous draw's values. */
    LegacyUniformSnapshot withInitialDefaults(LegacyUniformSnapshot defaults) {
        java.util.HashSet<String> explicit = new java.util.HashSet<>();
        ArrayList<Entry> merged = new ArrayList<>(entries.length + defaults.entries.length);
        for (Entry entry : entries) {
            explicit.add(canonicalName(entry.name));
            merged.add(entry);
        }
        for (Entry entry : defaults.entries) {
            if (!explicit.contains(canonicalName(entry.name))) {
                merged.add(entry);
            }
        }
        return new LegacyUniformSnapshot(merged.toArray(new Entry[0]));
    }

    static LegacyUniformSnapshot empty() {
        return new LegacyUniformSnapshot(new Entry[0]);
    }

    /** Resolves a scalar sampler unit without changing its captured value. */
    int samplerUnit(String name, int fallback) {
        for (Entry entry : entries) {
            if (canonicalName(entry.name).equals(name)) {
                return entry.type == VarType.Int && entry.value instanceof Integer
                        ? (Integer) entry.value : -1;
            }
        }
        return fallback;
    }

    /** Applies whole-element prefix uploads, retaining the older logical tail. */
    LegacyUniformSnapshot overPrefixes(LegacyUniformSnapshot older) {
        if (this == older && distinctNames) {
            return this;
        }
        // Most draws update the same ordered set. The older merged snapshot has
        // already checked aliases, so matching its layout needs no hash tables.
        if (older.distinctNames && entries.length == older.entries.length) {
            boolean sameLayout = true;
            for (int i = 0; i < entries.length; i++) {
                if (!canonicalName(entries[i].name).equals(canonicalName(older.entries[i].name))) {
                    sameLayout = false;
                    break;
                }
            }
            if (sameLayout) {
                Entry[] result = entries;
                boolean unchanged = true;
                for (int i = 0; i < entries.length; i++) {
                    Entry write = entries[i];
                    Entry previous = older.entries[i];
                    unchanged &= write == previous;
                    if (write.type != previous.type) {
                        throw invalid(write.name, "uniform type changed within a program version");
                    }
                    if (write.needsOlderTail(previous)) {
                        if (result == entries) {
                            result = entries.clone();
                        }
                        result[i] = new Entry(write, previous);
                    }
                }
                return unchanged ? older : new LegacyUniformSnapshot(result, true);
            }
        }
        java.util.LinkedHashMap<String, Entry> merged = new java.util.LinkedHashMap<>();
        for (Entry entry : older.entries) {
            merged.put(canonicalName(entry.name), entry);
        }
        java.util.HashSet<String> written = new java.util.HashSet<>();
        for (Entry entry : entries) {
            String name = canonicalName(entry.name);
            if (!written.add(name)) {
                throw invalid(entry.name, "multiple CPU values alias one logical uniform");
            }
            Entry previous = merged.get(name);
            if (previous != null && previous.type != entry.type) {
                throw invalid(entry.name, "uniform type changed within a program version");
            }
            if (previous != null && entry.needsOlderTail(previous)) {
                entry = new Entry(entry, previous);
            }
            merged.put(name, entry);
        }
        return new LegacyUniformSnapshot(merged.values().toArray(new Entry[0]), true);
    }

    long byteSize() {
        return byteSize;
    }

    /** Resolves a recurring writer layout against immutable link/import defaults once. */
    PrefixPlan planOverPrefixes(LegacyUniformSnapshot older) {
        LegacyUniformSnapshot merged = overPrefixes(older);
        java.util.HashMap<String, Integer> writes = new java.util.HashMap<>();
        java.util.HashMap<String, Entry> defaults = new java.util.HashMap<>();
        for (int i = 0; i < entries.length; i++) {
            writes.put(canonicalName(entries[i].name), i);
        }
        for (Entry entry : older.entries) {
            defaults.put(canonicalName(entry.name), entry);
        }
        return new PrefixPlan(entries, merged.entries, writes, defaults);
    }

    static final class PrefixPlan {
        private final String[] names;
        private final VarType[] types;
        private final int[] writers;
        private final Entry[] defaults;

        private PrefixPlan(Entry[] source, Entry[] merged, java.util.Map<String, Integer> writes,
                java.util.Map<String, Entry> older) {
            names = new String[source.length];
            types = new VarType[source.length];
            for (int i = 0; i < source.length; i++) {
                names[i] = source[i].name;
                types[i] = source[i].type;
            }
            writers = new int[merged.length];
            defaults = new Entry[merged.length];
            for (int i = 0; i < merged.length; i++) {
                String name = canonicalName(merged[i].name);
                Integer writer = writes.get(name);
                writers[i] = writer == null ? -1 : writer;
                defaults[i] = writer == null ? merged[i] : older.get(name);
            }
        }

        boolean matches(LegacyUniformSnapshot source) {
            if (source.entries.length != names.length) {
                return false;
            }
            for (int i = 0; i < names.length; i++) {
                if (!names[i].equals(source.entries[i].name) || types[i] != source.entries[i].type) {
                    return false;
                }
            }
            return true;
        }

        LegacyUniformSnapshot apply(LegacyUniformSnapshot source) {
            if (!matches(source)) {
                throw new IllegalArgumentException("Uniform writer layout changed; rebuild its prefix plan");
            }
            Entry[] result = new Entry[writers.length];
            for (int i = 0; i < result.length; i++) {
                Entry older = defaults[i];
                Entry write = writers[i] < 0 ? null : source.entries[writers[i]];
                result[i] = write == null ? older
                        : older != null && write.needsOlderTail(older) ? new Entry(write, older) : write;
            }
            return new LegacyUniformSnapshot(result, true);
        }

        /** Restores device-owned storage without materializing another merged snapshot. */
        boolean restoreIfCompatible(LegacyUniformSnapshot source, Uniform[] execution) {
            return restoreIfCompatible(source, execution, false);
        }

        /** Private playback mirrors are never exposed for external uniform writes. */
        boolean restoreOwnedIfCompatible(LegacyUniformSnapshot source, Uniform[] execution) {
            return restoreIfCompatible(source, execution, true);
        }

        private boolean restoreIfCompatible(LegacyUniformSnapshot source, Uniform[] execution, boolean owned) {
            if (!matches(source)) {
                throw new IllegalArgumentException("Uniform writer layout changed; rebuild its prefix plan");
            }
            if (execution == null || execution.length != writers.length) {
                return false;
            }
            // Validate every target before changing any value, including inactive defaults.
            for (int i = 0; i < execution.length; i++) {
                Entry entry = writers[i] < 0 ? defaults[i] : source.entries[writers[i]];
                Uniform target = execution[i];
                if (!(target instanceof ExecutionUniform) || ((ExecutionUniform) target).released
                        || !entry.name.equals(target.getName()) || entry.type != target.getVarType()) {
                    return false;
                }
            }
            for (int i = 0; i < execution.length; i++) {
                Entry entry = writers[i] < 0 ? defaults[i] : source.entries[writers[i]];
                Entry older = defaults[i];
                Entry tail = older != null && entry.needsOlderTail(older) ? older : null;
                ExecutionUniform target = (ExecutionUniform) execution[i];
                if (owned) {
                    target.restoreOwned(entry, tail);
                } else {
                    target.restore(entry, tail);
                }
            }
            return true;
        }
    }

    static com.jme3.texture.Texture.Type samplerType(int nativeType) {
        switch (nativeType) {
            case 0x8B5E: // sampler2D
            case 0x8B62: // sampler2DShadow
                return com.jme3.texture.Texture.Type.TwoDimensional;
            case 0x8B5F: // sampler3D
                return com.jme3.texture.Texture.Type.ThreeDimensional;
            case 0x8B60: // samplerCube
            case 0x8DC5: // samplerCubeShadow
                return com.jme3.texture.Texture.Type.CubeMap;
            case 0x8DC1: // sampler2DArray
            case 0x8DC4: // sampler2DArrayShadow
                return com.jme3.texture.Texture.Type.TwoDimensionalArray;
            default:
                return null;
        }
    }

    static boolean shadowSampler(int nativeType) {
        return nativeType == 0x8B62 || nativeType == 0x8DC4 || nativeType == 0x8DC5;
    }

    private static String canonicalName(String name) {
        return name.endsWith("[0]") ? name.substring(0, name.length() - 3) : name;
    }

    private static int numericComponents(VarType type) {
        int packed = packedComponents(type);
        if (packed != 0) {
            return packed;
        }
        switch (type) {
            case Vector2:
                return 2;
            case Vector3:
                return 3;
            case Vector4:
                return 4;
            default:
                return 1;
        }
    }

    /** Captures only native-active numerical values, with complete active array spans. */
    static LegacyUniformSnapshot captureActive(Shader shader, GLProgramReflection layout) {
        Objects.requireNonNull(shader, "shader");
        Objects.requireNonNull(layout, "layout");
        if (layout.uniformBlockCount() != 0 || layout.storageBlockCount() != 0) {
            throw new UnsupportedOperationException("Legacy buffer-block capture is not implemented");
        }
        ArrayList<Entry> captured = new ArrayList<>(layout.uniforms().size());
        for (GLProgramReflection.UniformInfo nativeUniform : layout.uniforms()) {
            String name = nativeUniform.name;
            String base = name.endsWith("[0]") ? name.substring(0, name.length() - 3) : name;
            if (base.indexOf('[') >= 0 || nativeUniform.isBlockMember() || nativeUniform.location < 0) {
                throw invalid(name, "unsupported native uniform layout");
            }
            boolean array = nativeUniform.arraySize > 1 || !base.equals(name);
            VarType expected = numericalType(nativeUniform.type, array, name);
            Uniform source = shader.getUniformMap().get(base);
            Uniform alias = shader.getUniformMap().get(name);
            if (source != null && alias != null && source != alias
                    && source.getVarType() != null && alias.getVarType() != null) {
                throw invalid(name, "multiple CPU values alias one active uniform");
            }
            if (source == null || source.getVarType() == null) {
                source = alias;
            }
            if (source == null || source.getVarType() != expected
                    || source.hasTextureHandle() || source.isBindlessSampler()) {
                throw invalid(name, "expected a complete numerical " + expected + " value");
            }
            int components = expected == VarType.IntArray ? 1 : packedComponents(expected);
            int required = array ? Math.multiplyExact(nativeUniform.arraySize, components) : 0;
            captured.add(new Entry(source, name, required));
        }
        return new LegacyUniformSnapshot(captured.toArray(new Entry[0]));
    }

    static VarType numericalType(int nativeType, boolean array, String name) {
        switch (nativeType) {
            case GL.GL_FLOAT:
                return array ? VarType.FloatArray : VarType.Float;
            case GL.GL_INT:
                return array ? VarType.IntArray : VarType.Int;
            case 0x8B56: // GL_BOOL; Boolean arrays use the existing integer-array upload.
                return array ? VarType.IntArray : VarType.Boolean;
            case 0x8B50: // GL_FLOAT_VEC2
                return array ? VarType.Vector2Array : VarType.Vector2;
            case 0x8B51: // GL_FLOAT_VEC3
                return array ? VarType.Vector3Array : VarType.Vector3;
            case 0x8B52: // GL_FLOAT_VEC4
                return array ? VarType.Vector4Array : VarType.Vector4;
            case 0x8B5B: // GL_FLOAT_MAT3
                return array ? VarType.Matrix3Array : VarType.Matrix3;
            case 0x8B5C: // GL_FLOAT_MAT4
                return array ? VarType.Matrix4Array : VarType.Matrix4;
            default:
                throw new UnsupportedOperationException("Native uniform type 0x"
                        + Integer.toHexString(nativeType) + " is not captured: " + name);
        }
    }

    int size() {
        return entries.length;
    }

    boolean matchesExecutionLayout(Uniform[] execution) {
        if (execution.length != entries.length) {
            return false;
        }
        for (int i = 0; i < entries.length; i++) {
            Uniform target = execution[i];
            Entry entry = entries[i];
            if (!(target instanceof ExecutionUniform) || ((ExecutionUniform) target).released
                    || !entry.name.equals(target.getName())
                    || entry.type != target.getVarType()) {
                return false;
            }
        }
        return true;
    }

    interface StorageAllocator {
        ByteBuffer allocate(int bytes);
        void release(ByteBuffer buffer);
    }

    private static final StorageAllocator DIRECT_STORAGE = new StorageAllocator() {
        @Override
        public ByteBuffer allocate(int bytes) {
            return BufferUtils.createByteBuffer(bytes);
        }

        @Override
        public void release(ByteBuffer buffer) {
            BufferUtils.destroyDirectBuffer(buffer);
        }
    };

    /** Creates independent upload storage. The device owner must release it after its final CPU use. */
    Uniform[] createExecutionUniforms() {
        return createExecutionUniforms(DIRECT_STORAGE);
    }

    Uniform[] createExecutionUniforms(StorageAllocator allocator) {
        Objects.requireNonNull(allocator, "allocator");
        Uniform[] result = new Uniform[entries.length];
        try {
            for (int i = 0; i < entries.length; i++) {
                result[i] = new ExecutionUniform(entries[i], allocator);
            }
            return result;
        } catch (RuntimeException | Error failure) {
            try {
                releaseExecutionUniforms(result);
            } catch (RuntimeException | Error cleanup) {
                if (cleanup != failure) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
    }

    /** Releases only these independent execution allocations; successful releases are idempotent. */
    static void releaseExecutionUniforms(Uniform[] uniforms) {
        if (uniforms == null) {
            return;
        }
        for (Uniform uniform : uniforms) {
            if (uniform != null && !(uniform instanceof ExecutionUniform)) {
                throw new IllegalArgumentException("Only captured execution uniforms own this storage");
            }
        }
        Throwable failure = null;
        for (Uniform uniform : uniforms) {
            if (uniform != null) {
                try {
                    ExecutionUniform owned = (ExecutionUniform) uniform;
                    owned.releaseStorage();
                    owned.released = true;
                } catch (RuntimeException | Error cleanup) {
                    if (failure == null) {
                        failure = cleanup;
                    } else if (cleanup != failure) {
                        failure.addSuppressed(cleanup);
                    }
                }
            }
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        if (failure != null) {
            throw (RuntimeException) failure;
        }
    }

    /**
     * Restores a compatible execution set while preserving native locations.
     * Only sets created by this class are accepted, so a caller cannot silently
     * overwrite the producer's uniforms. Names, order and types must match;
     * array lengths and values may differ. All targets are validated before any
     * value changes. The caller must exclusively own the execution set.
     */
    void restoreExecutionUniforms(Uniform[] execution) {
        Objects.requireNonNull(execution, "execution");
        if (!matchesExecutionLayout(execution)) {
            throw new IllegalArgumentException("Legacy uniform snapshot layout differs");
        }
        for (int i = 0; i < entries.length; i++) {
            ((ExecutionUniform) execution[i]).restore(entries[i]);
        }
    }

    private static final class Entry {
        final String name;
        final VarType type;
        final UniformBinding binding;
        final boolean setByCurrentMaterial;
        final boolean bindlessSampler;
        final boolean hasTextureHandle;
        final long textureHandle;
        final Object value;
        final float[] floats;
        final int[] integers;
        final boolean valueIsPacked;

        private boolean matchesSource(Uniform source) {
            if (!name.equals(source.getName()) || type != source.getVarType()
                    || binding != source.getBinding() || setByCurrentMaterial != source.isSetByCurrentMaterial()
                    || bindlessSampler != source.isBindlessSampler() || hasTextureHandle != source.hasTextureHandle()
                    || hasTextureHandle && textureHandle != source.getTextureHandle()) {
                return false;
            }
            // Both representations matter: clear can leave a null Java matrix,
            // and callers can mutate packed storage without changing that value.
            if ((type == VarType.Matrix3 || type == VarType.Matrix4)
                    && !sameMatrixValue(type, value, source.getValue())) {
                return false;
            }
            if (floats != null) {
                FloatBuffer data = source.getMultiData();
                if (data == null || data.remaining() != floats.length
                        || valueIsPacked != (source.getValue() instanceof FloatBuffer)) {
                    return false;
                }
                for (int i = 0; i < floats.length; i++) {
                    if (Float.floatToRawIntBits(floats[i])
                            != Float.floatToRawIntBits(data.get(data.position() + i))) {
                        return false;
                    }
                }
                return true;
            }
            if (integers != null) {
                if (!(source.getValue() instanceof IntBuffer)) {
                    return false;
                }
                IntBuffer data = (IntBuffer) source.getValue();
                if (data.remaining() != integers.length) {
                    return false;
                }
                for (int i = 0; i < integers.length; i++) {
                    if (integers[i] != data.get(data.position() + i)) {
                        return false;
                    }
                }
                return true;
            }
            if (type == VarType.Float) {
                return source.getValue() instanceof Float && Float.floatToRawIntBits((Float) value)
                        == Float.floatToRawIntBits((Float) source.getValue());
            }
            if (type == VarType.Int || type == VarType.Boolean) {
                return value.equals(source.getValue());
            }
            return sameVectorValue(type, value, source.getValue());
        }

        boolean needsOlderTail(Entry older) {
            return type.name().endsWith("Array")
                    && (floats != null && older.floats != null && floats.length < older.floats.length
                    || integers != null && older.integers != null && integers.length < older.integers.length);
        }

        Entry(String name, VarType type, float[] floats, int[] integers) {
            this.name = name;
            this.type = type;
            binding = null;
            setByCurrentMaterial = false;
            bindlessSampler = false;
            hasTextureHandle = false;
            textureHandle = 0;
            valueIsPacked = false;
            this.floats = packedComponents(type) > 0 ? floats : null;
            this.integers = type == VarType.IntArray ? integers : null;
            switch (type) {
                case Float:
                    value = floats[0];
                    break;
                case Int:
                    value = integers[0];
                    break;
                case Boolean:
                    value = integers[0] != 0;
                    break;
                case Vector2:
                    value = new Vector2f(floats[0], floats[1]);
                    break;
                case Vector3:
                    value = new Vector3f(floats[0], floats[1], floats[2]);
                    break;
                case Vector4:
                    value = new Vector4f(floats[0], floats[1], floats[2], floats[3]);
                    break;
                default:
                    value = null;
                    break;
            }
        }

        Entry(Entry write, Entry older) {
            name = write.name;
            type = write.type;
            binding = write.binding;
            setByCurrentMaterial = write.setByCurrentMaterial;
            bindlessSampler = write.bindlessSampler;
            hasTextureHandle = write.hasTextureHandle;
            textureHandle = write.textureHandle;
            value = write.value;
            valueIsPacked = write.valueIsPacked;
            if (write.floats != null && older.floats != null && write.floats.length < older.floats.length) {
                floats = older.floats.clone();
                System.arraycopy(write.floats, 0, floats, 0, write.floats.length);
            } else {
                floats = write.floats;
            }
            if (write.integers != null && older.integers != null && write.integers.length < older.integers.length) {
                integers = older.integers.clone();
                System.arraycopy(write.integers, 0, integers, 0, write.integers.length);
            } else {
                integers = write.integers;
            }
        }

        Entry(Uniform source) {
            this(source, source.getName(), 0);
        }

        Entry(Uniform source, String executionName, int requiredComponents) {
            name = Objects.requireNonNull(executionName, "uniform name");
            type = source.getVarType();
            binding = source.getBinding();
            setByCurrentMaterial = source.isSetByCurrentMaterial();
            bindlessSampler = source.isBindlessSampler();
            hasTextureHandle = source.hasTextureHandle();
            textureHandle = hasTextureHandle ? source.getTextureHandle() : 0;
            if (hasTextureHandle && (type != VarType.Int || textureHandle == 0)) {
                throw invalid(name, "invalid resident texture handle");
            }

            int components = packedComponents(type);
            if (components > 0) {
                FloatBuffer packed = source.getMultiData();
                if (packed == null || packed.remaining() % components != 0
                        || ((type == VarType.Matrix3 || type == VarType.Matrix4)
                        && packed.remaining() != components)
                        || packed.remaining() < requiredComponents) {
                    throw invalid(name, "invalid packed " + type + " data");
                }
                floats = new float[requiredComponents == 0 ? packed.remaining() : requiredComponents];
                packed.duplicate().get(floats);
                integers = null;
                valueIsPacked = source.getValue() instanceof FloatBuffer;
                value = type == VarType.Matrix3 || type == VarType.Matrix4
                        ? copyValue(name, type, source.getValue()) : null;
            } else if (type == VarType.IntArray) {
                if (!(source.getValue() instanceof IntBuffer)) {
                    throw invalid(name, "missing packed IntArray data");
                }
                IntBuffer packed = (IntBuffer) source.getValue();
                if (packed.remaining() < requiredComponents) {
                    throw invalid(name, "packed IntArray does not cover the native active span");
                }
                integers = new int[requiredComponents == 0 ? packed.remaining() : requiredComponents];
                packed.duplicate().get(integers);
                floats = null;
                value = null;
                valueIsPacked = false;
            } else {
                value = copyValue(name, type, source.getValue());
                floats = null;
                integers = null;
                valueIsPacked = false;
            }
        }
    }

    private static boolean sameFloat(float first, float second) {
        return Float.floatToRawIntBits(first) == Float.floatToRawIntBits(second);
    }

    private static boolean sameMatrixValue(VarType type, Object first, Object second) {
        if (first == null || second == null) {
            return first == second;
        }
        if (type == VarType.Matrix3 && first instanceof Matrix3f && second instanceof Matrix3f) {
            Matrix3f a = (Matrix3f) first;
            Matrix3f b = (Matrix3f) second;
            for (int row = 0; row < 3; row++) {
                for (int column = 0; column < 3; column++) {
                    if (!sameFloat(a.get(row, column), b.get(row, column))) {
                        return false;
                    }
                }
            }
            return true;
        }
        if (type == VarType.Matrix4 && first instanceof Matrix4f && second instanceof Matrix4f) {
            Matrix4f a = (Matrix4f) first;
            Matrix4f b = (Matrix4f) second;
            for (int row = 0; row < 4; row++) {
                for (int column = 0; column < 4; column++) {
                    if (!sameFloat(a.get(row, column), b.get(row, column))) {
                        return false;
                    }
                }
            }
            return true;
        }
        return false;
    }

    private static boolean sameVectorValue(VarType type, Object first, Object second) {
        if (first == null || second == null || first.getClass() != second.getClass()) {
            return false;
        }
        if (type == VarType.Vector2 && first instanceof Vector2f) {
            Vector2f a = (Vector2f) first;
            Vector2f b = (Vector2f) second;
            return sameFloat(a.x, b.x) && sameFloat(a.y, b.y);
        }
        if (type == VarType.Vector3 && first instanceof Vector3f) {
            Vector3f a = (Vector3f) first;
            Vector3f b = (Vector3f) second;
            return sameFloat(a.x, b.x) && sameFloat(a.y, b.y) && sameFloat(a.z, b.z);
        }
        if (type == VarType.Vector4) {
            if (first instanceof ColorRGBA) {
                ColorRGBA a = (ColorRGBA) first;
                ColorRGBA b = (ColorRGBA) second;
                return sameFloat(a.r, b.r) && sameFloat(a.g, b.g) && sameFloat(a.b, b.b) && sameFloat(a.a, b.a);
            }
            if (first instanceof Quaternion) {
                Quaternion a = (Quaternion) first;
                Quaternion b = (Quaternion) second;
                return sameFloat(a.getX(), b.getX()) && sameFloat(a.getY(), b.getY())
                        && sameFloat(a.getZ(), b.getZ()) && sameFloat(a.getW(), b.getW());
            }
            if (first instanceof Vector4f) {
                Vector4f a = (Vector4f) first;
                Vector4f b = (Vector4f) second;
                return sameFloat(a.x, b.x) && sameFloat(a.y, b.y) && sameFloat(a.z, b.z) && sameFloat(a.w, b.w);
            }
        }
        return false;
    }

    static int packedComponents(VarType type) {
        switch (type) {
            case FloatArray:
                return 1;
            case Vector2Array:
                return 2;
            case Vector3Array:
                return 3;
            case Vector4Array:
                return 4;
            case Matrix3:
            case Matrix3Array:
                return 9;
            case Matrix4:
            case Matrix4Array:
                return 16;
            default:
                return 0;
        }
    }

    private static Object copyValue(String name, VarType type, Object value) {
        switch (type) {
            case Float:
                return require(Float.class, value, name);
            case Int:
                return require(Integer.class, value, name);
            case Boolean:
                return require(Boolean.class, value, name);
            case Vector2:
                return new Vector2f(require(Vector2f.class, value, name));
            case Vector3:
                return new Vector3f(require(Vector3f.class, value, name));
            case Vector4:
                if (value instanceof ColorRGBA) {
                    return new ColorRGBA((ColorRGBA) value);
                }
                if (value instanceof Quaternion) {
                    return new Quaternion((Quaternion) value);
                }
                return new Vector4f(require(Vector4f.class, value, name));
            case Matrix3:
                return value == null ? null : new Matrix3f(require(Matrix3f.class, value, name));
            case Matrix4:
                return value == null ? null : new Matrix4f(require(Matrix4f.class, value, name));
            default:
                throw invalid(name, "unsupported uniform type " + type);
        }
    }

    private static <T> T require(Class<T> expected, Object value, String name) {
        if (!expected.isInstance(value)) {
            throw invalid(name, "expected " + expected.getSimpleName());
        }
        return expected.cast(value);
    }

    private static IllegalArgumentException invalid(String name, String detail) {
        return new IllegalArgumentException("Invalid legacy uniform '" + name + "': " + detail);
    }

    /** Upload storage; it never shares mutable data with an Entry or producer. */
    private static final class ExecutionUniform extends Uniform {
        private final StorageAllocator allocator;
        private ByteBuffer allocation;
        private boolean released;
        private Entry lastEntry;
        private Entry lastTail;

        ExecutionUniform(Entry entry, StorageAllocator allocator) {
            this.allocator = allocator;
            setName(entry.name);
            try {
                restore(entry);
            } catch (RuntimeException | Error failure) {
                try {
                    releaseStorage();
                } catch (RuntimeException | Error cleanup) {
                    if (cleanup != failure) {
                        failure.addSuppressed(cleanup);
                    }
                }
                throw failure;
            }
        }

        private void releaseStorage() {
            lastEntry = null;
            lastTail = null;
            if (allocation != null) {
                allocator.release(allocation);
                allocation = null;
            }
            multiData = null;
            value = null;
        }

        private ByteBuffer storage(int components) {
            int bytes = Math.multiplyExact(components, Integer.BYTES);
            if (allocation == null || allocation.capacity() < bytes) {
                releaseStorage();
                allocation = Objects.requireNonNull(allocator.allocate(bytes), "uniform allocation");
                allocation.order(ByteOrder.nativeOrder());
            }
            return allocation;
        }

        private void restoreValue(Entry entry) {
            Object frozen = entry.value;
            if (frozen != null && value != null && frozen.getClass() == value.getClass()) {
                switch (entry.type) {
                    case Matrix3:
                        ((Matrix3f) value).set((Matrix3f) frozen);
                        return;
                    case Matrix4:
                        ((Matrix4f) value).copy((Matrix4f) frozen);
                        return;
                    case Vector2:
                        ((Vector2f) value).set((Vector2f) frozen);
                        return;
                    case Vector3:
                        ((Vector3f) value).set((Vector3f) frozen);
                        return;
                    case Vector4:
                        if (frozen instanceof ColorRGBA) {
                            ((ColorRGBA) value).set((ColorRGBA) frozen);
                        } else if (frozen instanceof Quaternion) {
                            ((Quaternion) value).set((Quaternion) frozen);
                        } else {
                            ((Vector4f) value).set((Vector4f) frozen);
                        }
                        return;
                    default:
                        break;
                }
            }
            value = copyValue(entry.name, entry.type, frozen);
        }

        void restore(Entry entry) {
            restore(entry, null);
        }

        private void restoreOwned(Entry entry, Entry olderTail) {
            // Only private mirrors can rely on identity: producer parameters and
            // externally accessible execution values still require full copying.
            // A dirty mirror must be restored/uploaded after native invalidation.
            if (lastEntry != entry || lastTail != olderTail || updateNeeded) {
                restore(entry, olderTail);
            }
        }

        private void restore(Entry entry, Entry olderTail) {
            // These setters alone own Uniform's private sampler-handle flag.
            if (hasTextureHandle()) {
                setValue(VarType.Int, 0);
            }
            if (entry.hasTextureHandle) {
                setTextureHandle(entry.textureHandle);
            }
            varType = entry.type;
            binding = entry.binding;
            setBindlessSampler(entry.bindlessSampler);
            if (entry.floats != null) {
                int length = olderTail == null ? entry.floats.length : olderTail.floats.length;
                if (multiData == null || multiData.capacity() < length) {
                    multiData = storage(length).asFloatBuffer();
                }
                multiData.clear();
                multiData.put(entry.floats);
                if (olderTail != null) {
                    multiData.put(olderTail.floats, entry.floats.length, length - entry.floats.length);
                }
                multiData.flip();
                if (entry.valueIsPacked) {
                    value = multiData;
                } else if (entry.type == VarType.Matrix3 || entry.type == VarType.Matrix4) {
                    restoreValue(entry);
                } else {
                    value = null;
                }
            } else if (entry.integers != null) {
                int length = olderTail == null ? entry.integers.length : olderTail.integers.length;
                IntBuffer packed = value instanceof IntBuffer ? (IntBuffer) value : null;
                if (packed == null || packed.capacity() < length) {
                    packed = storage(length).asIntBuffer();
                }
                packed.clear();
                packed.put(entry.integers);
                if (olderTail != null) {
                    packed.put(olderTail.integers, entry.integers.length, length - entry.integers.length);
                }
                packed.flip();
                value = packed;
            } else {
                restoreValue(entry);
            }
            setByCurrentMaterial = entry.setByCurrentMaterial;
            updateNeeded = true;
            lastEntry = entry;
            lastTail = olderTail;
        }
    }
}
