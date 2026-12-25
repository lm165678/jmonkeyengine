package com.jme3.renderer.deferred;

import com.jme3.light.Light;
import com.jme3.light.LightList;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import static com.jme3.renderer.deferred.DeferredRenderContext.uniform;

/**
 * Internal material bridge for Forward and deferred fallback draws.
 * Configure the viewport filters on the render thread as in TestScreenGi
 * and TestContactShadows. Contact rays filter neighboring hit confidence
 * from the existing depth history. Captures and forced techniques are excluded.
 */
public final class ForwardScreen {
    private ForwardScreen() {
    }

    /** Selects a material variant before shader lookup. */
    public static int mode(RenderManager manager, Geometry geometry, LightList lights) {
        ViewPort view = manager.getScreenEffectView();
        if (view == null || view.getCamera().isParallelProjection()
                || !manager.getRenderer().getCaps().contains(Caps.GLSL330)) {
            return 0;
        }
        SSGIFilter gi = SSGIFilter.active(view);
        int mode = gi == null ? 0 : gi.forwardMode();
        ScreenSpaceShadowFilter shadows = ScreenSpaceShadowFilter.active(view);
        RenderQueue.ShadowMode receive = geometry.getShadowMode();
        if (shadows != null && lights != null && (receive == RenderQueue.ShadowMode.Receive
                || receive == RenderQueue.ShadowMode.CastAndReceive)) {
            for (Light light : lights) {
                if (light.isContactShadows()) {
                    if (gi != null ? mode != 0 : shadows.requestDepth()) {
                        mode |= 4;
                    }
                    break;
                }
            }
        }
        return mode;
    }

    /** Binds the previous scene, never the attachment being written. */
    public static int bind(RenderManager manager, Shader shader, int unit, int mode) {
        ViewPort view = manager.getScreenEffectView();
        ScreenSpaceShadowFilter shadows = ScreenSpaceShadowFilter.active(view);
        if ((mode & 3) != 0) {
            SSGIFilter gi = SSGIFilter.active(view);
            if (mode == 1) {
                gi.bindForwardDiffuse(shader, unit);
            } else {
                gi.bind(shader, unit);
                if ((mode & 1) != 0) {
                    unit++;
                    gi.bindForwardDiffuse(shader, unit);
                }
            }
        } else {
            Matrix4f previous = shadows.bindDepth(shader, unit);
            uniform(shader, "SsgiPrevious", VarType.Matrix4, previous);
        }
        if ((mode & 4) != 0) {
            uniform(shader, "ContactSettings", VarType.Vector4, new Vector4f(shadows.getLength(),
                    shadows.getThickness(), shadows.getStrength(), shadows.getSteps()));
        }
        return unit + 1;
    }
}
