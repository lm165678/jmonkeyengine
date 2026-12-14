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
package com.jme3.asset;

import com.jme3.asset.cache.AssetCache;
import com.jme3.audio.AudioData;
import com.jme3.audio.AudioKey;
import com.jme3.font.BitmapFont;
import com.jme3.material.Material;
import com.jme3.post.FilterPostProcessor;
import com.jme3.renderer.Caps;
import com.jme3.scene.Spatial;
import com.jme3.shader.Glsl100ShaderGenerator;
import com.jme3.shader.Glsl150ShaderGenerator;
import com.jme3.shader.Glsl300ShaderGenerator;
import com.jme3.shader.ShaderGenerator;
import com.jme3.system.JmeSystem;
import com.jme3.texture.Texture;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * <code>AssetManager</code> is the primary method for managing and loading
 * assets inside jME.
 *
 * @author Kirill Vainer
 */
public class DesktopAssetManager implements AssetManager {

    private static final Logger logger = Logger.getLogger(AssetManager.class.getName());
    private ShaderGenerator shaderGenerator;

    private final ImplHandler handler = new ImplHandler(this);
    private final GeneratedTextureResolver generatedTextures = new GeneratedTextureResolver(this, handler);
    private volatile boolean useGeneratedTextures = true;
    private volatile ModelLoadPolicy modelPolicy;
    private final ThreadLocal<ModelLoadPolicy.Scope> modelScope = new ThreadLocal<>();

    /**
     * Install or remove an application-owned model loading policy. Only one
     * owner can intercept a given manager. Existing cache entries stay intact.
     * Call on the application thread before starting model loads.
     * @param expected current policy, null when installing
     * @param replacement new policy, null when removing
     * @return false if another policy owns this manager
     * @see ModelLoadPolicy
     */
    public synchronized boolean replaceModelLoadPolicy(ModelLoadPolicy expected, ModelLoadPolicy replacement) {
        if (modelPolicy != expected) {
            return false;
        }
        modelPolicy = replacement;
        return true;
    }

    final private CopyOnWriteArrayList<AssetEventListener> eventListeners =
            new CopyOnWriteArrayList<>();

    @Deprecated
    final private List<ClassLoader> classLoaders = Collections.synchronizedList(new ArrayList<>());

    public DesktopAssetManager() {
        this(null);
    }

    public DesktopAssetManager(boolean usePlatformConfig) {
        this(usePlatformConfig ? JmeSystem.getPlatformAssetConfigURL() : null);
    }

    public DesktopAssetManager(URL configFile) {
        if (configFile != null) {
            loadConfigFile(configFile);
        }
        logger.fine("DesktopAssetManager created.");
    }

    /**
     * Selects validated SDK-generated DDS variants for ordinary 2D PNG/JPEG
     * keys. Enabled by default. The owning asset locator must contain
     * {@code .jme-textures.properties}, the source image and the registered DDS.
     * Source/output hashes, registry version and BC3 generation profile must
     * match. Missing, stale or undecodable variants fall back to the source.
     * This is read-only and also works for resources packaged in an asset JAR.
     * Explicit DDS keys, custom TextureKey subclasses and non-2D keys retain
     * their existing loading path. A BC3-capable renderer is required to display
     * generated BC3 images; disable this selection for other targets.
     * <p>
     * Changing the option clears the asset and registry caches. It affects
     * subsequent loads, not textures already attached to a scene. Call before
     * starting asset workers, or on the application thread while loading is
     * idle. File changes are revalidated after {@link #clearCache()}.
     * <pre>
     * // 第一步：将 SDK 生成的登记表、原图和 DDS 一起放进 assets 或资源 JAR。
     * // 第二步：正常加载 J3O；内嵌材质的 PNG/JPG key 自动选择有效 DDS。
     * Spatial scene = assetManager.loadModel("Scenes/TestScene2.j3o");
     * rootNode.attachChild(scene);
     * // 第三步：需要原图对照时，在渲染线程关闭选择并重新加载场景。
     * DesktopAssetManager desktop = (DesktopAssetManager) assetManager;
     * desktop.setUseGeneratedTextures(false);
     * scene.removeFromParent();
     * scene = assetManager.loadModel("Scenes/TestScene2.j3o");
     * rootNode.attachChild(scene);
     * // 第四步：设回 true 后同样重新加载，恢复生成 DDS；不需要重新烘焙。
     * desktop.setUseGeneratedTextures(true);
     * </pre>
     *
     * @param enabled true to select validated generated textures on future loads
     */
    public void setUseGeneratedTextures(boolean enabled) {
        if (useGeneratedTextures != enabled) {
            useGeneratedTextures = enabled;
            clearCache();
        }
    }

    /**
     * Returns whether future loads select validated generated DDS variants.
     *
     * @return true by default
     * @see #setUseGeneratedTextures(boolean)
     */
    public boolean isUseGeneratedTextures() {
        return useGeneratedTextures;
    }

    private void loadConfigFile(URL configFile) {
        try {
            AssetConfig.loadText(this, configFile);
        } catch (IOException ex) {
            logger.log(Level.SEVERE, "Failed to load asset config", ex);
        }
    }

    @Deprecated
    @Override
    public void addClassLoader(ClassLoader loader) {
        classLoaders.add(loader);
    }

    @Deprecated
    @Override
    public void removeClassLoader(ClassLoader loader) {
        classLoaders.remove(loader);
    }

    @Deprecated
    @Override
    public List<ClassLoader> getClassLoaders() {
        return Collections.unmodifiableList(classLoaders);
    }
    @Override
    public void addAssetEventListener(AssetEventListener listener) {
        eventListeners.add(listener);
    }

    @Override
    public void removeAssetEventListener(AssetEventListener listener) {
        eventListeners.remove(listener);
    }

    @Override
    public void clearAssetEventListeners() {
        eventListeners.clear();
    }

    public void setAssetEventListener(AssetEventListener listener) {
        eventListeners.clear();
        eventListeners.add(listener);
    }

    @Override
    public void registerLoader(Class<? extends AssetLoader> loader, String ... extensions) {
        handler.addLoader(loader, extensions);
        if (logger.isLoggable(Level.FINER)) {
            logger.log(Level.FINER, "Registered loader: {0} for extensions {1}",
                    new Object[]{loader.getSimpleName(), Arrays.toString(extensions)});
        }
    }

    @SuppressWarnings("unchecked")
    public void registerLoader(String clsName, String ... extensions) {
        Class<? extends AssetLoader> clazz = null;
        try {
            clazz = (Class<? extends AssetLoader>) Class.forName(clsName);
        } catch (ClassNotFoundException | NoClassDefFoundError ex) {
            logger.log(Level.WARNING, "Failed to find loader: " + clsName, ex);
        }
        if (clazz != null) {
            registerLoader(clazz, extensions);
        }
    }

    @Override
    public void unregisterLoader(Class<? extends AssetLoader> loaderClass) {
        handler.removeLoader(loaderClass);
        if (logger.isLoggable(Level.FINER)) {
            logger.log(Level.FINER, "Unregistered loader: {0}",
                    loaderClass.getSimpleName());
        }
    }

    @Override
    public void registerLocator(String rootPath, Class<? extends AssetLocator> locatorClass) {
        handler.addLocator(locatorClass, rootPath);
        generatedTextures.clear();
        if (logger.isLoggable(Level.FINER)) {
            logger.log(Level.FINER, "Registered locator: {0}",
                    locatorClass.getSimpleName());
        }
    }

    @SuppressWarnings("unchecked")
    public void registerLocator(String rootPath, String clsName) {
        Class<? extends AssetLocator> clazz = null;
        try {
            clazz = (Class<? extends AssetLocator>) Class.forName(clsName);
        } catch (ClassNotFoundException ex) {
            logger.log(Level.WARNING, "Failed to find locator: " + clsName, ex);
        } catch (NoClassDefFoundError ex) {
            logger.log(Level.WARNING, "Failed to find loader: " + clsName, ex);
        }
        if (clazz != null) {
            registerLocator(rootPath, clazz);
        }
    }

    @Override
    public void unregisterLocator(String rootPath, Class<? extends AssetLocator> clazz) {
        handler.removeLocator(clazz, rootPath);
        generatedTextures.clear();
        if (logger.isLoggable(Level.FINER)) {
            logger.log(Level.FINER, "Unregistered locator: {0}",
                    clazz.getSimpleName());
        }
    }

    /**
     * Locate an optional resource without warning on an expected miss.
     * <pre>{@code
     * // 第一步：在项目资源路径注册完毕后查询可选配置。
     * AssetInfo info = assets.locateOptionalAsset(new AssetKey<>("Render/project.properties"));
     * // 第二步：返回 null 时使用项目默认值，存在时由调用方关闭输入流。
     * }</pre>
     * @param key asset to look up
     * @return the located asset or null
     */
    public AssetInfo locateOptionalAsset(AssetKey<?> key) {
        return handler.tryLocate(key);
    }

    @Override
    public AssetInfo locateAsset(AssetKey<?> key) {
        AssetInfo info = handler.tryLocate(key);
        if (info == null) {
            logger.log(Level.WARNING, "Cannot locate resource: {0}", key);
        }
        return info;
    }

    @Override
    public <T> T getFromCache(AssetKey<T> key) {
        AssetCache cache = handler.getCache(key.getCacheType());
        if (cache != null) {
            T asset = cache.getFromCache(key);
            if (asset != null) {
                // Since getFromCache fills the load stack, it has to be popped
                cache.notifyNoAssetClone();
            }
            return asset;
        } else {
            throw new IllegalArgumentException("Key " + key + " specifies no cache.");
        }
    }

    @Override
    public <T> void addToCache(AssetKey<T> key, T asset) {
        AssetCache cache = handler.getCache(key.getCacheType());
        if (cache != null) {
            cache.addToCache(key, asset);
            cache.notifyNoAssetClone();
        } else {
            throw new IllegalArgumentException("Key " + key + " specifies no cache.");
        }
    }

    @Override
    public <T> boolean deleteFromCache(AssetKey<T> key) {
        AssetCache cache = handler.getCache(key.getCacheType());
        if (cache != null) {
            return cache.deleteFromCache(key);
        } else {
            throw new IllegalArgumentException("Key " + key + " specifies no cache.");
        }
    }

    @Override
    public void clearCache() {
        handler.clearCache();
        generatedTextures.clear();
        if (logger.isLoggable(Level.FINER)) {
            logger.log(Level.FINER, "All asset caches cleared.");
        }
    }

    /**
     * Loads an asset that has already been located.
     * @param <T> The asset type
     * @param key The asset key
     * @param info The AssetInfo from the locator
     * @param proc AssetProcessor to use, or null to disable processing
     * @param cache The cache to store the asset in, or null to disable caching
     * @return The loaded asset
     *
     * @throws AssetLoadException If failed to load asset due to exception or
     * other error.
     */
    @SuppressWarnings("unchecked")
    protected <T> T loadLocatedAsset(AssetKey<T> key, AssetInfo info, AssetProcessor proc, AssetCache cache) {
        return loadLocatedAsset(key, info, proc, cache, key);
    }

    @SuppressWarnings("unchecked")
    private <T> T loadLocatedAsset(AssetKey<T> key, AssetInfo info, AssetProcessor proc,
            AssetCache cache, AssetKey<?> loaderKey) {
        AssetLoader loader = handler.aquireLoader(loaderKey);
        Object obj;
        try {
            handler.establishParentKey(key);
            obj = loader.load(info);
        } catch (IOException ex) {
            throw new AssetLoadException("An exception has occurred while loading asset: " + key, ex);
        } catch (RuntimeException ex) {
            if (loaderKey != key) {
                throw new AssetLoadException("Unable to decode generated texture: " + loaderKey, ex);
            }
            throw ex;
        } finally {
            handler.releaseParentKey(key);
        }
        if (obj == null) {
            throw new AssetLoadException("Error occurred while loading asset \""
                    + key + "\" using " + loader.getClass().getSimpleName());
        } else {
            if (logger.isLoggable(Level.FINER)) {
                logger.log(Level.FINER, "Loaded {0} with {1}",
                        new Object[]{key, loader.getClass().getSimpleName()});
            }

            if (proc != null) {
                // do processing on asset before caching
                obj = proc.postProcess(key, obj);
            }

            if (cache != null) {
                // At this point, obj should be of type T
                cache.addToCache(key, (T) obj);
            }

            for (AssetEventListener listener : eventListeners) {
                listener.assetLoaded(key);
            }

            return (T) obj;
        }
    }

    /**
     * Clones the asset using the given processor and registers the clone
     * with the cache.
     *
     * @param <T> The asset type
     * @param key The asset key
     * @param obj The asset to clone / register, must implement
     *     {@link CloneableSmartAsset}.
     * @param proc The processor which will generate the clone, cannot be null
     * @param cache The cache to register the clone with, cannot be null.
     * @return The cloned asset, cannot be the same as the given asset since
     *     it is a clone.
     *
     * @throws IllegalStateException If asset does not implement
     * {@link CloneableSmartAsset}, if the cache is null, or if the
     * processor did not clone the asset.
     */
    @SuppressWarnings("unchecked")
    protected <T> T registerAndCloneSmartAsset(AssetKey<T> key, T obj, AssetProcessor proc, AssetCache cache) {
        // object obj is the original asset
        // create an instance for user
        if (proc == null) {
            throw new IllegalStateException("Asset implements "
                    + "CloneableSmartAsset but doesn't "
                    + "have processor to handle cloning");
        } else {
            T clone = (T) proc.createClone(obj);
            if (cache != null && clone != obj) {
                cache.registerAssetClone(key, clone);
            } else {
                throw new IllegalStateException("Asset implements "
                        + "CloneableSmartAsset but doesn't have cache or "
                        + "was not cloned");
            }
            return clone;
        }
    }

    @Override
    public <T> T loadAssetFromStream(AssetKey<T> key, InputStream inputStream) {
        if (key == null) {
            throw new IllegalArgumentException("key cannot be null");
        }

        for (AssetEventListener listener : eventListeners) {
            listener.assetRequested(key);
        }

        AssetProcessor proc = handler.getProcessor(key.getProcessorType());
        StreamAssetInfo info = new StreamAssetInfo(this, key, inputStream);
        return loadLocatedAsset(key, info, proc, null);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T loadAsset(AssetKey<T> key) {
        if (key == null)
            throw new IllegalArgumentException("key cannot be null");

        for (AssetEventListener listener : eventListeners) {
            listener.assetRequested(key);
        }

        ModelLoadPolicy policy = modelPolicy;
        if (policy != null) {
            ModelLoadPolicy.Scope scope = modelScope.get();
            if (scope != null && key.getClass() == TextureKey.class) {
                Texture texture = scope.resolve((TextureKey) key);
                if (texture != null) {
                    return (T) texture;
                }
            }
            if (scope != null && (key instanceof MaterialKey || key instanceof ModelKey)) {
                return loadPrivate(key);
            }
            if (scope == null && key.getClass() == ModelKey.class && handler.getParentKey() == null) {
                scope = policy.begin((ModelKey) key);
                if (scope != null) {
                    modelScope.set(scope);
                    T model;
                    try {
                        model = loadPrivate(key);
                    } finally {
                        modelScope.remove();
                    }
                    scope.loaded((Spatial) model);
                    return model;
                }
            }
        }

        AssetCache cache = handler.getCache(key.getCacheType());
        AssetProcessor proc = handler.getProcessor(key.getProcessorType());

        Object obj = cache != null ? cache.getFromCache(key) : null;
        if (obj == null) {
            // Asset not in cache, load it from file system.
            GeneratedTextureResolver.Selection selection = GeneratedTextureResolver.supports(key)
                    ? generatedTextures.resolve((TextureKey) key, useGeneratedTextures) : null;
            AssetInfo info = selection == null ? handler.tryLocate(key) : selection.source;
            if (info == null) {
                if (handler.getParentKey() != null) {
                    // Inform event listener that an asset has failed to load.
                    // If the parent AssetLoader chooses not to propagate
                    // the exception, this is the only means of finding
                    // that something went wrong.
                    for (AssetEventListener listener : eventListeners) {
                        listener.assetDependencyNotFound(handler.getParentKey(), key);
                    }
                }
                throw new AssetNotFoundException(key.toString());
            }

            if (selection != null && selection.generated != null) {
                try {
                    obj = loadLocatedAsset(key, selection.generated, proc, cache, selection.generated.getKey());
                } catch (AssetLoadException exception) {
                    selection.rejectGenerated();
                    logger.log(Level.WARNING, "Generated texture could not be loaded; using source: " + key, exception);
                    obj = loadLocatedAsset(key, info, proc, cache, info.getKey());
                }
            } else if (info.getKey() != key) {
                obj = loadLocatedAsset(key, info, proc, cache, info.getKey());
            } else {
                obj = loadLocatedAsset(key, info, proc, cache);
            }
        }

        T clone = (T) obj;

        if (obj instanceof CloneableSmartAsset) {
            clone = registerAndCloneSmartAsset(key, clone, proc, cache);
        }

        return clone;
    }

    // A model containing provisional images and its dependent materials must
    // never become templates for ordinary cache hits on another thread.
    private <T> T loadPrivate(AssetKey<T> key) {
        AssetInfo info = handler.tryLocate(key);
        if (info == null) {
            throw new AssetNotFoundException(key.toString());
        }
        T value = loadLocatedAsset(key, info, handler.getProcessor(key.getProcessorType()), null);
        if (value instanceof CloneableSmartAsset) {
            ((CloneableSmartAsset) value).setKey(key);
        }
        return value;
    }

    @Override
    public Object loadAsset(String name) {
        return loadAsset(new AssetKey<>(name));
    }

    /**
     * Resolve a source at its ordinary size while assembling a resource that
     * cannot mix preview and resident layers. Only affects the calling thread.
     * <pre>{@code
     * // 第一步：在数组反序列化时取得完整图像。
     * Texture source = manager.loadResidentTexture(key);
     * // 第二步：用相同尺寸的图层组装纹理数组。
     * images.add(source.getImage());
     * }</pre>
     */
    public Texture loadResidentTexture(TextureKey key) {
        ModelLoadPolicy.Scope scope = modelPolicy == null ? null : modelScope.get();
        if (scope == null) {
            return loadTexture(key);
        }
        modelScope.remove();
        try {
            return loadTexture(key);
        } finally {
            modelScope.set(scope);
        }
    }

    /** Whether the current thread is loading a private model with substitutions. */
    public boolean hasModelLoadScope() {
        return modelPolicy != null && modelScope.get() != null;
    }

    @Override
    public Texture loadTexture(TextureKey key) {
        return loadAsset(key);
    }

    @Override
    public Material loadMaterial(String name) {
        return loadAsset(new MaterialKey(name));
    }

    @Override
    public Texture loadTexture(String name) {
        TextureKey key = new TextureKey(name, true);
        key.setGenerateMips(true);
        return loadTexture(key);
    }

    @Override
    public AudioData loadAudio(AudioKey key) {
        return loadAsset(key);
    }

    @Override
    public AudioData loadAudio(String name) {
        return loadAudio(new AudioKey(name, false));
    }

    @Override
    public BitmapFont loadFont(String name) {
        return loadAsset(new AssetKey<BitmapFont>(name));
    }

    @Override
    public Spatial loadModel(ModelKey key) {
        return loadAsset(key);
    }

    @Override
    public Spatial loadModel(String name) {
        return loadModel(new ModelKey(name));
    }

    @Override
    public FilterPostProcessor loadFilter(FilterKey key) {
        return loadAsset(key);
    }

    @Override
    public FilterPostProcessor loadFilter(String name) {
        return loadFilter(new FilterKey(name));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public ShaderGenerator getShaderGenerator(EnumSet<Caps> caps) {
        if (shaderGenerator == null) {
            if (caps.contains(Caps.OpenGLES30) && caps.contains(Caps.GLSL300)) {
                shaderGenerator = new Glsl300ShaderGenerator(this);
            } else if (caps.contains(Caps.GLSL150)) {
                shaderGenerator = new Glsl150ShaderGenerator(this);
            } else {
                shaderGenerator = new Glsl100ShaderGenerator(this);
            }
        }
        return shaderGenerator;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void setShaderGenerator(ShaderGenerator shaderGenerator) {
        this.shaderGenerator = shaderGenerator;
    }
}
