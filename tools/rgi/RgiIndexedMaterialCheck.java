/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.asset.AssetInfo;
import com.jme3.asset.AssetKey;
import com.jme3.asset.AssetLocator;
import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.system.JmeSystem;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.Texture3D;
import com.jme3.texture.TextureArray;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.image.ColorSpace;
import com.jme3.ui.Picture;
import com.jme3.util.BufferUtils;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A native Vulkan regression. The two draws share one shader and select different
 * textures. A second material samples all five supported view/comparison types
 * in one draw. The output must stay correct through sampler, texture and pixel edits.
 * <pre>{@code
 * // 第一步：使用引擎和 Vulkan 模块类路径编译，设备需支持描述符索引。
 * javac --release 17 -cp <classpath> -d build/index-check tools/rgi/RgiIndexedMaterialCheck.java
 * // 第二步：同一线程创建并销毁设备，检查稳定帧没有新增描述符写入。
 * java -Djme.vulkan.retainedGeometry=true -Djme.vulkan.preparedDrawDiagnostics=true
 *      -cp "build/index-check;<classpath>" com.jme3.renderer.vulkan.RgiIndexedMaterialCheck
 * // 第三步：分别加 -Djme.vulkan.recordingThreads=0 或 -Djme.vulkan.bindlessTextures=false 重跑。
 * }</pre>
 */
public final class RgiIndexedMaterialCheck {
    private static final int RED = 0xff0000;
    private static final int GREEN = 0x00ff00;
    private static final int BLUE = 0x0000ff;
    private static final int WHITE = 0xffffff;

    /** Test-only material assets. The ordinary material loader owns all declarations. */
    public static final class TypedAssets implements AssetLocator {
        @Override
        public void setRootPath(String path) {
            // The three test assets live in memory.
        }

        @Override
        public AssetInfo locate(AssetManager manager, AssetKey key) {
            String source = switch (key.getName()) {
                case "IndexedCheck.j3md" -> """
                    MaterialDef IndexedCheck {
                        MaterialParameters {
                            Texture2D Color
                            TextureCubeMap Environment
                            TextureArray Layers
                            Texture3D Volume
                            Texture2D Compare
                        }
                        Technique {
                            VertexShader GLSL150: IndexedCheck.vert
                            FragmentShader GLSL150: IndexedCheck.frag
                            WorldParameters {
                                WorldViewProjectionMatrix
                            }
                        }
                    }
                    """;
                case "IndexedCheck.vert" -> """
                    uniform mat4 g_WorldViewProjectionMatrix;
                    in vec3 inPosition;
                    void main() {
                        gl_Position = g_WorldViewProjectionMatrix * vec4(inPosition, 1.0);
                    }
                    """;
                case "IndexedCheck.frag" -> """
                    uniform sampler2D m_Color;
                    uniform samplerCube m_Environment;
                    uniform sampler2DArray m_Layers;
                    uniform sampler3D m_Volume;
                    uniform sampler2DShadow m_Compare;
                    out vec4 color;
                    void main() {
                        vec3 rgb = vec3(texture(m_Environment, vec3(1, 0, 0)).r,
                                texture(m_Layers, vec3(0.5, 0.5, 1.0)).g,
                                texture(m_Volume, vec3(0.5, 0.5, 0.75)).b);
                        float visible = texture(m_Compare, vec3(0.5));
                        color = vec4(texture(m_Color, vec2(0.5)).rgb * rgb * visible, 1.0);
                    }
                    """;
                default -> null;
            };
            if (source == null) {
                return null;
            }
            return new AssetInfo(manager, key) {
                @Override
                public InputStream openStream() {
                    return new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8));
                }
            };
        }
    }

    private static Texture2D image(int rgb) {
        ByteBuffer data = BufferUtils.createByteBuffer(4);
        data.put((byte) (rgb >> 16)).put((byte) (rgb >> 8)).put((byte) rgb).put((byte) 255).flip();
        Texture2D texture = new Texture2D(new Image(Image.Format.RGBA8, 1, 1, data, ColorSpace.Linear));
        texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        return texture;
    }

    private static Picture quad(AssetManager assets, int x, Texture2D image) {
        Picture quad = new Picture("textured quad");
        quad.setWidth(8);
        quad.setHeight(8);
        quad.setPosition(x, 0);
        Material material = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setTexture("ColorMap", image);
        material.getAdditionalRenderState().setDepthTest(false);
        material.getAdditionalRenderState().setDepthWrite(false);
        material.setBindlessTextures(true);
        quad.setMaterial(material);
        quad.updateGeometricState();
        return quad;
    }

    private static void check(RenderManager manager, Picture left, Picture right, int first, int second) {
        Renderer renderer = manager.getRenderer();
        renderer.clearBuffers(true, false, false);
        manager.renderGeometry(left);
        manager.renderGeometry(right);
        ByteBuffer pixels = BufferUtils.createByteBuffer(16 * 8 * 4);
        renderer.readFrameBufferWithFormat(null, pixels, Image.Format.RGBA8);
        for (int i = 0; i < pixels.capacity(); i += 4) {
            int expected = i / 4 % 16 < 8 ? first : second;
            int pixel = (pixels.get(i) & 255) << 16 | (pixels.get(i + 1) & 255) << 8 | pixels.get(i + 2) & 255;
            if (pixel != expected) {
                throw new AssertionError("At pixel " + i / 4 + " got " + Integer.toHexString(pixel)
                        + " expected " + Integer.toHexString(expected));
            }
        }
        renderer.postFrame();
    }

    private static void checkTyped(VulkanDrv device, AssetManager assets, RenderManager manager,
            Picture left, Picture right, boolean diagnostics) {
        assets.registerLocator("", TypedAssets.class);
        Material material = new Material(assets, "IndexedCheck.j3md");
        ByteBuffer red = image(RED).getImage().getData(0);
        TextureCubeMap cube = new TextureCubeMap(new Image(Image.Format.RGBA8, 1, 1, 6,
                new ArrayList<>(Collections.nCopies(6, red)), ColorSpace.Linear));
        TextureArray layers = new TextureArray(List.of(image(0).getImage(), image(GREEN).getImage()));
        ByteBuffer voxels = BufferUtils.createByteBuffer(8);
        voxels.put(image(0).getImage().getData(0)).put(image(BLUE).getImage().getData(0)).flip();
        Texture3D volume = new Texture3D(new Image(Image.Format.RGBA8, 1, 1, 2,
                new ArrayList<>(List.of(voxels)), ColorSpace.Linear));
        ByteBuffer depth = BufferUtils.createByteBuffer(4);
        depth.putFloat(0.75f).flip();
        Texture2D compare = new Texture2D(new Image(Image.Format.Depth32F, 1, 1, depth, ColorSpace.Linear));
        compare.setShadowCompareMode(Texture.ShadowCompareMode.LessOrEqual);
        for (Texture texture : List.of(cube, layers, volume, compare)) {
            texture.setMagFilter(Texture.MagFilter.Nearest);
            texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        }
        material.setTexture("Color", image(WHITE));
        material.setTexture("Environment", cube);
        material.setTexture("Layers", layers);
        material.setTexture("Volume", volume);
        material.setTexture("Compare", compare);
        material.getAdditionalRenderState().setDepthTest(false);
        material.getAdditionalRenderState().setDepthWrite(false);
        left.setMaterial(material);
        right.setMaterial(material);
        check(manager, left, right, WHITE, WHITE);
        VulkanTextureTable table = device.textureTable();
        long writes = table == null ? 0 : table.writes();
        material.setBindlessTextures(true);
        for (int i = 0; i < 8; i++) {
            check(manager, left, right, WHITE, WHITE);
        }
        if (diagnostics && table != null && table.writes() - writes != 5) {
            throw new AssertionError("Expected five typed table entries, got " + (table.writes() - writes));
        }
        compare.setShadowCompareMode(Texture.ShadowCompareMode.GreaterOrEqual);
        check(manager, left, right, 0, 0);
        compare.setShadowCompareMode(Texture.ShadowCompareMode.LessOrEqual);
        material.setTexture("Layers", new TextureArray(List.of(image(GREEN).getImage(), image(0).getImage())));
        check(manager, left, right, RED | BLUE, RED | BLUE);
        material.setBindlessTextures(false);
        check(manager, left, right, RED | BLUE, RED | BLUE);
    }

    public static void main(String[] args) {
        boolean diagnostics = Boolean.getBoolean("jme.vulkan.preparedDrawDiagnostics");
        VulkanDrv device = new VulkanDrv();
        try {
            Renderer renderer = device.RGICreateRenderer();
            renderer.initialize();
            boolean enabled = Boolean.parseBoolean(System.getProperty("jme.vulkan.bindlessTextures", "true"));
            if (renderer.getCaps().contains(Caps.BindlessTextureIndices) != enabled) {
                throw new AssertionError("Unexpected descriptor indexing support");
            }
            FrameBuffer main = new FrameBuffer(16, 8, 1);
            main.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
            device.setDefaultFrameBuffer(main);
            RenderManager manager = new RenderManager(renderer);
            manager.setCamera(new Camera(16, 8), true);
            AssetManager assets = JmeSystem.newAssetManager(JmeSystem.getPlatformAssetConfigURL());
            Texture2D red = image(RED);
            Texture2D green = image(GREEN);
            Picture left = quad(assets, 0, red);
            Picture right = quad(assets, 8, green);
            check(manager, left, right, RED, GREEN);
            for (int i = 0; i < 64; i++) {
                check(manager, left, right, RED, GREEN);
            }
            if (enabled && device.textureTable().writes() != (diagnostics ? 2 : 0)) {
                throw new AssertionError("Expected exactly two stable table writes");
            }
            left.getMaterial().setTexture("ColorMap", green);
            right.getMaterial().setTexture("ColorMap", red);
            check(manager, left, right, GREEN, RED);
            green.setMagFilter(Texture.MagFilter.Nearest);
            check(manager, left, right, GREEN, RED);
            if (enabled && device.textureTable().writes() != (diagnostics ? 3 : 0)) {
                throw new AssertionError("Sampler replacement did not update just its slot");
            }
            green.getImage().getData(0).put(1, (byte) 0).put(2, (byte) 255);
            green.getImage().setUpdateNeeded();
            check(manager, left, right, BLUE, RED);
            left.getMaterial().setBindlessTextures(false);
            check(manager, left, right, BLUE, RED);
            left.getMaterial().setBindlessTextures(true);
            check(manager, left, right, BLUE, RED);
            checkTyped(device, assets, manager, left, right, diagnostics);
            System.out.println("INDEXED_MATERIAL_PASS enabled=" + enabled + " diagnostics=" + diagnostics + " writes="
                    + (enabled ? device.textureTable().writes() : 0));
            renderer.deleteFrameBuffer(main);
            renderer.cleanup();
        } finally {
            device.RGICloseResourceCommands();
        }
    }
}
