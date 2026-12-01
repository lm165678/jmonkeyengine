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
package com.jme3.texture.plugins.ktx;

import com.jme3.asset.AssetInfo;
import com.jme3.asset.AssetLoader;
import com.jme3.asset.TextureKey;
import com.jme3.export.binary.ByteUtils;
import com.jme3.renderer.Caps;
import com.jme3.renderer.opengl.GLExt;
import com.jme3.renderer.opengl.GLImageFormat;
import com.jme3.renderer.opengl.GLImageFormats;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import com.jme3.util.LittleEndien;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;

/**
 *
 * A KTX file loader
 * KTX file format is an image container defined by the Khronos group
 * See specs here https://www.khronos.org/opengles/sdk/tools/KTX/file_format_spec/
 * 
 * Loads uncompressed 2D, cube, 3D or 2D array data. The key must identify
 * the texture type, which the J3MD and J3M loaders set from the parameter.
 *
 * <pre>
 * 第一步：将 KTX 1 文件放到项目的资产目录。
 * 第二步：在 MaterialParameters 中声明 TextureArray Layers : "Textures/Layers.ktx"
 * 或 Texture3D Density : "Textures/Density.ktx"，再用普通 Material 构造方式加载材质。
 * 直接加载纹理时，对 TextureKey 调用 setTextureTypeHint，指定对应的类型。
 * </pre>
 * 
 * @author Nehon
 */
public class KTXLoader implements AssetLoader {
    
    private final static byte[] fileIdentifier = {
        (byte) 0xAB, (byte) 0x4B, (byte) 0x54, (byte) 0x58, (byte) 0x20, (byte) 0x31, (byte) 0x31, (byte) 0xBB, (byte) 0x0D, (byte) 0x0A, (byte) 0x1A, (byte) 0x0A
    };

    @Override
    public Object load(AssetInfo info) throws IOException {
        if (!(info.getKey() instanceof TextureKey)) {
            throw new IllegalArgumentException("Texture assets must be loaded using a TextureKey");
        }
        TextureKey key = (TextureKey) info.getKey();
        try (InputStream stream = info.openStream()) {
            return load(stream, key);
        }
    }

    private static Image load(InputStream stream, TextureKey key) throws IOException {
        byte[] identifier = new byte[fileIdentifier.length];
        ByteUtils.readFully(stream, identifier);
        if (!Arrays.equals(identifier, fileIdentifier)) {
            throw new IOException("Expected an uncompressed KTX 1 texture: " + key.getName());
        }

        DataInput in = new DataInputStream(stream);
        int endianness = in.readInt();
        if (endianness == 0x01020304) {
            in = new LittleEndien(stream);
        } else if (endianness != 0x04030201) {
            throw new IOException("Invalid KTX endianness");
        }

        int glType = in.readInt();
        int componentBytes = in.readInt();
        int glFormat = in.readInt();
        int glInternalFormat = in.readInt();
        in.readInt(); // Base internal format.
        int width = in.readInt();
        int height = in.readInt();
        int pixelDepth = in.readInt();
        int arrayElements = in.readInt();
        int faces = in.readInt();
        int mipLevels = Math.max(1, in.readInt());
        int metadataBytes = in.readInt();

        // Older jME KTXWriter files used 1 for absent array and depth dimensions.
        boolean legacy = pixelDepth >= 1 && arrayElements >= 1;
        boolean volume = pixelDepth > 1 || pixelDepth == 1 && arrayElements == 0;
        boolean array = arrayElements > 1 || arrayElements == 1 && pixelDepth == 0;
        if (width <= 0 || height <= 0 || pixelDepth < 0 || arrayElements < 0
                || faces != 1 && faces != 6 || faces == 6 && (volume || array) || volume && array
                || metadataBytes < 0 || mipLevels > 32 - Integer.numberOfLeadingZeros(
                        Math.max(Math.max(width, height), pixelDepth))) {
            throw new IOException("Unsupported KTX dimensions: " + key.getName());
        }
        Texture.Type type = volume ? Texture.Type.ThreeDimensional
                : array ? Texture.Type.TwoDimensionalArray
                : faces == 6 ? Texture.Type.CubeMap : Texture.Type.TwoDimensional;
        if (key.getTextureTypeHint() != type) {
            throw new IOException("KTX texture is " + type + ", expected " + key.getTextureTypeHint() + ": " + key.getName());
        }

        Image.Format format = getImageFormat(glFormat, glInternalFormat, glType);
        if (format == null || format.isCompressed() || componentBytes != 1 && componentBytes != 2 && componentBytes != 4) {
            throw new IOException("Unsupported KTX pixel format: " + key.getName());
        }
        int bytesPerPixel = format.getBitsPerPixel() / 8;
        int layers = array ? arrayElements : faces;
        int depth = Math.max(1, pixelDepth);
        int[] mipSizes = new int[mipLevels];
        int bufferSize = 0;
        for (int mip = 0; mip < mipLevels; mip++) {
            int sliceSize = Math.multiplyExact(Math.max(1, width >> mip), Math.max(1, height >> mip));
            mipSizes[mip] = Math.multiplyExact(Math.multiplyExact(sliceSize, bytesPerPixel), Math.max(1, depth >> mip));
            bufferSize = Math.addExact(bufferSize, mipSizes[mip]);
        }

        String orientation = readOrientation(in, metadataBytes);
        boolean flipY = key.isFlipY() ^ orientation.contains("T=d");
        boolean reverseDepth = orientation.contains("R=i");
        boolean swapBytes = componentBytes > 1
                && ByteOrder.nativeOrder() != (endianness == 0x01020304 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        ArrayList<ByteBuffer> data = new ArrayList<>(layers);
        for (int layer = 0; layer < layers; layer++) {
            data.add(BufferUtils.createByteBuffer(bufferSize));
        }

        int offset = 0;
        for (int mip = 0; mip < mipLevels; mip++) {
            int mipHeight = Math.max(1, height >> mip);
            int mipDepth = Math.max(1, depth >> mip);
            int rowBytes = Math.multiplyExact(Math.max(1, width >> mip), bytesPerPixel);
            int rowPadding = legacy ? 0 : (4 - rowBytes % 4) % 4;
            byte[] row = new byte[rowBytes];
            in.readInt(); // Legacy files write a slice size. Dimensions determine the payload.
            for (ByteBuffer layer : data) {
                ByteBuffer destination = layer.duplicate();
                for (int slice = 0; slice < mipDepth; slice++) {
                    int z = reverseDepth ? mipDepth - 1 - slice : slice;
                    for (int y = 0; y < mipHeight; y++) {
                        int targetY = flipY ? mipHeight - 1 - y : y;
                        in.readFully(row);
                        if (swapBytes) {
                            swapComponents(row, componentBytes);
                        }
                        destination.position(offset + (z * mipHeight + targetY) * rowBytes);
                        destination.put(row);
                        ByteUtils.skipFully(in, rowPadding);
                    }
                }
            }
            if (legacy) {
                int sliceSize = rowBytes * mipHeight;
                ByteUtils.skipFully(in, (4 - sliceSize % 4) % 4);
            }
            offset += mipSizes[mip];
        }

        ColorSpace colorSpace = legacy || glInternalFormat == GLExt.GL_SRGB8_EXT
                || glInternalFormat == GLExt.GL_SRGB8_ALPHA8_EXT ? ColorSpace.sRGB : ColorSpace.Linear;
        return new Image(format, width, height, depth, data, mipLevels > 1 ? mipSizes : null, colorSpace);
    }

    private static String readOrientation(DataInput in, int bytes) throws IOException {
        String orientation = "";
        while (bytes > 0) {
            int size = in.readInt();
            int padding = (4 - size % 4) % 4;
            if (size < 1 || size > bytes - 4 - padding) {
                throw new IOException("Invalid KTX metadata size");
            }
            byte[] value = new byte[size];
            in.readFully(value);
            String[] tokens = new String(value, StandardCharsets.US_ASCII).split("\\x00", 3);
            if (tokens.length >= 2 && "KTXorientation".equals(tokens[0])) {
                orientation = tokens[1];
            }
            ByteUtils.skipFully(in, padding);
            bytes -= 4 + size + padding;
        }
        return orientation;
    }

    private static void swapComponents(byte[] row, int componentBytes) {
        for (int i = 0; i < row.length; i += componentBytes) {
            for (int j = 0; j < componentBytes / 2; j++) {
                int opposite = i + componentBytes - 1 - j;
                byte first = row[i + j];
                row[i + j] = row[opposite];
                row[opposite] = first;
            }
        }
    }

    /**
     * returns the JME image format from gl formats and types.
     * @param glFormat
     * @param glInternalFormat
     * @param glType
     * @return 
     */
    private static Image.Format getImageFormat(int glFormat, int glInternalFormat, int glType) {
        EnumSet<Caps> caps = EnumSet.allOf(Caps.class);
        GLImageFormat[][] formats = GLImageFormats.getFormatsForCaps(caps);
        for (GLImageFormat[] format : formats) {
            for (int j = 0; j < format.length; j++) {
                GLImageFormat glImgFormat = format[j];
                if (glImgFormat != null) {
                    if (glImgFormat.format == glFormat && glImgFormat.dataType == glType) {
                        if (glFormat == glInternalFormat || glImgFormat.internalFormat == glInternalFormat) {
                            return Image.Format.values()[j];
                        }
                    }
                }
            }
        }
        return null;
    }

}
