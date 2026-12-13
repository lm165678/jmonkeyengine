/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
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
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.material.RenderState;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.*;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * S3TC/RGTC supplied-mip native sampling, with CPU endpoint/alpha oracles and
 * exact two-backend images. Requires GL4.3 with S3TC/RGTC and Vulkan BC support.
 * Inline GLSL is a diagnostic; applications normally load DDS through Material.
 * No controls, SDK launch or FPS measurement. BC6/7 are not covered by this fixture.
 * <pre>{@code
 * // 第一步：用 examples runtimeClasspath 运行独立验证。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGICompressedTextures --verify
 * // 第二步：普通项目通过 AssetManager 加载包含 mip 链的 DDS，并配置材质。
 * Texture texture = assetManager.loadTexture("Textures/Surface.dds");
 * texture.setMinFilter(Texture.MinFilter.Trilinear);
 * material.setTexture("BaseColorMap", texture);
 * // 第三步：纹理的颜色空间由资产语义决定；后端使用相同的采样转换。
 * renderer.setLinearizeSrgbImages(true);
 * // 第四步：设备线程停止使用后释放图像；不要在在途提交中覆写源数据。
 * renderer.deleteImage(texture.getImage());
 * renderer.postFrame();
 * }</pre>
 * Vulkan compressed mip filtering requires supplied mip levels; runtime BC
 * encoding, compressed subregion updates and 3D BC textures remain unsupported.
 * Outputs: build/rgi-compressed-textures, overridable with rgi.compressed.output.
 */
public final class TestRGICompressedTextures extends SimpleApplication {
    private static final Image.Format[] FORMATS = {Image.Format.DXT1, Image.Format.DXT1A, Image.Format.DXT3,
        Image.Format.DXT5, Image.Format.RGTC1, Image.Format.SIGNED_RGTC1, Image.Format.RGTC2, Image.Format.SIGNED_RGTC2};

    public static void main(String[] args) {
        TestRGICompressedTextures app = new TestRGICompressedTextures();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setResolution(32, 32);
        settings.setVSync(false);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        RGIInterface device = null;
        try {
            getSceneServices().setEnabled(false);
            device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            Renderer backend = (Renderer) device.getClass().getMethod("RGICreateRenderer").invoke(device);
            Path output = Path.of(System.getProperty("rgi.compressed.output", "build/rgi-compressed-textures"));
            Files.createDirectories(output);
            List<byte[]> reference = verify(renderer, "opengl", output);
            List<byte[]> actual = verify(backend, "vulkan", output);
            if (reference.size() != actual.size()) {
                throw new AssertionError("Compressed result count differs");
            }
            for (int i = 0; i < actual.size(); i++) {
                if (!Arrays.equals(reference.get(i), actual.get(i))) {
                    throw new AssertionError("Compressed sampling differs at case " + i);
                }
            }
            System.out.println("RGI_COMPRESSED_TEXTURES_OK cases=" + actual.size() + " exact=true cpuOracle=true");
            stop();
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        } finally {
            if (device != null) {
                device.RGICloseResourceCommands();
            }
        }
    }

    private static List<byte[]> verify(Renderer backend, String name, Path output) throws Exception {
        List<byte[]> results = new ArrayList<>();
        backend.setLinearizeSrgbImages(true);
        Shader shader = new Shader();
        shader.addSource(Shader.ShaderType.Vertex, "Compressed.vert",
                "in vec3 inPosition; void main(){gl_Position=vec4(inPosition.xy*2-1,0,1);}", "", "GLSL430");
        shader.addSource(Shader.ShaderType.Fragment, "Compressed.frag",
                "uniform sampler2D m_Texture; uniform float m_Level; out vec4 result;"
                + "void main(){result=textureLod(m_Texture,gl_FragCoord.xy/16.0,m_Level);}", "", "GLSL430");
        FrameBuffer target = new FrameBuffer(16, 16, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        RenderState state = new RenderState();
        state.setDepthTest(false);
        state.setDepthWrite(false);
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        Mesh quad = new Quad(1, 1);
        for (int formatIndex = 0; formatIndex < FORMATS.length; formatIndex++) {
            Image.Format format = FORMATS[formatIndex];
            for (int srgb = 0; srgb < (formatIndex < 4 ? 2 : 1); srgb++) {
                int blockBytes = format.getBitsPerPixel() * 2;
                ByteBuffer source = BufferUtils.createByteBuffer(7 * blockBytes);
                for (int level = 0; level < 4; level++) {
                    for (int block = 0; block < (level == 0 ? 4 : 1); block++) {
                        source.put(block(formatIndex, level, blockBytes));
                    }
                }
                source.flip();
                Image image = new Image(format, 8, 8, source, srgb == 0 ? ColorSpace.Linear : ColorSpace.sRGB);
                image.setMipMapSizes(new int[]{4 * blockBytes, blockBytes, blockBytes, blockBytes});
                Texture2D texture = new Texture2D(image);
                texture.setMinFilter(Texture.MinFilter.NearestNearestMipMap);
                texture.setMagFilter(Texture.MagFilter.Nearest);
                for (int level = 0; level < 4; level++) {
                    backend.setFrameBuffer(target);
                    backend.setViewPort(0, 0, 16, 16);
                    backend.setTexture(0, texture);
                    shader.getUniform("m_Texture").setValue(VarType.Int, 0);
                    shader.getUniform("m_Level").setValue(VarType.Float, (float) level);
                    backend.prepareRenderState(state);
                    backend.prepareShader(shader);
                    backend.renderMesh(quad, 0, 1, null);
                    ByteBuffer readback = BufferUtils.createByteBuffer(16 * 16 * 4);
                    backend.readFrameBuffer(target, readback);
                    byte[] pixels = new byte[readback.remaining()];
                    readback.get(pixels);
                    int[] expected = expected(formatIndex, level);
                    for (int i = 0; i < pixels.length; i++) {
                        if ((pixels[i] & 255) != expected[i % 4]) {
                            throw new AssertionError("Compressed CPU mismatch: " + name + " " + format + " srgb=" + srgb + " level=" + level + " byte=" + i);
                        }
                    }
                    results.add(pixels);
                    Files.write(output.resolve(name + "-" + format + "-" + srgb + "-" + level + ".rgba"), pixels);
                    backend.postFrame();
                }
                backend.deleteImage(image);
                backend.postFrame();
            }
        }
        backend.setFrameBuffer(null);
        backend.deleteFrameBuffer(target);
        backend.deleteShader(shader);
        for (VertexBuffer buffer : quad.getBufferList()) {
            backend.deleteBuffer(buffer);
        }
        backend.postFrame();
        return results;
    }

    private static byte[] block(int format, int level, int size) {
        ByteBuffer data = ByteBuffer.allocate(size).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        if (format >= 4) {
            boolean signed = format == 5 || format == 7;
            data.put(0, (byte) (level % 2 == 0 ? signed ? 127 : 255 : signed ? -127 : 0));
            if (format >= 6) {
                data.put(8, (byte) (level == 2 ? signed ? -127 : 0 : signed ? 127 : 255));
            }
        } else {
            int offset = format >= 2 ? 8 : 0;
            if (format == 2) {
                for (int i = 0; i < 8; i++) {
                    data.put(i, (byte) 0x55);
                }
            } else if (format == 3) {
                data.put(0, (byte) 85);
                data.put(1, (byte) 170);
            }
            data.putShort(offset, (short) (level % 3 == 0 ? 0xf800 : level % 3 == 1 ? 0x07e0 : 0x001f));
            if (format == 1 && level % 2 == 1) {
                data.putShort(0, (short) 0).putShort(2, (short) 0xffff).putInt(4, -1);
            }
        }
        return data.array();
    }

    private static int[] expected(int format, int level) {
        if (format >= 4) {
            return new int[]{level % 2 == 0 ? 255 : 0, format >= 6 && level != 2 ? 255 : 0, 0, 255};
        }
        if (format == 1 && level % 2 == 1) {
            return new int[4];
        }
        return new int[]{level % 3 == 0 ? 255 : 0, level % 3 == 1 ? 255 : 0, level % 3 == 2 ? 255 : 0, format >= 2 ? 85 : 255};
    }
}
