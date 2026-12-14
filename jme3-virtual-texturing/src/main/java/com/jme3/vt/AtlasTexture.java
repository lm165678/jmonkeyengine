package com.jme3.vt;

import com.jme3.renderer.Renderer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;

/** Storage and sampler parameters stay fixed for the lifetime of a VT pool. */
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

    void release(Renderer renderer) {
        if (handle != 0) {
            renderer.setTextureHandleResident(handle, false);
            handle = 0;
        }
        renderer.deleteImage(getImage());
    }
}
