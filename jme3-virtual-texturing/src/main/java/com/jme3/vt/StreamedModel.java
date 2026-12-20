package com.jme3.vt;

import com.jme3.asset.AssetKey;
import com.jme3.asset.AssetManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.TextureKey;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.material.MatParam;
import com.jme3.renderer.Caps;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * File-backed loading for an independent desktop model. Intercept ordinary
 * 2D TextureKeys before decoding, retaining only a coarse mip for supported
 * DDS references. Embedded textures, masks, incompatible materials and
 * missing packs take the normal path. Uses a private standard asset manager
 * and does not change application locators. For custom loaders or an existing
 * scene use {@link VirtualTextures#discover} instead.
 *
 * <pre>{@code
 * // 第一步：在渲染线程复制设备能力，在加载阶段或工作线程读取独立模型。
 * Set<Caps> caps = Set.copyOf(renderer.getCaps());
 * StreamedModel model = StreamedModel.load(assetsDirectory, "Models/House.j3o", caps, 16, 8, true);
 * // 第二步：回到渲染线程，在帧边界挂入模型和处理器。
 * rootNode.attachChild(model.scene());
 * model.attach(viewPort);
 * // 第三步：需要普通模式或保存时，异步加载完整贴图。不要在渲染线程等待。
 * model.prepareOrdinary(ioExecutor).thenAccept(swap -> app.enqueue(() -> swap.run()));
 * // 第四步：在上一步交换完成后，可在后续帧恢复 VT。
 * model.resume();
 * // 第五步：退出场景时直接丢弃预览，无需为销毁加载大图。
 * model.scene().removeFromParent();
 * model.close();
 * }</pre>
 * The scene is owned by this session. Finish the returned swap on the
 * render thread before serialization or handing the scene to another owner.
 * The first switch to ordinary mode retains complete images for later reuse.
 * Closing before an outstanding swap completes cancels its installation.
 */
public final class StreamedModel implements AutoCloseable {
    private final Spatial scene;
    private final VirtualTextures vt;
    private final Loader loader;
    private final List<Deferred> deferred = new ArrayList<>();
    private boolean closed;
    private boolean parked;
    private long revision;
    private CompletableFuture<Runnable> preparing;

    private static final class Loader extends DesktopAssetManager {
        final TextureCatalog catalog;
        final Set<Caps> caps;
        final Set<Image> previews = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean streaming;

        Loader(Path directory, Set<Caps> caps) throws IOException {
            super(true);
            registerLocator(directory.toAbsolutePath().toString(), FileLocator.class);
            this.catalog = new TextureCatalog(directory);
            this.caps = caps;
            streaming = caps.contains(Caps.GLSL430) && caps.contains(Caps.ShaderStorageBufferObject);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T loadAsset(AssetKey<T> key) {
            if (streaming && key != null && key.getClass() == TextureKey.class) {
                TextureKey textureKey = (TextureKey) key;
                Texture texture = preview(textureKey, catalog, caps);
                if (texture != null) {
                    previews.add(texture.getImage());
                    return (T) texture;
                }
            }
            return super.loadAsset(key);
        }
    }

    static Texture preview(TextureKey textureKey, TextureCatalog catalog, Set<Caps> caps) {
        if (textureKey.getTextureTypeHint() == Texture.Type.TwoDimensional) {
            Path file = catalog.resolve(textureKey.getName(), true);
            if (file != null) {
                try (PagePack pack = PagePack.open(file)) {
                    if (pack.layout().supported(caps)) {
                        Image image = pack.preview(textureKey.isFlipY());
                        Texture2D texture = new Texture2D(image);
                        texture.setName(textureKey.getName());
                        texture.setKey(textureKey);
                        texture.setAnisotropicFilter(textureKey.getAnisotropy());
                        texture.setMinFilter(Texture.MinFilter.Trilinear);
                        return texture;
                    }
                } catch (IOException | UnsupportedOperationException invalid) {
                    // Fall through to the ordinary generated DDS / source resolver.
                }
            }
        }
        return null;
    }

    static final class Deferred {
        final Texture texture;
        final TextureKey key;
        final Texture.MinFilter filter;
        final ColorSpace space;

        Deferred(Texture texture) {
            this.texture = texture;
            key = (TextureKey) texture.getKey();
            filter = texture.getMinFilter();
            space = texture.getImage().getColorSpace();
        }

        Image load(AssetManager loader) {
            Image image = loader.loadTexture(key).getImage();
            if (image.getColorSpace() != space) {
                image = image.clone();
                image.setColorSpace(space);
            }
            return image;
        }

        void usePreview() {
            texture.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
            Image image = texture.getImage();
            if (image.isGeneratedMipmapsRequired()) {
                texture.setImage(new Image(image.getFormat(), image.getWidth(), image.getHeight(),
                        image.getData(0), image.getColorSpace()));
                texture.getImage().setNormalVariance(image.hasNormalVariance());
            }
        }

        void install(Image image) {
            texture.setImage(image);
            texture.setMinFilter(filter);
        }
    }

    private StreamedModel(Spatial scene, VirtualTextures vt, Loader loader) {
        this.scene = scene;
        this.vt = vt;
        this.loader = loader;
    }

    /** Load on a worker with a snapshot of renderer capabilities. See the class example. */
    public static StreamedModel load(Path directory, String key, Set<Caps> caps, int poolSide,
            int uploadsPerFrame, boolean compute) throws IOException {
        return load(directory, key, caps, poolSide, uploadsPerFrame, compute, Map.of());
    }

    /**
     * Adds custom texture-to-descriptor mappings before dependency analysis.
     * An empty map retains ordinary discovery. Slots used for resident alpha
     * or displacement must not be remapped in place.
     * <pre>{@code
     * // 第一步：在加载线程使用已复制的能力集合和材质声明的参数名。
     * StreamedModel model = StreamedModel.load(directory, key, caps, 16, 8, true,
     *         Map.of("SurfaceTex", "PageInfo"));
     * // 第二步：回到渲染线程，按类示例挂接并在使用完毕后释放。
     * model.attach(viewPort);
     * // ... render frames ...
     * model.close();
     * }</pre>
     */
    public static StreamedModel load(Path directory, String key, Set<Caps> caps, int poolSide,
            int uploadsPerFrame, boolean compute, Map<String, String> slots) throws IOException {
        Loader loader = new Loader(directory, caps);
        Spatial scene = loader.loadModel(key);
        loader.streaming = false;
        VirtualTextures vt = new VirtualTextures(loader, poolSide, uploadsPerFrame, compute);
        try {
            slots.forEach(vt::registerSlot);
            if (caps.contains(Caps.GLSL430) && caps.contains(Caps.ShaderStorageBufferObject)) {
                vt.discover(scene, loader.catalog);
            }
            StreamedModel model = new StreamedModel(scene, vt, loader);
            model.resolveDependencies();
            return model;
        } catch (RuntimeException | Error failure) {
            vt.close();
            throw failure;
        }
    }

    private void resolveDependencies() {
        Map<Texture, Boolean> eligible = new IdentityHashMap<>();
        var replaces = vt.replacementCheck();
        scene.depthFirstTraversal(spatial -> {
            if (spatial instanceof Geometry) {
                Geometry geometry = (Geometry) spatial;
                if (geometry.getMaterial() == null) {
                    return;
                }
                for (MatParam param : geometry.getMaterial().getParams()) {
                    if (param.getValue() instanceof Texture2D) {
                        Texture texture = (Texture) param.getValue();
                        if (loader.previews.contains(texture.getImage())) {
                            eligible.merge(texture, replaces.test(geometry, param.getName()), Boolean::logicalAnd);
                        }
                    }
                }
            }
        });
        eligible.forEach((texture, stream) -> {
            Deferred slot = new Deferred(texture);
            if (stream) {
                // Coarse previews contain just one compressed level.
                slot.usePreview();
                deferred.add(slot);
            } else {
                slot.install(slot.load(loader));
            }
        });
        loader.previews.clear();
        loader.clearCache();
    }

    public Spatial scene() {
        return scene;
    }

    public void attach(ViewPort viewport) {
        vt.attach(viewport);
    }

    /** Return a render-thread swap. A failed read leaves the current session active. */
    public CompletableFuture<Runnable> prepareOrdinary(Executor executor) {
        if (closed || parked || !vt.isInitialized()) {
            throw new IllegalStateException("Expected an initialized streaming session");
        }
        if (preparing == null || preparing.isCompletedExceptionally()) {
            long ticket = ++revision;
            List<Deferred> slots = List.copyOf(deferred);
            preparing = CompletableFuture.supplyAsync(() -> {
                List<Image> images = new ArrayList<>(slots.size());
                for (Deferred slot : slots) {
                    images.add(slot.load(loader));
                }
                return () -> {
                    if (closed || parked || preparing == null || revision != ticket) {
                        return;
                    }
                    for (int i = 0; i < slots.size(); i++) {
                        slots.get(i).install(images.get(i));
                    }
                    vt.park();
                    deferred.clear();
                    parked = true;
                    preparing = null;
                };
            }, executor);
        }
        return preparing;
    }

    /** Reuse warm pages on the original viewport after an ordinary swap. */
    public void resume() {
        vt.resume();
        parked = false;
    }

    /** Texture instances still using coarse previews for ordinary mode. */
    public int deferredTextures() {
        return deferred.size();
    }

    /** True when the viewport has published all required coarse pages. */
    public boolean isActive() {
        return vt.isActive();
    }

    public String statistics() {
        return "deferredTextures=" + deferred.size() + " " + vt.statistics();
    }

    @Override
    public void close() {
        closed = true;
        preparing = null;
        deferred.clear();
        vt.close();
    }
}
