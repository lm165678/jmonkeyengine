package com.jme3.vt;

import com.jme3.math.Vector4f;
import com.jme3.renderer.Renderer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.VirtualTextureAtlas;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

/** Stable sampler identity for materials and frame-graph imports. */
final class AtlasTexture extends Texture2D implements Renderer.ResidentSampler, VirtualTextureAtlas {
    private long handle;
    private final Map<Integer, Map<Integer, Texture2D>> colors = new HashMap<>();

    // Match VirtualTextures.descriptor. Filtering and layer grouping do not affect GI.
    void requestColor(Vector4f descriptor) {
        Map<Integer, Texture2D> views = colors.computeIfAbsent((int) descriptor.z, base -> new HashMap<>());
        views.computeIfAbsent((int) descriptor.w & 31, id -> {
            Texture2D view = new Texture2D();
            view.setWrap(WrapAxis.S, wrap(id & 3));
            view.setWrap(WrapAxis.T, wrap((id >> 2) & 3));
            return view;
        });
    }

    private static WrapMode wrap(int code) {
        return code == 0 ? WrapMode.Repeat : code == 2 ? WrapMode.MirroredRepeat : WrapMode.EdgeClamp;
    }

    @Override
    public Texture2D coarseColor(Vector4f descriptor) {
        Map<Integer, Texture2D> views = colors.get((int) descriptor.z);
        Texture2D view = views == null ? null : views.get((int) descriptor.w & 31);
        return view == null || view.getImage() == null ? null : view;
    }

    boolean needsColor(int base) {
        return colors.containsKey(base);
    }

    void publishColor(int base, PagePack pack, ByteBuffer root, ByteBuffer smallColor) {
        Map<Integer, Texture2D> views = colors.get(base);
        if (views == null) {
            return;
        }
        Image[] mips = new Image[2];
        for (Map.Entry<Integer, Texture2D> entry : views.entrySet()) {
            int flip = entry.getKey() >> 4;
            if (mips[flip] == null) {
                mips[flip] = pack.colorMip(root, smallColor, getImage().getColorSpace(), flip != 0);
            }
            if (mips[flip] != null) {
                entry.getValue().setImage(mips[flip]);
            }
        }
    }

    AtlasTexture(Image image) {
        super(image);
        setAnisotropicFilter(1);
    }

    void makeResident(Renderer renderer) {
        long address = renderer.getTextureHandle(this);
        renderer.setTextureHandleResident(address, true);
        handle = address;
    }

    @Override
    public long residentTextureHandle() {
        return handle;
    }

    // A bindless handle belongs to one immutable image. Retire it before
    // replacing the backing store, then publish a handle for the new image.
    void replaceStorage(Renderer renderer, Image image) {
        boolean resident = handle != 0;
        if (renderer != null) {
            release(renderer);
        }
        setImage(image);
        if (resident) {
            makeResident(renderer);
        }
    }

    void release(Renderer renderer) {
        if (handle != 0) {
            renderer.setTextureHandleResident(handle, false);
            handle = 0;
        }
        renderer.deleteImage(getImage());
    }
}
