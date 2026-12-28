package com.jme3.renderer.fog;

import com.jme3.material.MaterialParams;
import com.jme3.renderer.rgi.RGIBarrier;

import com.jme3.asset.AssetManager;
import com.jme3.light.DirectionalLight;
import com.jme3.light.Light;
import com.jme3.light.LightList;
import com.jme3.light.PointLight;
import com.jme3.light.SpotLight;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.post.WorldSettings;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Caps;
import com.jme3.renderer.Limits;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.RendererException;
import com.jme3.renderer.TextureUnitException;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.scene.control.FogVolume;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shadow.ShadowManager;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture3D;
import com.jme3.texture.TextureImage;
import com.jme3.texture.image.ColorSpace;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;

/** Owns one viewport's froxel grid and its history. Called by RenderManager on the render thread. */
public final class VolumetricFogRenderer implements AutoCloseable {
    private static final int TILE = 8;
    private static final int IMAGE_AND_TEXTURE_BARRIER = RGIBarrier.STORAGE_IMAGE | RGIBarrier.SAMPLED_TEXTURE;
    private static final String MATERIAL_PATH = "Common/MatDefs/VolumetricFog/";

    private final Material injection;
    private final Material integration;
    private final Material composite;
    private final Geometry quad = new Geometry("VolumetricFogComposite", new Quad(1, 1));
    private final LightList noLights = new LightList(null);
    private final BufferObject data = new BufferObject();
    private final FogVolumeCatalog volumeCatalog = new FogVolumeCatalog();
    private final ArrayList<Light> directionalLights = new ArrayList<>();
    private final ArrayList<Light> localLights = new ArrayList<>();
    private final Matrix4f inverseProjection = new Matrix4f();
    private final Matrix4f volumeTransform = new Matrix4f();
    private final Matrix4f previousProjection = new Matrix4f();
    private final Matrix4f previousStableProjection = new Matrix4f();
    private final Vector4f depthRow = new Vector4f();
    private final Vector4f previousDepthRow = new Vector4f();
    private final Vector4f global = new Vector4f();
    private final Vector4f viewportRect = new Vector4f();
    private final Vector2f depthRange = new Vector2f();
    private final Vector2f height = new Vector2f();
    private final Vector3f grid = new Vector3f();
    private final Vector3f center = new Vector3f();
    private final Vector3f corner = new Vector3f();
    private final Vector3f projected = new Vector3f();
    private final Vector3f jitter = new Vector3f();
    private final ColorRGBA color = new ColorRGBA();
    private final Texture3D[] injected = new Texture3D[2];
    private final TextureImage[] injectionImages = new TextureImage[2];
    private Texture3D integrated;
    private TextureImage integratedImage;
    private float[] packed = new float[512];
    private final TileLists lightTiles = new TileLists();
    private final TileLists volumeTiles = new TileLists();
    private int cursor;
    private int volumeCount;
    private int columns;
    private int rows;
    private int packingWidth;
    private int packingHeight;
    private int frame;
    private int previousSignature;
    private int writeIndex;
    private boolean anyShadows;
    private boolean historyValid;
    private boolean prepared;

    public VolumetricFogRenderer(AssetManager assets) {
        injection = new Material(assets, MATERIAL_PATH + "Injection.j3md");
        integration = new Material(assets, MATERIAL_PATH + "Integration.j3md");
        composite = new Material(assets, MATERIAL_PATH + "Composite.j3md");
        RenderState state = composite.getAdditionalRenderState();
        state.setBlendMode(RenderState.BlendMode.Custom);
        state.setCustomBlendFactors(RenderState.BlendFunc.One, RenderState.BlendFunc.Src_Alpha,
                RenderState.BlendFunc.Zero, RenderState.BlendFunc.One);
        quad.setMaterial(composite);
        injection.setShaderStorageBufferObject("FogData", data);
    }

    /**
     * Checks compute, storage-buffer and half-float target support independently
     * of the graphics API. The OpenGL43 marker remains accepted for older GL
     * capability providers. This check does not change fog shading or quality.
     *
     * <pre>{@code
     * // 第一步：在应用线程检查实际后端能力，无需伪造 OpenGL 版本标志。
     * if (VolumetricFogRenderer.isSupported(renderer)) {
     *     // 第二步：使用原有 WorldSettings 配置；关闭时恢复原有开关即可。
     *     worldSettings.setVolumetricFogEnabled(true);
     * }
     * }</pre>
     * @param renderer the active backend facade
     * @return whether the existing fog pipeline can use this backend
     */
    public static boolean isSupported(Renderer renderer) {
        var caps = renderer.getCaps();
        return (caps.contains(Caps.ComputeShader) || caps.contains(Caps.OpenGL43))
                && caps.contains(Caps.ShaderStorageBufferObject)
                && caps.contains(Caps.HalfFloatColorBufferRGBA);
    }

    public boolean hasMedia(ViewPort viewport, WorldSettings settings) {
        Camera camera = viewport.getCamera();
        float near = Math.max(0.001f, camera.getFrustumNear());
        float far = Math.min(camera.getFrustumFar(), settings.getVolumetricFogMaxDistance());
        if (far > near) {
            if (settings.getVolumetricFogDensity() > 0f) {
                return true;
            }
            for (FogVolume volume : volumeCatalog.refresh(viewport.getScenes())) {
                if (visibleVolume(volume, camera, near, far)) {
                    return true;
                }
            }
        }
        historyValid = false;
        prepared = false;
        return false;
    }

    public void prepare(RenderManager manager, ViewPort viewport, WorldSettings settings, ShadowManager shadows) {
        prepared = false;
        Camera camera = viewport.getCamera();
        float near = Math.max(0.001f, camera.getFrustumNear());
        float far = Math.min(camera.getFrustumFar(), settings.getVolumetricFogMaxDistance());
        if (far <= near || viewport.getVolumetricFogSceneDepth() == null) {
            historyValid = false;
            return;
        }
        int pixelWidth = Math.max(1, Math.round(viewport.getRenderTargetWidth()
                * (camera.getViewPortRight() - camera.getViewPortLeft())));
        int pixelHeight = Math.max(1, Math.round(viewport.getRenderTargetHeight()
                * (camera.getViewPortTop() - camera.getViewPortBottom())));
        // Keep the cost bounded as the display resolution grows. The volume is
        // sampled using full-resolution scene depth during compositing.
        int step = settings.getVolumetricFogGridPixelSize();
        if (step == 0) {
            step = Math.max(12, Math.max(divide(pixelWidth, 192), divide(pixelHeight, 108)));
        } else {
            step = Math.max(step, divide(Math.max(pixelWidth, pixelHeight), 512));
        }
        int slices = settings.getVolumetricFogGridSizeZ();
        int width = divide(pixelWidth, step);
        int heightPixels = divide(pixelHeight, step);
        columns = divide(width, TILE);
        rows = divide(heightPixels, TILE);
        packingWidth = width;
        packingHeight = heightPixels;
        lightTiles.reset(columns * rows);
        volumeTiles.reset(columns * rows);
        cursor = 0;
        volumeCount = 0;
        for (FogVolume volume : volumeCatalog.refresh(viewport.getScenes())) {
            if (visibleVolume(volume, camera, near, far)) {
                packVolume(volume);
            }
        }
        if (volumeCount == 0 && settings.getVolumetricFogDensity() == 0f) {
            historyValid = false;
            return;
        }

        directionalLights.clear();
        localLights.clear();
        shadows.forEachSceneLight(this::collectLight);
        anyShadows = false;
        for (Light light : directionalLights) {
            DirectionalLight directional = (DirectionalLight) light;
            packLight(light, Vector3f.ZERO, directional.getDirection(), 0, 0, 0, 0, shadows);
        }
        boolean directionalShadows = anyShadows;
        int lightIndex = directionalLights.size();
        for (Light light : localLights) {
            if (light instanceof PointLight) {
                PointLight point = (PointLight) light;
                if (!binLight(camera, point.getPosition(), point.getRadius(), near, far, lightIndex)) {
                    continue;
                }
                packLight(light, point.getPosition(), Vector3f.ZERO, point.getRadius(), 1, 0, 0, shadows);
            } else {
                SpotLight spot = (SpotLight) light;
                if (!binLight(camera, spot.getPosition(), spot.getSpotRange(), near, far, lightIndex)) {
                    continue;
                }
                packLight(light, spot.getPosition(), spot.getDirection(), spot.getSpotRange(), 2,
                        (float) Math.cos(spot.getSpotInnerAngle()), (float) Math.cos(spot.getSpotOuterAngle()),
                        shadows);
            }
            lightIndex++;
        }

        settings.getVolumetricFogColor(color);
        global.set(color.r, color.g, color.b, settings.getVolumetricFogDensity());
        height.set(settings.getVolumetricFogBaseHeight(), settings.getVolumetricFogHeightFalloff());
        depthRange.set(near, far);
        int signature = signature(settings, camera.isParallelProjection());
        int tileOffset = cursor / 4;
        packTiles();
        long bytes = (long) cursor * Float.BYTES;
        if (bytes > manager.getRenderer().getLimits().get(Limits.ShaderStorageBufferObjectMaxBlockSize)) {
            historyValid = false;
            return;
        }
        upload();
        ensureTextures(width, heightPixels, slices);
        Matrix4f projection = camera.getViewProjectionMatrix();
        inverseProjection.set(projection).invertLocal();
        Matrix4f view = camera.getViewMatrix();
        depthRow.set(-view.m20, -view.m21, -view.m22, -view.m23);
        setView(injection, camera);
        setView(integration, camera);
        setView(composite, camera);
        boolean useHistory = (anyShadows || lightIndex > directionalLights.size())
                && historyValid && signature == previousSignature;
        if (useHistory) {
            int sample = frame++ % 8 + 1;
            jitter.set(radicalInverse(sample, 2), radicalInverse(sample, 3), radicalInverse(sample, 5));
        } else {
            frame = 0;
            jitter.set(0.5f, 0.5f, 0.5f);
        }
        TextureImage writeImage = injectionImages[writeIndex];
        writeImage.setUpdateNeeded();
        injection.setParam("Injection", VarType.Image3D, writeImage);
        injection.setTexture("PreviousInjection", injected[1 - writeIndex]);
        injection.setMatrix4("PreviousViewProjection", previousProjection);
        injection.setVector4("PreviousViewDepth", previousDepthRow);
        injection.setFloat("HistoryWeight", useHistory ? 0.9f : 0f);
        injection.setVector3("Jitter", jitter);
        injection.setInt("VolumeCount", volumeCount);
        injection.setInt("DirectionalCount", directionalLights.size());
        injection.setInt("TileOffset", tileOffset);
        injection.setVector4("GlobalFog", global);
        injection.setVector2("Height", height);
        injection.setFloat("Anisotropy", settings.getVolumetricFogAnisotropy());
        boolean managed = anyShadows && shadows.configureVolumetricFog(injection);
        if ((!managed || !shadows.isTileBasedShadowsActive()) && injection.getParam("TiledShadowAtlas") != null) {
            injection.clearParam("TiledShadowAtlas");
            injection.clearParam("TiledShadowAtlasSize");
        }
        injection.setBoolean("ManagedShadowing", managed);
        Renderer renderer = manager.getRenderer();
        renderDevice = renderer;
        injection.dispatchCompute(manager, divide(width, 4), divide(heightPixels, 4), divide(slices, 4));
        renderer.resourceBarrier(IMAGE_AND_TEXTURE_BARRIER);
        integratedImage.setUpdateNeeded();
        integration.setParam("IntegratedImage", VarType.Image3D, integratedImage);
        integration.setTexture("InjectionVolume", injected[writeIndex]);
        // The integrated ray is reusable only for a stationary camera. Ignore
        // TAA's subpixel jitter, but keep it in the actual world reprojection.
        Matrix4f stableProjection = viewport.getTemporalScene() == null
                ? projection : viewport.getTemporalScene().getCurrentViewProjection();
        integration.setBoolean("FilterShadows", managed && directionalShadows);
        integration.setFloat("HistoryWeight", managed && directionalShadows && useHistory
                && previousStableProjection.equals(stableProjection) ? 0.9f : 0f);
        integration.dispatchCompute(manager, columns, rows, 1);
        renderer.resourceBarrier(IMAGE_AND_TEXTURE_BARRIER);

        previousProjection.set(projection);
        previousStableProjection.set(stableProjection);
        previousDepthRow.set(depthRow);
        previousSignature = signature;
        writeIndex = 1 - writeIndex;
        historyValid = true;
        prepared = true;
    }

    private void setView(Material material, Camera camera) {
        material.setVector3("Grid", grid);
        material.setVector2("DepthRange", depthRange);
        material.setBoolean("Parallel", camera.isParallelProjection());
        material.setMatrix4("InvViewProjection", inverseProjection);
        material.setVector4("ViewDepth", depthRow);
        material.setVector3("CameraPosition", camera.getLocation());
    }

    private boolean visibleVolume(FogVolume volume, Camera camera, float near, float far) {
        Spatial spatial = volume.getSpatial();
        if (spatial == null || !volume.isEnabled() || volume.getDensity() == 0f) {
            return false;
        }
        Vector3f scale = spatial.getWorldScale();
        return Math.abs(scale.x) >= 1e-5f && Math.abs(scale.y) >= 1e-5f && Math.abs(scale.z) >= 1e-5f
                && projectBounds(camera, spatial.getWorldTranslation(), scale.length(), near, far);
    }

    private void packVolume(FogVolume volume) {
        volume.getSpatial().getWorldTransform().toTransformMatrix(volumeTransform).invertLocal();
        put(volumeTransform.m00, volumeTransform.m01, volumeTransform.m02, volumeTransform.m03);
        put(volumeTransform.m10, volumeTransform.m11, volumeTransform.m12, volumeTransform.m13);
        put(volumeTransform.m20, volumeTransform.m21, volumeTransform.m22, volumeTransform.m23);
        volume.getColor(color);
        put(color.r, color.g, color.b, volume.getDensity());
        put(volume.getShape() == FogVolume.Shape.Box ? 0 : 1, volume.getEdgeFade(), 0, 0);
        binProjected(volumeTiles, volumeCount);
        volumeCount++;
    }

    private void collectLight(Light light) {
        if (!light.isEnabled() || light.getVolumetricScatteringIntensity() == 0f || light.getIntensity() == 0f) {
            return;
        }
        if (light instanceof DirectionalLight) {
            directionalLights.add(light);
        } else if (light instanceof PointLight || light instanceof SpotLight) {
            localLights.add(light);
        }
    }

    private void packLight(Light light, Vector3f position, Vector3f direction, float range,
            int type, float inner, float outer, ShadowManager shadows) {
        float multiplier = light.getIntensity() * light.getVolumetricScatteringIntensity();
        ColorRGBA radiance = light.getColor();
        int shadowIndex = light.isCastVolumetricShadow() ? shadows.getLightIndex(light) : -1;
        anyShadows |= shadowIndex >= 0;
        put(position.x, position.y, position.z, type);
        put(direction.x, direction.y, direction.z, range);
        put(radiance.r * multiplier, radiance.g * multiplier, radiance.b * multiplier, shadowIndex);
        put(inner, outer, 0, 0);
    }

    private float minX;
    private float minY;
    private float maxX;
    private float maxY;

    private boolean projectBounds(Camera camera, Vector3f position, float radius, float near, float far) {
        minX = -1;
        minY = -1;
        maxX = 1;
        maxY = 1;
        if (radius == 0f) {
            return true;
        }
        camera.getViewMatrix().mult(position, center);
        if (-center.z + radius < near || -center.z - radius > far) {
            return false;
        }
        if (!camera.isParallelProjection() && -center.z - radius <= near) {
            return true;
        }
        minX = Float.POSITIVE_INFINITY;
        minY = Float.POSITIVE_INFINITY;
        maxX = Float.NEGATIVE_INFINITY;
        maxY = Float.NEGATIVE_INFINITY;
        Matrix4f projection = camera.getProjectionMatrix();
        for (int i = 0; i < 8; i++) {
            corner.set(center.x + ((i & 1) == 0 ? -radius : radius),
                    center.y + ((i & 2) == 0 ? -radius : radius),
                    center.z + ((i & 4) == 0 ? -radius : radius));
            float w = projection.multProj(corner, projected);
            float x = projected.x / w;
            float y = projected.y / w;
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
        }
        return minX < 1f && minY < 1f && maxX > -1f && maxY > -1f;
    }

    private boolean binLight(Camera camera, Vector3f position, float radius, float near, float far, int index) {
        if (!projectBounds(camera, position, radius, near, far)) {
            return false;
        }
        binProjected(lightTiles, index);
        return true;
    }

    private void binProjected(TileLists lists, int index) {
        int left = Math.max(0, tileCoordinate(minX, packingWidth) - 1);
        int bottom = Math.max(0, tileCoordinate(minY, packingHeight) - 1);
        int right = Math.min(columns - 1, tileCoordinate(maxX, packingWidth) + 1);
        int top = Math.min(rows - 1, tileCoordinate(maxY, packingHeight) + 1);
        for (int y = bottom; y <= top; y++) {
            for (int x = left; x <= right; x++) {
                lists.add(y * columns + x, index);
            }
        }
    }

    private static int tileCoordinate(float ndc, int froxels) {
        return (int) ((ndc * 0.5f + 0.5f) * froxels / TILE);
    }

    private void packTiles() {
        int headers = cursor;
        int tileCount = columns * rows;
        cursor += tileCount * 4;
        reserve(cursor);
        for (int tile = 0; tile < tileCount; tile++) {
            int header = headers + tile * 4;
            packTileList(lightTiles, tile, header);
            packTileList(volumeTiles, tile, header + 2);
        }
    }

    private void packTileList(TileLists lists, int tile, int header) {
        int count = lists.counts[tile];
        packed[header] = cursor / 4;
        packed[header + 1] = count;
        int next = cursor + divide(count, 4) * 4;
        reserve(next);
        for (int i = 0; i < count; i++) {
            packed[cursor + i] = lists.indices[tile][i];
        }
        Arrays.fill(packed, cursor + count, next, 0f);
        cursor = next;
    }

    private static final class TileLists {
        private int[][] indices = new int[0][];
        private int[] counts = new int[0];

        void reset(int count) {
            if (indices.length != count) {
                indices = new int[count][];
                counts = new int[count];
            } else {
                Arrays.fill(counts, 0);
            }
        }

        void add(int tile, int index) {
            int count = counts[tile]++;
            int[] list = indices[tile];
            if (list == null) {
                list = new int[8];
            } else if (count == list.length) {
                list = Arrays.copyOf(list, count * 2);
            }
            list[count] = index;
            indices[tile] = list;
        }
    }

    private void put(float x, float y, float z, float w) {
        reserve(cursor + 4);
        packed[cursor++] = x;
        packed[cursor++] = y;
        packed[cursor++] = z;
        packed[cursor++] = w;
    }

    private void reserve(int count) {
        if (packed.length < count) {
            packed = Arrays.copyOf(packed, Math.max(count, packed.length * 2));
        }
    }

    private int signature(WorldSettings settings, boolean parallel) {
        int hash = 31 * global.hashCode() + height.hashCode();
        hash = 31 * hash + depthRange.hashCode();
        hash = 31 * hash + Float.floatToIntBits(settings.getVolumetricFogAnisotropy());
        hash = 31 * hash + (parallel ? 1 : 0);
        for (int i = 0; i < cursor; i++) {
            hash = 31 * hash + Float.floatToIntBits(packed[i]);
        }
        return hash;
    }

    private void upload() {
        int bytes = cursor * Float.BYTES;
        if (data.getData().capacity() < bytes) {
            data.initializeEmpty(bytes);
        }
        FloatBuffer destination = data.getData().asFloatBuffer();
        destination.put(packed, 0, cursor);
        data.setUpdateNeeded();
    }

    private void ensureTextures(int width, int heightPixels, int slices) {
        if (integrated != null && grid.x == width && grid.y == heightPixels && grid.z == slices) {
            return;
        }
        releaseTextures();
        grid.set(width, heightPixels, slices);
        for (int i = 0; i < injected.length; i++) {
            injected[i] = texture(width, heightPixels, slices);
            injectionImages[i] = new TextureImage(injected[i], TextureImage.Access.WriteOnly);
        }
        integrated = texture(width, heightPixels, slices);
        integratedImage = new TextureImage(integrated, TextureImage.Access.ReadWrite);
    }

    private static Texture3D texture(int width, int height, int slices) {
        // No CPU texels. The indexed 3D upload still requires an image data list.
        Image image = new Image(Image.Format.RGBA16F, width, height, slices,
                new ArrayList<>(), ColorSpace.Linear);
        Texture3D result = new Texture3D(image);
        result.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        result.setMagFilter(Texture.MagFilter.Bilinear);
        result.setWrap(Texture.WrapMode.EdgeClamp);
        return result;
    }

    private static int divide(int value, int divisor) {
        return (value + divisor - 1) / divisor;
    }

    private static float radicalInverse(int index, int base) {
        float result = 0f;
        float fraction = 1f / base;
        while (index > 0) {
            result += (index % base) * fraction;
            index /= base;
            fraction /= base;
        }
        return result;
    }

    public boolean isPrepared() {
        return prepared;
    }

    public void composite(RenderManager manager, ViewPort viewport) {
        if (!prepared) {
            return;
        }
        FrameBuffer target = viewport.getVolumetricFogCompositeTarget();
        Camera camera = viewport.getCamera();
        int x = (int) (camera.getViewPortLeft() * target.getWidth());
        int y = (int) (camera.getViewPortBottom() * target.getHeight());
        int w = (int) (camera.getViewPortRight() * target.getWidth()) - x;
        int h = (int) (camera.getViewPortTop() * target.getHeight()) - y;
        viewportRect.set(x, y, w, h);
        Renderer renderer = manager.getRenderer();
        RenderState previousState = manager.getForcedRenderState();
        try {
            renderer.setFrameBuffer(target);
            renderer.setViewPort(x, y, w, h);
            renderer.setClipRect(x, y, w, h);
            manager.setForcedRenderState(null);
            composite.setTexture("IntegratedVolume", integrated);
            composite.setTexture(MaterialParams.SCENE_DEPTH, viewport.getVolumetricFogSceneDepth());
            composite.render(quad, noLights, manager);
        } finally {
            manager.setForcedRenderState(previousState);
            renderer.setFrameBuffer(viewport.getOutputFrameBuffer());
            renderer.setViewPort(x, y, w, h);
            renderer.setClipRect(x, y, w, h);
        }
    }

    public int bind(Shader shader, int unit) {
        try {
            renderDevice.setTexture(unit, integrated);
        } catch (TextureUnitException exception) {
            throw new RendererException(exception);
        }
        shader.getUniform("g_VolumetricFog").setValue(VarType.Int, unit);
        shader.getUniform("g_VolumetricFogGrid").setValue(VarType.Vector3, grid);
        shader.getUniform("g_VolumetricFogDepthRange").setValue(VarType.Vector2, depthRange);
        shader.getUniform("g_VolumetricFogParallel").setValue(VarType.Boolean,
                composite.getParam("Parallel").getValue());
        shader.getUniform("g_VolumetricFogViewport").setValue(VarType.Vector4, viewportRect);
        shader.getUniform("g_VolumetricFogViewDepth").setValue(VarType.Vector4, depthRow);
        return unit + 1;
    }

    private Renderer renderDevice;

    private void releaseTextures() {
        if (integrated != null) {
            integrated.getImage().dispose();
            integrated = null;
            for (Texture3D texture : injected) {
                texture.getImage().dispose();
            }
        }
        historyValid = false;
        writeIndex = 0;
    }

    @Override
    public void close() {
        volumeCatalog.close();
        releaseTextures();
        data.dispose();
        prepared = false;
    }
}
