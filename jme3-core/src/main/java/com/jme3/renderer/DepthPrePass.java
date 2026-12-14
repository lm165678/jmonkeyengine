package com.jme3.renderer;

import com.jme3.material.MatParamOverride;
import com.jme3.material.Material;
import com.jme3.material.MaterialDef;
import com.jme3.material.MaterialParams;
import com.jme3.material.RenderState;
import com.jme3.material.TechniqueDef;
import com.jme3.renderer.queue.GeometryList;
import com.jme3.scene.Geometry;
import com.jme3.shader.VarType;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * Render-thread state for a single main viewport. Coverage is valid only for
 * the attachment it was drawn into, or a matching depth-only copy. Color
 * passes must not turn off writes for other geometry. Applications use
 * {@link ViewPort#setDepthPrePassMode(DepthPrePassMode)}. Custom pipelines
 * must restore the incoming state even if the material throws.
 * <pre>{@code
 * // 第一步：在当前视口的预绘制阶段绑定深度目标，逐个提交候选物体。
 * DepthPrePass pass = viewPort.getDepthPrePass();
 * if (pass != null) {
 *     pass.draw(manager, geometry);
 * }
 * // 第二步：在共享相同深度的颜色阶段，只有成功预绘制的物体才会使用只读深度。
 * RenderState previous = manager.getForcedRenderState();
 * boolean overridden = pass != null && pass.beginColor(manager, geometry);
 * try {
 *     manager.renderGeometry(geometry);
 * } finally {
 *     if (pass != null) {
 *         pass.endColor(manager, previous, overridden);
 *     }
 * }
 * }</pre>
 */
public final class DepthPrePass {
    private final IdentityHashMap<Geometry, RenderState> covered = new IdentityHashMap<>();
    private final IdentityHashMap<Material, RenderState> states = new IdentityHashMap<>();
    private final RenderState depth = new RenderState();
    private final RenderState equal = new RenderState();
    private final MatParamOverride depthEqual = new MatParamOverride(VarType.Boolean, MaterialParams.SCENE_DEPTH_EQUAL, true);
    private FrameBuffer pyramid;
    private boolean deferredOutput;
    DepthPrePassMode mode;

    DepthPrePass() {
    }

    void reset() {
        mode = null;
        covered.clear();
        states.clear();
        pyramid = null;
        deferredOutput = false;
    }

    /** @return current-frame Hi-Z base, or null before a full pyramid draw */
    public FrameBuffer pyramidSource() {
        return pyramid;
    }

    /** Preserve any depth merged by a deferred lighting scope during forward fallback. */
    public void preserveDeferredDepth() {
        deferredOutput = true;
    }

    /** Render the current frustum before occlusion mutates its indirect commands. */
    public void renderPyramid(RenderManager manager, FrameBuffer base, GeometryList list) {
        covered.clear();
        renderList(manager, list);
        pyramid = base;
    }

    private void renderList(RenderManager manager, GeometryList list) {
        for (int i = 0; i < list.size(); i++) {
            draw(manager, list.get(i));
        }
    }

    void forward(RenderManager manager, ViewPort view) {
        GeometryList list = view.getQueue().getOpaqueQueue();
        if (list.size() == 0) {
            return;
        }
        // Lighting has already merged deferred depth into this target. Never
        // replace it, or a depth attachment inherited from another viewport.
        FrameBuffer target = view.getOutputFrameBuffer();
        if (target != null && target.getDepthTarget() == null) {
            covered.clear();
            return;
        }
        if (pyramid != null) {
            if (!deferredOutput && view.isClearDepth() && target != null && target.getSamples() == 1
                    && target.getDepthTarget().getFormat() == Image.Format.Depth24
                    && target.getWidth() == pyramid.getWidth() && target.getHeight() == pyramid.getHeight()
                    && list.size() == covered.size() && allCovered(list)) {
                manager.getRenderer().copyFrameBuffer(pyramid, target, false, true);
            } else {
                // Incompatible targets still get normal depth writes, never an
                // equality test against a depth buffer from another pass.
                covered.clear();
            }
            return;
        }
        covered.clear();
        renderList(manager, list);
    }

    private boolean allCovered(GeometryList list) {
        for (int i = 0; i < list.size(); i++) {
            if (!covered.containsKey(list.get(i))) {
                return false;
            }
        }
        return true;
    }

    /** Draw a compatible surface into the already bound depth attachment. */
    public void draw(RenderManager manager, Geometry geometry) {
        Material material = geometry.getMaterial();
        if (material == null || material.isTransparent() || covered.containsKey(geometry)) {
            return;
        }
        MaterialDef definition = material.getMaterialDef();
        RenderState state = material.getAdditionalRenderState();
        List<TechniqueDef> defaults = definition.getTechniqueDefs(TechniqueDef.DEFAULT_TECHNIQUE_NAME);
        if (defaults == null || defaults.isEmpty()) {
            return;
        }
        TechniqueDef color = defaults.get(0);
        if (color.getRenderState() != null) {
            RenderState merged = states.computeIfAbsent(material, ignored -> new RenderState());
            state = color.getRenderState().copyMergedTo(state, merged);
        }
        if (!state.isDepthWrite() || !state.isDepthTest() || !state.isColorWrite()
                || state.getDepthFunc() != RenderState.TestFunction.LessOrEqual
                || state.isWireframe() || state.isPolyOffset() || state.isStencilTest()
                || state.getBlendMode() != RenderState.BlendMode.Off) {
            return;
        }
        boolean threshold = parameter(geometry, "AlphaDiscardThreshold") != null;
        Boolean overrideMask = material.getOpaqueMaskedOverride();
        boolean masked = overrideMask == null ? threshold : overrideMask;
        if (masked && mode == DepthPrePassMode.OpaqueOnly
                || !masked && mode == DepthPrePassMode.MaskedOnly) {
            return;
        }
        // A displaced alpha lookup cannot safely be replaced by a UV0 test.
        if (threshold && (parameter(geometry, "ParallaxMap") != null
                || Boolean.TRUE.equals(parameter(geometry, "PackedNormalParallax")))) {
            return;
        }
        if (!supportsDepth(definition, manager.getRenderer())) {
            return;
        }
        String previous = manager.getForcedTechnique();
        RenderState oldState = manager.getForcedRenderState();
        boolean override = manager.isForcedRenderStateOverridesTechnique();
        try {
            depth.copyFrom(state);
            depth.setColorWrite(false);
            manager.setForcedRenderState(depth);
            manager.setForcedRenderStateOverridesTechnique(true);
            manager.setForcedTechnique(TechniqueDef.SCENE_DEPTH);
            // Depth has no light contribution. Honor the queue's geometry filter
            // without repeating the color pass's per-object light filtering.
            if (manager.getRenderFilter() != null && !manager.getRenderFilter().test(geometry)) {
                return;
            }
            manager.renderGeometry(geometry, geometry.getWorldLightList());
            covered.put(geometry, state);
        } finally {
            manager.setForcedTechnique(previous);
            manager.setForcedRenderState(oldState);
            manager.setForcedRenderStateOverridesTechnique(override);
        }
    }

    /**
     * Apply the color pass state only for draws with matching coverage.
     * SceneDepthEqual allows an opted-in shader with side effects to use
     * early fragment tests even on cutouts, only while writes are disabled.
     * @return whether the caller must remove the override in its finally block
     */
    public boolean beginColor(RenderManager manager, Geometry geometry) {
        RenderState state = covered.get(geometry);
        if (state == null) {
            return false;
        }
        equal.copyFrom(state);
        equal.setDepthWrite(false);
        equal.setDepthFunc(RenderState.TestFunction.Equal);
        manager.setForcedRenderState(equal);
        if (geometry.getMaterial().getMaterialDef().getMaterialParam(depthEqual.getName()) != null) {
            manager.addForcedMatParam(depthEqual);
            return true;
        }
        return false;
    }

    /** Restore the caller's render state and remove only this pass's override. */
    public void endColor(RenderManager manager, RenderState previous, boolean overridden) {
        if (overridden) {
            manager.removeForcedMatParam(depthEqual);
        }
        manager.setForcedRenderState(previous);
    }

    private static boolean supportsDepth(MaterialDef definition, Renderer renderer) {
        List<TechniqueDef> variants = definition.getTechniqueDefs(TechniqueDef.SCENE_DEPTH);
        if (variants != null) {
            for (int i = 0; i < variants.size(); i++) {
                TechniqueDef variant = variants.get(i);
                if (!variant.isNoRender() && renderer.getCaps().containsAll(variant.getRequiredCaps())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Object parameter(Geometry geometry, String name) {
        Object value = geometry.getMaterial().getParamValue(name);
        for (MatParamOverride override : geometry.getWorldMatParamOverrides()) {
            if (override.isEnabled() && name.equals(override.getName())) {
                value = override.getValue();
            }
        }
        return value;
    }
}
