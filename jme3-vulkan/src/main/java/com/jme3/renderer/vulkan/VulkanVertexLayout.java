/*
 * Copyright (c) 2009-2026 jMonkeyEngine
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
package com.jme3.renderer.vulkan;

import com.jme3.renderer.rgi.RGIVertexLayout;
import com.jme3.scene.VertexBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.lwjgl.vulkan.VK10.*;

/** Creation-time vertex declaration. Zero portable stride means tightly packed. */
final class VulkanVertexLayout {
    final RGIVertexLayout.Attribute[] attributes;
    final List<NativeAttribute> nativeAttributes = new ArrayList<>();
    final int[] attributeStreams;
    final List<Stream> streams = new ArrayList<>();
    final int defaultStream;

    static final class NativeAttribute {
        final int location;
        final int binding;
        final int offset;
        final int format;

        NativeAttribute(int location, int binding, int offset, int format) {
            this.location = location;
            this.binding = binding;
            this.offset = offset;
            this.format = format;
        }
    }

    static final class Stream {
        final int binding;
        final int stride;
        final boolean instance;

        Stream(RGIVertexLayout.Attribute attribute) {
            binding = attribute.binding;
            stride = stride(attribute);
            instance = attribute.instanceSpan != 0;
        }

        Stream(int binding) {
            this.binding = binding;
            stride = 0;
            instance = false;
        }
    }

    VulkanVertexLayout(RGIVertexLayout.Attribute[] attributes) {
        this(attributes, Collections.emptyMap());
    }

    VulkanVertexLayout(RGIVertexLayout.Attribute[] attributes, Map<Integer, Integer> defaults) {
        this.attributes = attributes.clone();
        attributeStreams = new int[attributes.length];
        Set<Integer> locations = new HashSet<>();
        Set<VertexBuffer.Type> semantics = EnumSet.noneOf(VertexBuffer.Type.class);
        for (int i = 0; i < attributes.length; i++) {
            RGIVertexLayout.Attribute attribute = attributes[i];
            int componentSize = attribute.format.getComponentSize();
            if (!validComponents(attribute.components) || attribute.offset % componentSize != 0
                    || attribute.stride != 0 && ((long) attribute.offset + attribute.components * componentSize > attribute.stride
                    || attribute.stride % componentSize != 0)
                    || !semantics.add(attribute.semantic)) {
                throw new IllegalArgumentException("Invalid or duplicate vertex declaration");
            }
            if (attribute.instanceSpan > 1) {
                throw new UnsupportedOperationException("Instance divisors above one require a Vulkan extension");
            }
            int columns = attribute.components <= 4 ? 1 : attribute.components / 4;
            for (int column = 0; column < columns; column++) {
                int location = Math.addExact(attribute.location, column);
                if (!locations.add(location)) {
                    throw new IllegalArgumentException("Overlapping vertex attribute locations");
                }
                int components = Math.min(4, attribute.components);
                nativeAttributes.add(new NativeAttribute(location, attribute.binding,
                        Math.addExact(attribute.offset, column * 4 * componentSize),
                        format(attribute.format, components, attribute.normalized)));
            }
            int streamIndex = 0;
            while (streamIndex < streams.size() && streams.get(streamIndex).binding != attribute.binding) {
                streamIndex++;
            }
            if (streamIndex == streams.size()) {
                streams.add(new Stream(attribute));
            } else {
                Stream stream = streams.get(streamIndex);
                if (stream.stride != stride(attribute) || stream.instance != (attribute.instanceSpan != 0)) {
                    throw new IllegalArgumentException("Attributes sharing a binding require the same stride and input rate");
                }
            }
            attributeStreams[i] = streamIndex;
        }
        // Legacy GL supplies (0, 0, 0, 1) for a disabled vertex array. A
        // one-component zero is expanded the same way by Vulkan vertex fetch.
        // Share one zero-stride binding across all missing inputs and columns.
        int fallback = -1;
        for (Map.Entry<Integer, Integer> entry : defaults.entrySet()) {
            if (locations.contains(entry.getKey())) {
                continue;
            }
            if (fallback < 0) {
                fallback = streams.size();
                streams.add(new Stream(firstFreeBinding()));
            }
            nativeAttributes.add(new NativeAttribute(entry.getKey(), streams.get(fallback).binding, 0, entry.getValue()));
        }
        defaultStream = fallback;
    }

    private int firstFreeBinding() {
        Set<Integer> occupied = new HashSet<>();
        for (Stream stream : streams) {
            occupied.add(stream.binding);
        }
        int binding = 0;
        while (occupied.contains(binding)) {
            binding++;
        }
        return binding;
    }

    static int defaultFormat(String type) {
        if (type.startsWith("u")) {
            return VK_FORMAT_R32_UINT;
        }
        if (type.startsWith("i")) {
            return VK_FORMAT_R32_SINT;
        }
        return VK_FORMAT_R32_SFLOAT;
    }

    static boolean validComponents(int components) {
        // JME's legacy matrix attributes use consecutive vec4 locations.
        return components >= 1 && (components <= 4 || components <= 16 && components % 4 == 0);
    }

    private static int stride(RGIVertexLayout.Attribute attribute) {
        return attribute.stride == 0 ? attribute.components * attribute.format.getComponentSize() : attribute.stride;
    }

    private static int format(VertexBuffer.Format format, int components, boolean normalized) {
        int[] values;
        switch (format) {
            case Float:
                values = new int[]{VK_FORMAT_R32_SFLOAT, VK_FORMAT_R32G32_SFLOAT,
                    VK_FORMAT_R32G32B32_SFLOAT, VK_FORMAT_R32G32B32A32_SFLOAT};
                break;
            case Half:
                values = new int[]{VK_FORMAT_R16_SFLOAT, VK_FORMAT_R16G16_SFLOAT,
                    VK_FORMAT_R16G16B16_SFLOAT, VK_FORMAT_R16G16B16A16_SFLOAT};
                break;
            case Byte:
                values = normalized
                        ? new int[]{VK_FORMAT_R8_SNORM, VK_FORMAT_R8G8_SNORM, VK_FORMAT_R8G8B8_SNORM, VK_FORMAT_R8G8B8A8_SNORM}
                        : new int[]{VK_FORMAT_R8_SSCALED, VK_FORMAT_R8G8_SSCALED, VK_FORMAT_R8G8B8_SSCALED, VK_FORMAT_R8G8B8A8_SSCALED};
                break;
            case UnsignedByte:
                values = normalized
                        ? new int[]{VK_FORMAT_R8_UNORM, VK_FORMAT_R8G8_UNORM, VK_FORMAT_R8G8B8_UNORM, VK_FORMAT_R8G8B8A8_UNORM}
                        : new int[]{VK_FORMAT_R8_USCALED, VK_FORMAT_R8G8_USCALED, VK_FORMAT_R8G8B8_USCALED, VK_FORMAT_R8G8B8A8_USCALED};
                break;
            case Short:
                values = normalized
                        ? new int[]{VK_FORMAT_R16_SNORM, VK_FORMAT_R16G16_SNORM, VK_FORMAT_R16G16B16_SNORM, VK_FORMAT_R16G16B16A16_SNORM}
                        : new int[]{VK_FORMAT_R16_SSCALED, VK_FORMAT_R16G16_SSCALED, VK_FORMAT_R16G16B16_SSCALED, VK_FORMAT_R16G16B16A16_SSCALED};
                break;
            case UnsignedShort:
                values = normalized
                        ? new int[]{VK_FORMAT_R16_UNORM, VK_FORMAT_R16G16_UNORM, VK_FORMAT_R16G16B16_UNORM, VK_FORMAT_R16G16B16A16_UNORM}
                        : new int[]{VK_FORMAT_R16_USCALED, VK_FORMAT_R16G16_USCALED, VK_FORMAT_R16G16B16_USCALED, VK_FORMAT_R16G16B16A16_USCALED};
                break;
            default:
                // GL's current explicit contract converts integer storage to float inputs.
                // A UINT/SINT Vulkan format would silently change that contract.
                throw new UnsupportedOperationException("Unsupported floating vertex conversion from " + format);
        }
        return values[components - 1];
    }
}
