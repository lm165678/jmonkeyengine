/*
 * Copyright (c) 2026 jMonkeyEngine
 * All rights reserved.
 */
package com.jme3.terrain;

import com.jme3.export.InputCapsule;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.export.OutputCapsule;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.TextureArray;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * A terrain array retaining its source textures for editing and portable J3O saves.
 * Each source must have the same dimensions, format, color space and mip layout.
 * DDS sources keep their existing compression and mip levels; no encoder is run.
 * Saves reference source texture keys rather than embedding duplicate array pixels.
 * Unkeyed procedural sources are embedded by the normal Texture serializer.
 * Requires texture-array capable hardware, as does AdvancedPBRTerrain.
 * Create/replace on the owning scene thread before submitting the material.
 * Returned textures are clones sharing immutable image data; replace the entire
 * array to edit a layer. Ordinary PBRTerrain remains the non-array alternative.
 * <pre>{@code
 * // 第一步：在渲染线程加载同尺寸、同格式、同 mip 链的 DDS。
 * List<Texture> layers = List.of(assets.loadTexture("Textures/rock.dds"),
 *         assets.loadTexture("Textures/sand.dds"));
 * // 第二步：创建数组并为地形图层设置数组下标。
 * Material material = new Material(assets, "Common/MatDefs/Terrain/AdvancedPBRTerrain.j3md");
 * TerrainTextureArray array = new TerrainTextureArray(layers);
 * material.setTexture("AlbedoTextureArray", array);
 * material.setInt("AlbedoMap_0", 0);
 * material.setInt("AlbedoMap_1", 1);
 * // 第三步：正常保存场景 J3O；运行时重载时自动从 DDS 重建数组。
 * // 第四步：换图时创建新数组，不修改仍被渲染的旧数组。
 * }</pre>
 * See {@code jme3test.terrain.TestTerrainIndirectLighting} for the offscreen
 * terrain regression entry point and lighting setup.
 */
public class TerrainTextureArray extends TextureArray implements TextureArray.Sources {
    @Override
    public String layerPrefix(String parameter) {
        switch (parameter) {
            case "AlbedoTextureArray":
                return "AlbedoMap_";
            case "NormalParallaxTextureArray":
                return "NormalMap_";
            case "MetallicRoughnessAoEiTextureArray":
                return "MetallicRoughnessMap_";
            default:
                return null;
        }
    }

    private List<Texture> layers = List.of();

    /** For binary import only. */
    public TerrainTextureArray() {
    }

    /**
     * @param sources nonempty list of compatible 2D textures
     * @throws IllegalArgumentException if any source has an incompatible layout
     */
    public TerrainTextureArray(List<Texture> sources) {
        rebuild(sources);
        setWrap(WrapMode.Repeat);
        setMinFilter(getImage().hasMipmaps() ? MinFilter.Trilinear : MinFilter.BilinearNoMipMaps);
    }

    private void rebuild(List<Texture> sources) {
        if (sources == null || sources.isEmpty()) {
            throw new IllegalArgumentException("Terrain texture arrays need at least one layer");
        }
        List<Texture> copies = new ArrayList<>(sources.size());
        List<Image> images = new ArrayList<>(sources.size());
        Texture firstTexture = sources.get(0);
        if (firstTexture == null || firstTexture.getImage() == null) {
            throw new IllegalArgumentException("Terrain array layers need 2D image data");
        }
        Image first = firstTexture.getImage();
        for (Texture source : sources) {
            if (source == null || source.getType() != Type.TwoDimensional || source.getImage() == null
                    || source.getImage().getColorSpace() != first.getColorSpace()) {
                throw new IllegalArgumentException("Terrain array layers need compatible 2D images and color spaces");
            }
            copies.add(source.clone());
            images.add(source.getImage());
        }
        Image packed = new TextureArray(images).getImage();
        layers = List.copyOf(copies);
        setImage(packed);
    }

    /** @return cloned source textures in array order, sharing their image data */
    public List<Texture> getLayers() {
        List<Texture> result = new ArrayList<>(layers.size());
        for (Texture texture : layers) {
            result.add(texture.clone());
        }
        return result;
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        // Do not call TextureArray.write: it would embed the combined pixel payload.
        OutputCapsule output = exporter.getCapsule(this);
        output.writeSavableArrayList(new ArrayList<>(layers), "layers", null);
        output.write(getName(), "name", null);
        output.write(getMinFilter(), "minFilter", MinFilter.BilinearNoMipMaps);
        output.write(getMagFilter(), "magFilter", MagFilter.Bilinear);
        output.write(getAnisotropicFilter(), "anisotropy", 0);
        output.write(getWrap(WrapAxis.S), "wrapS", WrapMode.EdgeClamp);
        output.write(getWrap(WrapAxis.T), "wrapT", WrapMode.EdgeClamp);
        output.write(getImage().getColorSpace(), "colorSpace", com.jme3.texture.image.ColorSpace.Linear);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void read(JmeImporter importer) throws IOException {
        InputCapsule input = importer.getCapsule(this);
        ArrayList<Texture> sources = input.readSavableArrayList("layers", null);
        var colorSpace = input.readEnum("colorSpace", com.jme3.texture.image.ColorSpace.class,
                com.jme3.texture.image.ColorSpace.Linear);
        try {
            if (sources != null) {
                for (Texture source : sources) {
                    // A partially virtualized array still needs a compatible resident fallback.
                    if (source != null && source.getKey() instanceof com.jme3.asset.TextureKey
                            && importer.getAssetManager() instanceof com.jme3.asset.DesktopAssetManager) {
                        var manager = (com.jme3.asset.DesktopAssetManager) importer.getAssetManager();
                        if (manager.hasModelLoadScope()) {
                            var key = (com.jme3.asset.TextureKey) source.getKey();
                            source.setImage(manager.loadResidentTexture(key).getImage());
                        }
                    }
                    if (source != null && source.getImage() != null && source.getImage().getColorSpace() != colorSpace) {
                        source.setImage(source.getImage().clone());
                        source.getImage().setColorSpace(colorSpace);
                    }
                }
            }
            rebuild(sources);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Cannot restore terrain array layers", failure);
        }
        setName(input.readString("name", null));
        setMinFilter(input.readEnum("minFilter", MinFilter.class, MinFilter.BilinearNoMipMaps));
        setMagFilter(input.readEnum("magFilter", MagFilter.class, MagFilter.Bilinear));
        setAnisotropicFilter(input.readInt("anisotropy", 0));
        setWrap(WrapAxis.S, input.readEnum("wrapS", WrapMode.class, WrapMode.EdgeClamp));
        setWrap(WrapAxis.T, input.readEnum("wrapT", WrapMode.class, WrapMode.EdgeClamp));
    }
}
