package com.jme3.vt;

import com.jme3.renderer.Renderer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;

/** Stable sampler identity for materials and frame-graph imports. */
final class AtlasTexture extends Texture2D implements Renderer.ResidentSampler {
    private long handle;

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
