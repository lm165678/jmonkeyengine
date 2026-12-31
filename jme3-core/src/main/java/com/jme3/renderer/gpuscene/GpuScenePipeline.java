package com.jme3.renderer.gpuscene;

import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.renderer.framegraph.PackedBufferData;

import com.jme3.asset.AssetManager;
import com.jme3.bounding.BoundingBox;
import com.jme3.bounding.BoundingSphere;
import com.jme3.material.Material;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector3f;
import com.jme3.renderer.*;
import com.jme3.renderer.pipeline.OpaquePipeline;
import com.jme3.renderer.queue.*;
import com.jme3.scene.*;
import com.jme3.scene.instancing.InstancedGeometry;
import com.jme3.scene.instancing.FastInstancedNode;
import com.jme3.scene.instancing.InstancedNode;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.VarType;
import java.util.*;

/**
 * Culls indexed mesh instances and draws the visible set indirectly on the GPU. Manually constructed
 * decorators start disabled; LegacyApplication's automatic AppSettings policy
 * requests enabled GPU Scene and Bindless by default on capable main viewports.
 * GPU visibility produces the existing instance-attribute ABI. Original material
 * definitions, techniques, light logic and render states perform all shading.
 * Materials advertise the UseInstancing contract; others remain on the original path.
 * Unsupported meshes retain their original render queue and material.
 * Skeletal meshes (including hardware bone buffers), morph meshes and transparent
 * or blended geometry deliberately stay on the traditional path, even before
 * animation controls have installed their shader parameters.
 * InstancedNode groups are adopted atomically from their authored source geometry.
 * Their legacy packets are removed only after every source has been registered;
 * custom instance attributes, custom CPU predicates and incompatible groups retain
 * the original instanced draw. Main-view adoption never replaces shadow visibility.
 * Grouped sources with the built-in LodControl at level zero can use GPU
 * projected-size LOD. Their grouped source controls do not render individually.
 * Adopted packets retain one mesh per batch, with indirect commands for its
 * LODs. Cross-mesh packing remains available for ordinary geometry.
 * Compatible draw batches share bounded GPU visibility dispatches by default.
 * This does not combine mesh or material bindings. Command compaction keeps
 * one dispatch per batch. With neither Hi-Z nor temporal history, unchanged
 * views reuse their last results. Camera changes and source edits are automatic.
 * <pre>{@code
 * // 第一步：照常创建 InstancedNode，挂载模型并调用 instance()。
 * plants.instance();
 * // 第二步：启用本管线，兼容组自动进入 GPU 逐实例剔除。
 * pipeline.setEnabled(true);
 * // 第三步：移动相机会重新剔除，共享计算不要求合并网格或材质。
 * viewPort.getCamera().setLocation(new Vector3f(0, 3, 8));
 * // 第四步：使用原场景 API 编辑实例；无需解散或重新创建 InstancedNode。
 * plant.move(1, 0, 0);
 * // 第五步：关闭本管线后恢复按批次提交，矩阵保留在固定槽位。
 * pipeline.setEnabled(false);
 * }</pre>
 * All methods are scene/render-thread only. Hierarchy and transform setters are
 * tracked incrementally in batches of at most 65,536 geometries. Unaffected
 * batches remain GPU-resident during attach/detach/reparent. Material setters and
 * geometry mesh/material/queue/cull setters are tracked. Use refreshSubtree after
 * in-place mesh edits. Light-list and control setters invalidate registration too.
 * Reapplying identical material parameters between frames does not rebuild packed
 * meshes. Temporary preview bindings must be in place before queue preparation;
 * restoring them after drawing remains safe for saving the original materials.
 * <pre>{@code
 * // 第一步：在渲染线程、队列准备之前设置本帧的实际材质参数。
 * material.setFloat("Shininess", 16f);
 * // 第二步：后续帧重复设置相同值，不会重新打包或上传静态网格。
 * material.setFloat("Shininess", 16f);
 * // 第三步：真正修改参数仍会刷新受影响的批次，确保代理材质同步。
 * material.setFloat("Shininess", 32f);
 * }</pre>
 * With TemporalAAFilter active, rigid GPU instances retain native indirect/MDI
 * submission. Previous world transforms and final visibility stay in GPU buffers;
 * culling compacts previous/current attributes into the same slots. Batch rebuilds
 * and newly visible instances invalidate history. Both base-pass and separate
 * opaque velocity reuse these packets. No CPU transform readback is required.
 * Temporal culling refreshes each frame even when diagnostic freeze is requested;
 * normal freeze behavior resumes when TAA is disabled. Skin/morph/transparent
 * exclusions above are unchanged, not introduced by TAA.
 * <pre>{@code
 * // 第一步：保留 GPU Scene；在单采样 FPP 首位添加 TemporalAAFilter。
 * pipeline.setEnabled(true);
 * // 第二步：TAA 的 setBasePassOutputsVelocity(true/false) 都保留间接绘制。
 * // 第三步：正常移动、删除、重新挂载实例；历史随批次和可见性自动失效。
 * geometry.move(1f, 0f, 0f);
 * // 第四步：关闭 TAA 释放额外历史缓冲，GPU Scene 本身继续运行。
 * }</pre>
 * Static instance records stay resident; moving objects invalidate their records.
 * Changed records are scattered by compute into resident storage, without a full
 * static-batch upload. Use normal Spatial setters; directly mutated transforms
 * require forceRefresh, just as with ordinary scene updates.
 * Control-free, fully supported subtrees bypass CPU queue traversal after registration.
 * Viewports with SceneProcessors retain legacy queue traversal for compatibility.
 * A plain Node root automatically receives an incremental child-update index
 * while enabled; disabling/cleanup restores the original index state. Existing
 * application-enabled indices and custom Node subclasses are left alone.
 * Screen-size thresholds and Hi-Z targets use physical render-target pixels on
 * HiDPI displays; the application's logical camera size remains unchanged.
 * Frustum culling first tests the bounding sphere, then refines intersecting
 * instances that have a world-space bounding box. Sphere bounds need no refinement.
 * <pre>{@code
 * // 第一步：手动接管视口时创建管线；普通应用使用 AppSettings 自动策略即可。
 * GpuScenePipeline pipeline = new GpuScenePipeline(assetManager, models);
 * renderManager.setPipeline(viewPort, pipeline);
 * // 第二步：显式启用 GPU 实例剔除和间接绘制；需要计算、存储缓冲和间接绘制能力，否则走原队列。
 * pipeline.setEnabled(true);
 * pipeline.setMaxDistance(200); // 0 禁用距离剔除，按包围球最近距离判断。
 * pipeline.setMinPixels(2); // 0 禁用屏幕尺寸剔除。
 * pipeline.setFrustumCulling(true); // 默认开启，球体通过后可用世界包围盒进一步剔除。
 * // 第三步：移动模型后正常 updateGeometricState；GPU 数据随绘制更新。
 * // 第四步：关闭后使用原材质，释放 GPU 专用缓存，不修改源模型。
 * pipeline.setEnabled(false);
 * // 第五步：彻底恢复原 viewport 管线选择；引擎调用 cleanup。
 * renderManager.setPipeline(viewPort, null);
 * }</pre>
 */
public final class GpuScenePipeline implements OpaquePipeline {
    private final AssetManager assets;
    private final Spatial root;
    private final OpaquePipeline shading;
    private final List<Batch> batches = new ArrayList<>();
    private final List<VisibilityDispatch> dispatches = new ArrayList<>();
    private final Map<FastInstancedNode.Batch, FastVisibility> fastLayers = new LinkedHashMap<>();
    private final VisibilityInputs visibilityInputs = new VisibilityInputs();
    private final Set<Geometry> handled = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Geometry, Batch> owners = new IdentityHashMap<>();
    private final Set<Spatial> ownedSubtrees = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Spatial> dirtySpatials = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Spatial> ownershipChanges = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Spatial> structuralChanges = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Batch> changedBatches = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Material, Material> canonicalMaterials = new IdentityHashMap<>();
    private final List<Material> materialRepresentatives = new ArrayList<>();
    private final Map<Material, MaterialWatch> materialWatches = new IdentityHashMap<>();
    private final Map<Geometry, Material> watchedGeometries = new IdentityHashMap<>();
    private final Map<InstancedGeometry, List<Geometry>> instanceGroups = new IdentityHashMap<>();
    private final Map<Geometry, InstancedGeometry> instanceSources = new IdentityHashMap<>();
    private final Set<InstancedGeometry> adoptedGroups = Collections.newSetFromMap(new IdentityHashMap<>());
    private java.util.function.BiFunction<Camera, Geometry, Boolean> instancePredicate =
            InstancedGeometry.getInstanceCullingFunction();

    static final class MaterialWatch {
        long revision;
        int state;
        final Material snapshot;
        final int parameterHash;
        final com.jme3.material.MatParam[] parameters;
        final Set<Geometry> users = Collections.newSetFromMap(new IdentityHashMap<>());

        MaterialWatch(Material material) {
            revision = material.getContentRevision();
            state = material.getAdditionalRenderState().contentHashCode();
            snapshot = material.clone();
            com.jme3.util.clone.Cloner cloner = new com.jme3.util.clone.Cloner();
            for (com.jme3.material.MatParam parameter : snapshot.getParams()) {
                Object value = parameter.getValue();
                if (value != null && (value.getClass().isArray()
                        || value.getClass().getPackageName().equals("com.jme3.math"))) {
                    parameter.setValue(cloner.clone(value));
                }
            }
            parameterHash = parameterHash(material);
            // Keep the source slot order. A restored binding usually returns to
            // the same slot, so stable inputs need no per-parameter hash lookup.
            com.jme3.util.ListMap<String, com.jme3.material.MatParam> values = material.getParamsMap();
            parameters = new com.jme3.material.MatParam[values.size()];
            for (int i = 0; i < parameters.length; i++) {
                parameters[i] = snapshot.getParam(values.getKey(i));
            }
        }

        boolean changed(Material material) {
            if (state != material.getAdditionalRenderState().contentHashCode()) {
                return true;
            }
            if (revision == material.getContentRevision()) {
                return false;
            }
            // The editor restores its temporary material bindings after each frame.
            // Compare the effective values so reapplying them does not rebuild the mesh buffers.
            // Each render pass selects its own active technique.
            com.jme3.util.ListMap<String, com.jme3.material.MatParam> values = material.getParamsMap();
            if (snapshot.isTransparent() != material.isTransparent()
                    || !Objects.equals(snapshot.getOpaqueMaskedOverride(), material.getOpaqueMaskedOverride())
                    || snapshot.isReceivesShadows() != material.isReceivesShadows()
                    || snapshot.isBindlessTextures() != material.isBindlessTextures()
                    || parameters.length != values.size()) {
                return true;
            }
            int currentHash = 0;
            boolean trackedSlots = values.getContentRevision() >= 0;
            for (int i = 0; i < parameters.length; i++) {
                com.jme3.material.MatParam parameter = parameters[i];
                com.jme3.material.MatParam current = trackedSlots ? values.getValue(i) : null;
                if (current == null || !parameter.getName().equals(current.getName())) {
                    current = values.get(parameter.getName());
                }
                if (current == null || parameter.getVarType() != current.getVarType()
                        || !Objects.deepEquals(parameter.getValue(), current.getValue())) {
                    return true;
                }
                // Check the hash while walking the values so we only traverse them once.
                // Texture identity is significant; array values are compared by content.
                currentHash += current.hashCode();
                if (parameter.getValue() instanceof com.jme3.texture.Texture
                        || parameter.getValue() instanceof BufferObject) {
                    if (parameter.getValue() != current.getValue() || !parameter.equals(current)) {
                        return true;
                    }
                }
            }
            if (currentHash != parameterHash) {
                return true;
            }
            revision = material.getContentRevision();
            return false;
        }

        private static int parameterHash(Material material) {
            int hash = 0;
            // Read by index: do not expose a mutable collection view just to hash.
            com.jme3.util.ListMap<String, com.jme3.material.MatParam> values = material.getParamsMap();
            for (int i = 0; i < values.size(); i++) {
                hash += values.getValue(i).hashCode();
            }
            return hash;
        }
    }

    @Override
    public void prepareSceneQueue() {
        shading.prepareSceneQueue();
        if (instancePredicate != InstancedGeometry.getInstanceCullingFunction()) {
            instancePredicate = InstancedGeometry.getInstanceCullingFunction();
            for (InstancedGeometry group : instanceGroups.keySet()) {
                refreshSubtree(group);
            }
        }
        for (Map.Entry<Material, MaterialWatch> entry : materialWatches.entrySet()) {
            Material material = entry.getKey();
            MaterialWatch watch = entry.getValue();
            if (watch.changed(material)) {
                for (Geometry geometry : watch.users) {
                    refreshSubtree(geometry);
                }
            }
        }
    }

    private void watch(Geometry geometry) {
        Material material = geometry.getMaterial();
        if (material != null && !watchedGeometries.containsKey(geometry)
                && (!geometry.isGrouped() || instanceSources.containsKey(geometry))
                && !(geometry instanceof com.jme3.scene.instancing.InstancedGeometry)
                && geometry.getMesh() != null && !geometry.getMesh().isAnimated()
                && geometry.getMesh().getMorphTargets().length == 0
                && material.getMaterialDef().getMaterialParam("UseInstancing") != null) {
            watchedGeometries.put(geometry, material);
            materialWatches.computeIfAbsent(material, MaterialWatch::new).users.add(geometry);
        }
    }

    private final SceneChangeListener sceneListener = (spatial, change) -> {
        if (change == SceneChangeListener.Change.ATTACHED || change == SceneChangeListener.Change.DETACHING
                || change == SceneChangeListener.Change.RENDERING) {
            refreshSubtree(spatial);
            worldLodDirty = true;
        } else if (change == SceneChangeListener.Change.TRANSFORM || change == SceneChangeListener.Change.BOUNDS) {
            enqueueDirty(spatial);
        }
    };
    private int temporalFrame;
    private RenderManager manager;
    private ViewPort viewport;
    private boolean enabled;
    private long fullRegistrationCount;
    private long batchBuildCount;
    private boolean ownsUpdateIndex;
    private boolean frustum = true;
    private boolean occlusion;
    private boolean multiDrawIndirect;
    private boolean materialMerging;

    /**
     * Merges distinct materials only when definition, technique, parameter values
     * and render state are equivalent. Default false. Generic j3md materials work
     * without special shader code. Different colors/textures/state remain separate;
     * this does not imply a shader-specific GPU material parameter table.
     * Equivalence is cached by identity during registration, never by pixel-data
     * hashing per frame. Material setters are tracked automatically; in-place value
     * edits require reassignment or refreshSubtree. Render-thread only.
     * <pre>{@code
     * // 第一步：独立材质实例可保留各自所有权，不必手工替换为同一对象。
     * secondGeometry.setMaterial(firstGeometry.getMaterial().clone());
     * // 第二步：允许参数完全兼容的材质合批；纹理或颜色不同的材质仍分开。
     * pipeline.setMaterialMerging(true);
     * // 第三步：setter 修改材质会自动重新判断分组，避免沿用旧参数。
     * secondGeometry.getMaterial().setColor("Diffuse", ColorRGBA.Red);
     * // 第四步：关闭恢复按材质对象身份分组，不修改源材质。
     * pipeline.setMaterialMerging(false);
     * }</pre>
     */
    public void setMaterialMerging(boolean enabled) {
        if (materialMerging != enabled) {
            materialMerging = enabled;
            rebuild();
        }
    }

    /** @return whether the materials can share an instance batch based on their values */
    public boolean isMaterialMerging() {
        return materialMerging;
    }

    private Material canonical(Material material) {
        if (!materialMerging) {
            return material;
        }
        Material cached = canonicalMaterials.get(material);
        if (cached != null) {
            return cached;
        }
        for (Material representative : materialRepresentatives) {
            if (representative.isReceivesShadows() == material.isReceivesShadows()
                    && representative.contentEquals(material)) {
                canonicalMaterials.put(material, representative);
                return representative;
            }
        }
        materialRepresentatives.add(material);
        canonicalMaterials.put(material, material);
        return material;
    }

    private boolean meshMerging;
    private boolean commandCompaction;

    /**
     * Requests GPU compaction of nonempty draw commands. Default false; requires
     * MDI and Caps.IndirectDrawCount. Unsupported hardware keeps ordinary MDI,
     * without reading a count back to the CPU. Material/state boundaries remain.
     * Compaction adds compute work and may not benefit short command lists.
     * Render-thread only; switching rebuilds owned buffers and clears frozen data.
     * <pre>{@code
     * // 第一步：启用 GPU Scene 和 MDI；可同时开启跨网格打包。
     * pipeline.setEnabled(true);
     * pipeline.setMultiDrawIndirect(true);
     * pipeline.setMeshMerging(true);
     * // 第二步：在 GPU 上移除 instanceCount 为零的命令，并由 GPU 决定提交数量。
     * pipeline.setCommandCompaction(true);
     * // 第三步：关闭作性能对照，普通 MDI 和剔除功能继续工作。
     * pipeline.setCommandCompaction(false);
     * // 第四步：移除管线时引擎释放缓冲；不要自行销毁 GL 对象。
     * renderManager.setPipeline(viewPort, null);
     * }</pre>
     * @param enabled whether empty commands should be removed on supported hardware
     */
    public void setCommandCompaction(boolean enabled) {
        if (commandCompaction != enabled) {
            commandCompaction = enabled;
            rebuild();
        }
    }

    /** @return requested mode; activation also requires MDI and IndirectDrawCount */
    public boolean isCommandCompaction() {
        return commandCompaction;
    }


    /**
     * Requests cross-mesh packing for groups sharing material identity (or equivalent
     * parameters when material merging is enabled), lights,
     * occlusion policies and compatible non-interleaved vertex layouts. Default
     * false. Effective only with multi-draw enabled; incompatible meshes remain
     * separate. Skeletal/morph/transparent objects retain their traditional path.
     * Source vertex/index buffers are untouched; packed storage is pipeline-owned
     * and released on rebuild/disable/cleanup. Render thread only; switching
     * rebuilds registration and invalidates frozen visibility.
     * <pre>{@code
     * // 第一步：不同网格共享同一个材质；不同渲染状态不会强制合并。
     * tankGeometry.setMaterial(sharedMaterial);
     * boatGeometry.setMaterial(sharedMaterial);
     * // 第二步：开启 MDI，再允许兼容顶点格式的网格打包到共享缓冲。
     * pipeline.setMultiDrawIndirect(true);
     * pipeline.setMeshMerging(true);
     * // 第三步：关闭跨网格合并作对照；同网格 LOD 的 MDI 仍可保留。
     * pipeline.setMeshMerging(false);
     * // 第四步：改动源网格数据后 rebuild，重新生成打包缓冲。
     * pipeline.rebuild();
     * }</pre>
     * @param enabled whether compatible distinct meshes may share a draw packet
     */
    public void setMeshMerging(boolean enabled) {
        if (meshMerging != enabled) {
            meshMerging = enabled;
            rebuild();
        }
    }

    /** @return requested cross-mesh mode; also requires multi-draw to be enabled */
    public boolean isMeshMerging() {
        return meshMerging;
    }

    private boolean bindlessTextures;

    /**
     * Requests bindless sampling on owned material clones. Default false; GPU Scene
     * remains usable with the option off or without ARB_bindless_texture support.
     * Original material definitions, lighting and render path remain unchanged.
     * Renderer-owned bounded snapshots retain mutable source textures; GPU-only
     * targets and cache exhaustion fall back to ordinary texture units. See
     * Material.setBindlessTextures for residency and memory details. Render-thread
     * only; changes rebuild registration and invalidate frozen visibility.
     * <pre>{@code
     * // 第一步：GPU Scene 和 Bindless 是独立开关，不支持 Bindless 不会关闭 GPU Scene。
     * pipeline.setEnabled(true);
     * pipeline.setBindlessTextures(true);
     * // 第二步：统计实际驻留纹理；数量为零可能是硬件/资源回退。
     * int resident = renderManager.getRenderer().getBindlessTextureCount();
     * // 第三步：恢复普通纹理绑定，实例化、GPU 剔除和间接绘制继续运行。
     * pipeline.setBindlessTextures(false);
     * }</pre>
     * @param enabled whether to request bindless material sampling
     */
    public void setBindlessTextures(boolean enabled) {
        if (bindlessTextures != enabled) {
            bindlessTextures = enabled;
            rebuild();
        }
    }

    /** @return whether bindless was requested; individual textures can still use units */
    public boolean isBindlessTextures() {
        return bindlessTextures;
    }


    /**
     * Enables shared-index LOD multi-draw submission. Disabled by default.
     * Material, mesh and light groups remain separate; this does not combine
     * incompatible shader/state bindings. Requires the same OpenGL 4.3 GPU Scene
     * capability; disabled GPU Scene retains its traditional rendering fallback.
     * Changing the option rebuilds registration and invalidates frozen visibility.
     * Render thread only. Packed indices are pipeline-owned; source assets are unchanged.
     * <pre>{@code
     * // 第一步：创建普通 GPU Scene，继续使用原材质和 Forward/Deferred 管线。
     * GpuScenePipeline gpu = new GpuScenePipeline(assetManager, models);
     * renderManager.setPipeline(viewPort, gpu);
     * gpu.setEnabled(true);
     * // 第二步：指定 GPU LOD 阈值，再合并同一批次的 LOD 间接命令。
     * gpu.setLodThresholds(80, 30, 10, 3);
     * gpu.setMultiDrawIndirect(true);
     * // 第三步：对照测试恢复逐条间接绘制；场景、材质及剔除配置保持不变。
     * gpu.setMultiDrawIndirect(false);
     * // 第四步：关闭 GPU Scene 则恢复传统绘制，由管线清理打包索引。
     * gpu.setEnabled(false);
     * }</pre>
     * @param enabled whether to combine compatible LOD commands
     */
    public void setMultiDrawIndirect(boolean enabled) {
        if (multiDrawIndirect != enabled) {
            multiDrawIndirect = enabled;
            rebuild();
        }
    }

    /** @return requested multi-draw mode; active GPU Scene also requires OpenGL 4.3 */
    public boolean isMultiDrawIndirect() {
        return multiDrawIndirect;
    }

    private java.util.function.Predicate<Geometry> occluderFilter = geometry -> true;
    private java.util.function.Predicate<Geometry> occlusionQueryFilter = geometry -> true;

    /**
     * Selects registered GPU geometry allowed to write Hi-Z occluder depth.
     * Null restores the default (all compatible geometry with PreShadow).
     * This does not disable normal rendering, shadows, or other culling tests.
     * Policies belong to this viewport pipeline, not to the Geometry globally.
     * Shadow processors retain their own caster selection and do not consume
     * this pipeline's main-view Hi-Z visibility.
     * Evaluated during registration, not every frame. Changing captured filter
     * state requires rebuild(). Setting a filter invalidates the frozen snapshot
     * and registration. Unsupported geometry stays on its existing render path.
     * Call on the render thread, or through Application.enqueue.
     * <pre>{@code
     * // 第一步：只让墙等大型物体写入遮挡深度，仍须提供正确的 PreShadow。
     * pipeline.setOccluderFilter(g -> Boolean.TRUE.equals(g.getUserData("Occluder")));
     * // 第二步：独立决定哪些物体接受查询；不查询不等于跳过视锥/距离剔除。
     * pipeline.setOcclusionQueryFilter(g -> !Boolean.TRUE.equals(g.getUserData("SkipHiZ")));
     * // 第三步：更新标记后通知管线重新注册；标记设置在实际 Geometry 上。
     * wall.setUserData("Occluder", true);
     * wall.setUserData("SkipHiZ", true);
     * pipeline.rebuild();
     * // 第四步：恢复默认，两类角色互相独立，可同时启用或同时关闭。
     * pipeline.setOccluderFilter(null);
     * pipeline.setOcclusionQueryFilter(null);
     * }</pre>
     * @param filter geometry selection, or null for the default
     */
    public void setOccluderFilter(java.util.function.Predicate<Geometry> filter) {
        occluderFilter = filter == null ? geometry -> true : filter;
        rebuild();
    }

    /**
     * Selects registered geometry subjected to Hi-Z queries, independently of
     * occluder participation. Null restores querying all compatible geometry.
     * Non-selected objects still use GPU instancing, LOD, frustum, distance and
     * screen-size tests. See setOccluderFilter for complete usage and lifecycle.
     * Registration evaluates this predicate once per geometry; captured state
     * changes require rebuild(). Must be called on the render thread.
     * @param filter query selection, or null for the default
     * @see #setOccluderFilter(java.util.function.Predicate)
     */
    public void setOcclusionQueryFilter(java.util.function.Predicate<Geometry> filter) {
        occlusionQueryFilter = filter == null ? geometry -> true : filter;
        rebuild();
    }

    private HiZPyramid hiz;
    private HiZMode hiZMode = HiZMode.SAME_FRAME;
    private boolean historyValid;
    private final Matrix4f historyViewProjection = new Matrix4f();

    /**
     * Selects the main-view Hi-Z schedule; SAME_FRAME is the default. This option
     * has no effect while occlusion is disabled. HISTORY_TWO_PHASE uses history
     * only to select occluders, renders their current transforms, then retests
     * every query candidate using current depth. Missing occluders can reduce
     * culling efficiency but cannot hide newly exposed geometry. Query-exempt
     * objects bypass both queries. Shadows never consume these visibility lists.
     * This is a reduced occluder prepass, not reuse of the final scene framebuffer:
     * that framebuffer may include objects excluded by the occluder policy.
     * First frame, resize and rebuild use full eligible current-frame occluders.
     * Setting the mode releases history/registration and invalidates a frozen
     * snapshot. Render thread only; graphics resources remain pipeline-owned.
     * <pre>{@code
     * // 第一步：显式启用主视图 Hi-Z；关闭时任何模式都不会生成深度金字塔。
     * pipeline.setOcclusionCulling(true);
     * // 第二步：历史筛选遮挡体，再用当前深度补测全部候选，不直接沿用历史可见性。
     * pipeline.setHiZMode(HiZMode.HISTORY_TWO_PHASE);
     * // 第三步：保持相机和场景一致，切回同帧模式比较整帧与深度绘制耗时。
     * pipeline.setHiZMode(HiZMode.SAME_FRAME);
     * // 第四步：完全关闭 Hi-Z，保留独立的视锥/距离/屏幕尺寸 GPU 剔除。
     * pipeline.setOcclusionCulling(false);
     * }</pre>
     * @param mode non-null scheduling mode
     */
    public void setHiZMode(HiZMode mode) {
        Objects.requireNonNull(mode, "mode");
        if (hiZMode != mode) {
            hiZMode = mode;
            rebuild();
        }
    }

    /** @return selected schedule; occlusion must also be enabled to execute it */
    public HiZMode getHiZMode() {
        return hiZMode;
    }

    private boolean hizDiagnosticsEnabled;
    private HiZDiagnostics hizDiagnostics;
    private boolean freezeCulling;
    private boolean frozenSnapshot;
    private Camera frozenCamera;

    /**
     * Requests a debug visibility freeze, disabled by default. The next render
     * captures current instance transforms, Hi-Z and indirect commands; subsequent
     * renders use that snapshot while the viewing camera remains free to move.
     * This freezes GPU-managed geometry only, not simulation, fallback geometry,
     * material animation or lights. Scene mutations accumulate until unfreeze.
     * Resource-rebuilding configuration changes capture a new snapshot. Render thread only.
     * <pre>{@code
     * // 第一步：在需要观察的位置按键请求冻结，下一次绘制捕获完整快照。
     * pipeline.setCullingFrozen(true);
     * // 第二步：等待 isCullingSnapshotFrozen，再移动观察相机查看保留/剔除结果。
     * if (pipeline.isCullingSnapshotFrozen()) {
     *     Camera captureCamera = pipeline.getFrozenCullingCamera();
     * }
     * // 第三步：冻结期间深度纹理和诊断数量保持对应，样本 age 会增长。
     * // 第四步：解除冻结，下一帧重新处理累积的实例变化和当前相机。
     * pipeline.setCullingFrozen(false);
     * }</pre>
     * @param frozen capture and hold the GPU visibility snapshot
     */
    public void setCullingFrozen(boolean frozen) {
        if (freezeCulling != frozen) {
            freezeCulling = frozen;
            frozenSnapshot = false;
            frozenCamera = null;
            if (hizDiagnostics != null) {
                hizDiagnostics.close();
                hizDiagnostics = null;
            }
        }
    }

    /** @return whether the requested frozen snapshot is ready */
    public boolean isCullingSnapshotFrozen() {
        return frozenSnapshot;
    }

    /** @return copy of the capture camera, or null until capture; independent of the viewing camera */
    public Camera getFrozenCullingCamera() {
        return frozenCamera == null ? null : frozenCamera.clone();
    }

    /**
     * Enables optional Hi-Z diagnostics, disabled by default. Samples at most four
     * frames per second using asynchronous command copies and GPU elapsed queries.
     * No blocking readback is performed; a sample stays pending until all results
     * are ready. Active external elapsed-time profiling suppresses new samples to
     * avoid nested queries. Render thread only; disabling releases diagnostic data.
     * <pre>{@code
     * // 第一步：启用遮挡，再按需开启诊断；正式运行可以关闭诊断。
     * pipeline.setOcclusionCulling(true);
     * pipeline.setHiZDiagnosticsEnabled(true);
     * // 第二步：每帧读取已完成的快照；null 表示尚无结果，不要等待。
     * HiZStatistics sample = pipeline.getHiZStatistics();
     * if (sample != null) {
     *     long rejected = sample.getOccluded();
     *     double gpuMs = sample.getTotalMilliseconds();
     * }
     * // 第三步：可视化工具借用某层深度纹理，不拥有/销毁它。
     * int count = pipeline.getHiZLevelCount();
     * if (count > 0) {
     *     Texture2D level = pipeline.getHiZLevel(0);
     * }
     * // 第四步：关闭诊断不会关闭遮挡剔除。
     * pipeline.setHiZDiagnosticsEnabled(false);
     * }</pre>
     * @param enabled collect nonblocking Hi-Z count/timing samples
     */
    public void setHiZDiagnosticsEnabled(boolean enabled) {
        hizDiagnosticsEnabled = enabled;
        if (!enabled && hizDiagnostics != null) {
            hizDiagnostics.close();
            hizDiagnostics = null;
        }
    }

    /** @return last completed sample, or null when disabled/not ready; see diagnostic usage above */
    public HiZStatistics getHiZStatistics() {
        return hizDiagnostics == null ? null : hizDiagnostics.latest();
    }

    /** @return available pyramid levels; zero before the first Hi-Z render or after disable */
    public int getHiZLevelCount() {
        return hiz == null ? 0 : hiz.levels.size();
    }

    /**
     * Borrows a pyramid texture for debug display. Level zero is standard hardware
     * depth; subsequent levels store the maximum of their covered depth samples.
     * Valid only until resize, rebuild, disable or cleanup. Reacquire every frame.
     * See setHiZDiagnosticsEnabled for a complete usage example; render thread only.
     * @param level index in [0, getHiZLevelCount())
     * @return borrowed texture; do not dispose or change sampler settings
     */
    public com.jme3.texture.Texture2D getHiZLevel(int level) {
        if (hiz == null || level < 0 || level >= hiz.levels.size()) {
            throw new IllegalArgumentException("Hi-Z level unavailable");
        }
        return hiz.levels.get(level);
    }
    private boolean rebuild = true;
    private float maxDistance;
    private float minPixels;
    private float[] lodThresholds = new float[0];
    private static final float[] DEFAULT_WORLD_LOD_THRESHOLDS = {80, 30, 10, 3};
    private boolean useWorldLod;
    private boolean worldLodDirty = true;
    private final GpuLodScales lodScales = new GpuLodScales();
    private final List<com.jme3.post.WorldSettings> lodWorlds = new ArrayList<>();
    private com.jme3.post.WorldSettings lodWorld;
    private long lodWorldRevision = -1;

    /**
     * Lets the automatic viewport pipeline read LOD thresholds from its scene.
     * The highest priority threshold list remains shared. Each instance uses
     * its nearest enabled {@link com.jme3.post.WorldSettings#setGpuLodThresholdScale(float) scale}
     * or the viewport project multiplier. Call before installation. Manually
     * configured pipelines use their own thresholds by default.
     */
    public void useWorldLodThresholds() {
        useWorldLod = true;
        setLodThresholds(DEFAULT_WORLD_LOD_THRESHOLDS);
    }

    /** @return a copy of the automatic GPU Scene's default pixel thresholds */
    public static float[] getDefaultWorldLodThresholds() {
        return DEFAULT_WORLD_LOD_THRESHOLDS.clone();
    }

    /**
     * Selects existing mesh LODs by projected bounding-sphere diameter in pixels.
     * Empty thresholds (default) use LOD0. Up to seven strictly decreasing positive
     * thresholds select up to eight levels. Missing mesh levels clamp to the last
     * available level; meshes without LOD data use their original indices. Changes
     * rebuild owned GPU buffers on the render thread. No mesh simplification occurs
     * at runtime. Each level reserves an instance-output segment, trading memory for
     * GPU-only compaction without readback. Transitions are discrete, without fading.
     * <pre>{@code
     * // 第一步：加载包含离线 LOD 索引的 j3o，材质不需要特殊 LOD 着色器。
     * Spatial model = assetManager.loadModel("Models/Tank/LodTank.j3o");
     * // 第二步：80px 以上使用 LOD0，依次在 80/30/10/3px 切换到后续级别。
     * pipeline.setLodThresholds(80, 30, 10, 3);
     * // 第三步：可独立关闭距离剔除；LOD 仍会降低远处模型的面数。
     * pipeline.setMaxDistance(0);
     * // 第四步：传空参数恢复 LOD0，便于同相机画质/性能对比。
     * pipeline.setLodThresholds();
     * }</pre>
     * @param pixels decreasing screen-diameter thresholds, copied by the pipeline
     */
    public void setLodThresholds(float... pixels) {
        validateLodThresholds(pixels);
        if (!Arrays.equals(lodThresholds, pixels)) {
            lodThresholds = pixels.clone();
            clear();
        }
    }

    /**
     * Checks the same pixel thresholds accepted by the pipeline and WorldSettings.
     * @param pixels projected diameters in pixels
     */
    public static void validateLodThresholds(float... pixels) {
        Objects.requireNonNull(pixels);
        if (pixels.length > 7) {
            throw new IllegalArgumentException("At most seven LOD transitions");
        }
        float previous = Float.POSITIVE_INFINITY;
        for (float value : pixels) {
            if (!Float.isFinite(value) || value <= 0 || value >= previous) {
                throw new IllegalArgumentException("LOD thresholds must be positive and strictly decreasing");
            }
            previous = value;
        }
    }

    public GpuScenePipeline(AssetManager assets, Spatial root) {
        this(assets, root, new com.jme3.renderer.pipeline.OpaqueForwardPipeline());
    }

    /**
     * Decorates a separately owned shading pipeline, without replacing material techniques.
     * <pre>{@code
     * // 第一步：选择着色路径，GPU 剔除与 Forward/Deferred 无关。
     * OpaquePipeline shading = new DeferredPipeline(assetManager, renderManager.getDeferredShadingModels());
     * // 第二步：装饰这条路径，只改变队列提交方式；关闭 GPU 后仍用同一 shading。
     * GpuScenePipeline gpu = new GpuScenePipeline(assetManager, models, shading);
     * renderManager.setPipeline(viewPort, gpu);
     * gpu.setEnabled(true);
     * gpu.setEnabled(false); // 着色路径保持不变。
     * // 第三步：不要另行安装/清理 shading，生命周期由 gpu 装饰器负责。
     * }</pre>
     * @param assets asset manager
     * @param root borrowed scene subtree
     * @param shading exclusively owned downstream shading pipeline
     */
    public GpuScenePipeline(AssetManager assets, Spatial root, OpaquePipeline shading) {
        this.shading = Objects.requireNonNull(shading);
        this.assets = Objects.requireNonNull(assets);
        this.root = Objects.requireNonNull(root);
    }

    /**
     * Returns the borrowed downstream shading pipeline for diagnostics/configuration.
     * Never initialize/cleanup/install it separately: this decorator owns lifecycle.
     * <pre>{@code
     * // 第一步：获取当前视口管线；自动 GPU Scene 是外层装饰器。
     * OpaquePipeline selected = renderManager.getPipeline(viewPort);
     * // 第二步：穿过装饰器查看实际 Forward/Deferred 管线，不改变其所有权。
     * while (selected instanceof GpuScenePipeline) {
     *     selected = ((GpuScenePipeline) selected).getShadingPipeline();
     * }
     * }</pre>
     * @return downstream shading pipeline, never null
     */
    public OpaquePipeline getShadingPipeline() {
        return shading;
    }

    /** Enables GPU Scene. Disabling releases the resources owned by this pipeline immediately. */
    public void setEnabled(boolean enabled) {
        if (this.enabled != enabled) {
            this.enabled = enabled;
            clear();
            if (root.getClass() == Node.class) {
                Node node = (Node) root;
                if (enabled && !node.isIncrementalUpdatesEnabled()) {
                    node.setIncrementalUpdatesEnabled(true);
                    ownsUpdateIndex = true;
                } else if (!enabled && ownsUpdateIndex) {
                    node.setIncrementalUpdatesEnabled(false);
                    ownsUpdateIndex = false;
                }
            }
        }
    }

    /**
     * CPU-only lifetime counter of full scene registrations, including explicit
     * rebuild/enable cycles. It is not reset on disable and never reads GPU data.
     * Attach/detach should only increase batch builds, not this counter.
     * Read on the application/render thread after the frame has rendered.
     * <pre>{@code
     * // 第一步：记录当前计数，然后挂载新场景块。
     * long previous = pipeline.getFullRegistrationCount();
     * world.attachChild(chunk);
     * // 第二步：下一帧渲染结束后读取，应与 previous 相同（增量注册）。
     * long current = pipeline.getFullRegistrationCount();
     * long rebuiltBatches = pipeline.getBatchBuildCount();
     * // 第三步：诊断只读，无 GPU 等待，不需要释放任何对象。
     * }</pre>
     * @return cumulative full registrations for this pipeline instance
     */
    public long getFullRegistrationCount() {
        return fullRegistrationCount;
    }

    /**
     * CPU-only cumulative count of initialized/rebuilt batches. See
     * getFullRegistrationCount for the streaming diagnostic example. Render-thread
     * reads; no reset on disable, GPU synchronization or ownership transfer.
     * @return batch builds including first registration and structural edits
     */
    public long getBatchBuildCount() {
        return batchBuildCount;
    }

    /** @return requested GPU Scene setting; call {@link #isActive()} for the actual backend state */
    public boolean isEnabled() {
        return enabled;
    }

    /** @return whether enabled and the current backend supports the GPU path */
    public boolean isActive() {
        return enabled && manager != null && supportsBackend(manager.getRenderer());
    }

    /**
     * Checks the base backend capabilities used by automatic and manual GPU Scene.
     * OpenGL4.3 retains its existing eligibility; other backends must advertise the
     * individual compute, storage, instancing, indirect and GLSL input contracts.
     * Bindless textures and indirect-count compaction have additional optional
     * checks. This does not certify every material or mesh as eligible.
     * <pre>{@code
     * // 第一步：在渲染线程检查当前后端，不能用 OpenGL 版本代替通用能力。
     * boolean supported = GpuScenePipeline.supportsBackend(renderer);
     * // 第二步：启用后检查 isActive；不支持的模型仍走原队列。
     * pipeline.setEnabled(supported);
     * // 第三步：关闭后恢复原提交路径。
     * pipeline.setEnabled(false);
     * }</pre>
     * @param renderer renderer to inspect on its owning thread
     * @return whether the base GPU Scene operations are available
     */
    public static boolean supportsBackend(Renderer renderer) {
        EnumSet<Caps> caps = renderer.getCaps();
        return caps.contains(Caps.OpenGL43) || caps.contains(Caps.ComputeShader)
                && caps.contains(Caps.ShaderStorageBufferObject) && caps.contains(Caps.MeshInstancing)
                && caps.contains(Caps.IndirectDraw) && caps.contains(Caps.GLSL430);
    }

    /**
     * Returns registered geometry instances without synchronizing with the GPU.
     * This is an input count, not the post-culling visible count; populated after
     * the first active render. Render thread only.
     * <pre>{@code
     * // 第一步：在 simpleRender 中读取输入规模，不执行 GPU 回读。
     * int submitted = pipeline.getInstanceCount();
     * // 第二步：同时检查批次数；一个模型可能包含多个 Geometry。
     * int batches = pipeline.getBatchCount();
     * }</pre>
     * @return registered instances including live fast-layer slots, zero before registration
     */
    public int getInstanceCount() {
        int count = handled.size() - fastLayers.size();
        for (FastVisibility layer : fastLayers.values()) {
            count += layer.source.getNumInstances();
        }
        return count;
    }

    /**
     * Returns indirect batches, not total render passes or driver draw calls.
     * Use with {@link #getInstanceCount()} as shown in its usage example.
     * @return current mesh/material/light grouping count
     */
    public int getBatchCount() {
        return batches.size() + fastLayers.size();
    }

    /**
     * Synchronously reads the number of submitted indirect commands for diagnostics.
     * Unlike API draw calls, this counts each command within MDI. Empty commands
     * are included when compaction is disabled/unavailable. Not a per-frame HUD API:
     * readback can stall. Call after rendering, outside performance measurements.
     * <pre>{@code
     * // 第一步：完成至少一帧绘制；未注册时返回零。
     * // 第二步：仅在验证阶段读取，比较压缩开关前后的命令数量。
     * int submitted = pipeline.readSubmittedCommandCount();
     * // 第三步：正常运行时停止读取，避免 CPU 等待 GPU。
     * }</pre>
     * @return commands submitted per opaque draw of this viewport
     */
    public int readSubmittedCommandCount() {
        int total = 0;
        for (FastVisibility layer : fastLayers.values()) {
            if (!layer.source.isEmpty()) {
                total += layer.packets.size();
            }
        }
        java.nio.ByteBuffer bytes = com.jme3.util.BufferUtils.createByteBuffer(4);
        for (Batch batch : batches) {
            if (batch.plan == null) {
                continue;
            }
            if (batch.dispatch.compact == null) {
                total += batch.proxies.size();
            } else {
                bytes.clear();
                manager.getRenderer().readBufferData(batch.dispatch.drawCount, 0, bytes);
                total += bytes.getInt(0);
            }
        }
        return total;
    }

    /**
     * Blocking diagnostic readback, never required by rendering. Call after drawing.
     * <pre>{@code
     * // 测试模式在 simpleRender 中读取 Compute 写入的真实可见数量。
     * int visible = pipeline.readVisibleCount();
     * // 正常游戏不要逐帧调用：此方法会等待 GPU，影响性能测量。
     * }</pre>
     * @return visible geometry instances summed over all indirect batches
     */
    public int readVisibleCount() {
        return (int) readCommandTotal(false);
    }

    /**
     * Reads triangles submitted by the current indirect commands, once per batch.
     * This blocking diagnostic excludes fallback geometry and additional shading,
     * shadow or depth passes. It does not count rasterized fragments. Render thread
     * only, after drawing; zero if disabled. Never use in a timed frame loop.
     * <pre>{@code
     * // 第一步：完成固定相机的计时区间，再读取绘制工作量。
     * long triangles = pipeline.readVisibleTriangleCount();
     * // 第二步：改变距离剔除配置，重新预热和计时，比较两次三角形数量。
     * pipeline.setMaxDistance(0);
     * // 第三步：读取会同步 GPU；不要把该帧计入性能均值。
     * }</pre>
     * @return submitted triangle count for one execution of each indirect command
     */
    public long readVisibleTriangleCount() {
        return readCommandTotal(true);
    }

    private long readCommandTotal(boolean triangles) {
        if (!isActive()) {
            return 0;
        }
        java.nio.ByteBuffer bytes = com.jme3.util.BufferUtils.createByteBuffer(8);
        long count = 0;
        for (FastVisibility layer : fastLayers.values()) {
            if (!layer.source.isEmpty()) {
                for (int level = 0; level < layer.packets.size(); level++) {
                    bytes.clear();
                    manager.getRenderer().readBufferData(layer.commands, level * 20L, bytes);
                    count += (long) bytes.getInt(4) * (triangles ? bytes.getInt(0) / 3 : 1);
                }
            }
        }
        for (Batch batch : batches) {
            bytes.clear();
            for (int level = 0; level < batch.proxies.size(); level++) {
                bytes.clear();
                manager.getRenderer().readBufferData(batch.dispatch.commands, (batch.firstDraw + level) * 20L, bytes);
                count += (long) bytes.getInt(4) * (triangles ? bytes.getInt(0) / 3 : 1);
            }
        }
        com.jme3.util.BufferUtils.destroyDirectBuffer(bytes);
        return count;
    }

    /**
     * Enables current-frame standard-depth Hi-Z occlusion; default false.
     * Only materials providing PreShadow participate as depth occluders. Others
     * remain visible candidates. SAME_FRAME is the default; setHiZMode can select
     * history-assisted occluder selection. Both retain an occluder depth prepass.
     * <pre>{@code
     * // 第一步：开启 GPU Scene，再按需打开当前帧 Hi-Z。
     * pipeline.setEnabled(true);
     * pipeline.setOcclusionCulling(true);
     * // 第二步：自定义材质提供正确的 PreShadow 技术，包括位移/alpha 测试。
     * // 未提供该技术的模型不贡献遮挡深度，不会被强制换成简化材质。
     * // 第三步：关闭遮挡仅跳过深度链路，其他 GPU 剔除仍可用。
     * pipeline.setOcclusionCulling(false);
     * }</pre>
     * @param enabled current-frame depth occlusion
     */
    public void setOcclusionCulling(boolean enabled) {
        if (occlusion != enabled) {
            setCullingFrozen(false);
        }
        occlusion = enabled;
        if (!enabled && hizDiagnostics != null) {
            hizDiagnostics.close();
            hizDiagnostics = null;
        }
        if (!enabled && hiz != null) {
            hiz.close();
            hiz = null;
        }
    }

    /**
     * Caps all adopted draws independently of their inherited distance.
     * @param distance world-space cutoff; zero disables this global cap (default)
     * @see Spatial#setDistanceCull(float)
     */
    public void setMaxDistance(float distance) {
        if (!Float.isFinite(distance) || distance < 0) {
            throw new IllegalArgumentException("Invalid distance");
        }
        maxDistance = distance;
    }

    /** @param pixels minimum projected sphere diameter; zero disables it and is the default */
    public void setMinPixels(float pixels) {
        if (!Float.isFinite(pixels) || pixels < 0) {
            throw new IllegalArgumentException("Invalid pixel cutoff");
        }
        minPixels = pixels;
    }

    /**
     * Enables the GPU sphere test and the subsequent world-space AABB test for
     * box bounds. The default is enabled; see the class usage example.
     * @param enabled whether to cull against the view frustum
     */
    public void setFrustumCulling(boolean enabled) {
        frustum = enabled;
    }

    /**
     * Re-registers one subtree after material, mesh, light or queue-policy edits.
     * Normal attach/detach/reparent and material/queue setters are automatic; movement
     * uses transform setters and never needs this call. Registration occurs after
     * geometric state update, before drawing. Unaffected batches remain resident;
     * affected batches (maximum 65,536 geometries) are rebuilt. Render-thread only.
     * <pre>{@code
     * // 第一步：后台读取场景块后，在应用线程挂载；自动增量注册。
     * app.enqueue(() -> {

     *     world.attachChild(loadedChunk);

     *     return null;

     * });
     * // 第二步：卸载时正常 detach，自动移除实例并释放空批次的专用缓冲。
     * world.detachChild(oldChunk);
     * // 第三步：如果修改已注册对象的材质/网格/队列策略，只刷新受影响子树。
     * geometry.setMaterial(replacementMaterial);
     * pipeline.refreshSubtree(geometry);
     * // 第四步：移动不需要刷新注册，正常变换 API 即可。
     * loadedChunk.move(10, 0, 0);
     * }</pre>
     * @param subtree subtree whose registration policy or resources changed
     */
    public void refreshSubtree(Spatial subtree) {
        Objects.requireNonNull(subtree, "subtree");
        structuralChanges.add(subtree);
        if (subtree instanceof Geometry && !(subtree instanceof InstancedGeometry)) {
            Geometry source = (Geometry) subtree;
            InstancedGeometry group = instanceSources.get(source);
            if (group == null) {
                for (Spatial parent = source.getParent(); parent != null; parent = parent.getParent()) {
                    if (parent instanceof InstancedNode) {
                        group = ((InstancedNode) parent).getInstanceBatch(source);
                        if (group != null) {
                            break;
                        }
                    }
                }
            }
            if (group != null) {
                structuralChanges.add(group);
                ownedSubtrees.remove(group);
                ownershipChanges.add(group);
            }
        }
        for (Spatial ancestor = subtree; ancestor != null; ancestor = ancestor.getParent()) {
            ownedSubtrees.remove(ancestor);
            ownershipChanges.add(ancestor);
        }
    }

    /**
     * Invalidates registration and releases exclusive GPU resources. Normal
     * hierarchy/material/light/control/queue setters already invalidate automatically.
     * Use this for deliberate full cache reset, or refreshSubtree for in-place edits.
     * Render thread only; do not call every frame or for ordinary transform setters.
     * Conservative batch bounds become tight again at the next registration.
     * <pre>{@code
     * // 第一步：正常运动直接使用场景 API，增量更新不需要 rebuild。
     * model.setLocalTranslation(10, 0, 0);
     * // 第二步：材质/队列 setter 自动重新判断兼容路径。
     * geometry.setQueueBucket(RenderQueue.Bucket.Transparent);
     * // 第三步：确实需要全量重置缓存时才调用，不要每帧调用。
     * pipeline.rebuild();
     * // 第三步：下一帧自动注册；无需手动初始化/上传 GPU 资源。
     * }</pre>
     */
    public void rebuild() {
        clear();
    }

    @Override
    public void initialize(RenderManager manager, ViewPort viewport) {
        worldLodDirty = true;
        this.manager = manager;
        this.viewport = viewport;
        shading.initialize(manager, viewport);
        root.addSceneChangeListener(sceneListener);
    }

    @Override
    public boolean isInitialized() {
        return manager != null;
    }

    @Override
    public void reshape(int width, int height) {
        historyValid = false;
        shading.reshape(width, height);
    }

    @Override
    public void render(RenderQueue queue) {
        prepareQueue(queue);
        shading.render(queue);
        commitTemporal();
    }

    /**
     * Scene-thread ownership check for InstancedNode. Processors may still
     * need the packet in their queue. Defer its legacy transform writes until
     * an actual fallback draw. See the class example for switching views.
     * @param group generated packet
     * @return whether GPU Scene has registered this packet's sources
     */
    public boolean ownsInstanceGroup(InstancedGeometry group) {
        return isActive() && !rebuild && adoptedGroups.contains(group) && !structuralChanges.contains(group);
    }

    @Override
    public boolean handlesSceneQueue(Spatial subtree) {
        if (subtree instanceof InstancedGeometry && viewport != null && viewport.getProcessors().isEmpty()
                && ownsInstanceGroup((InstancedGeometry) subtree)) {
            return true;
        }
        return isActive() && !rebuild && viewport.getProcessors().isEmpty()
                && (ownedSubtrees.contains(subtree) || shading.handlesSceneQueue(subtree));
    }

    @Override
    public void appendPasses(com.jme3.renderer.framegraph.FrameGraph graph, RenderQueue queue) {
        graph.addPass("GpuScene/CullAndCompact", context -> prepareQueue(queue)).sideEffect();
        graph.addExpansionPass("GpuScene/Shading", current -> shading.appendPasses(current, queue));
        if (viewport.getTemporalScene() != null) {
            graph.addPass("GpuScene/TemporalCommit", context -> commitTemporal()).sideEffect();
        }
    }

    /** Checks GPU history ownership across the viewport's nested scene roots. */
    public boolean ownsTemporalGeometry(Geometry geometry) {
        for (OpaquePipeline layer = this; layer instanceof GpuScenePipeline; ) {
            GpuScenePipeline gpu = (GpuScenePipeline) layer;
            if (gpu.handled.contains(geometry) && gpu.isActive()) {
                return true;
            }
            layer = gpu.shading;
        }
        return false;
    }

    /**
     * Reuses the current view's indirect LOD draws for an editor overlay. Call
     * on the rendering thread after this view has rendered, before any new
     * visibility pass. The mask uses the current framebuffer and camera.
     * No packets are exposed and no readback or culling is performed.
     * <pre>{@code
     * // 第一步：在主视图绘制后，绑定编辑器选中遮罩和支持实例化的材质。
     * // 第二步：复用主视图可见数据。未被 GPUScene 接管时使用现有 CPU 绘制缓冲。
     * if (!gpu.renderFastOverlay(batch, mask)
     *         && batch.getNumVisibleInstances() > 0) {
     *     mask.render(batch, manager);
     * }
     * }</pre>
     * @param source selected layer's draw child
     * @param mask separate overlay material with hardware instancing enabled
     * @return true when an active pipeline in this chain owns the batch
     */
    public boolean renderFastOverlay(FastInstancedNode.Batch source, Material mask) {
        for (OpaquePipeline layer = this; layer instanceof GpuScenePipeline; ) {
            GpuScenePipeline gpu = (GpuScenePipeline) layer;
            FastVisibility visibility = gpu.fastLayers.get(source);
            if (visibility != null && gpu.isActive()) {
                if (!source.isEmpty()) {
                    for (GpuSceneGeometry packet : visibility.packets) {
                        mask.render(packet, gpu.manager);
                    }
                }
                return true;
            }
            layer = gpu.shading;
        }
        return false;
    }

    private boolean hasDownstreamGpuScene() {
        for (OpaquePipeline layer = shading; layer instanceof GpuScenePipeline; ) {
            GpuScenePipeline gpu = (GpuScenePipeline) layer;
            if (gpu.isActive()) {
                return true;
            }
            layer = gpu.shading;
        }
        return false;
    }

    private void commitTemporal() {
        if (!isActive() || viewport.getTemporalScene() == null) {
            return;
        }
        for (VisibilityDispatch dispatch : dispatches) {
            if (dispatch.temporalCommit != null) {
                dispatch.temporalCommit.dispatchCompute(manager, (dispatch.count + 63) / 64, 1, 1);
            }
        }
        manager.getRenderer().resourceBarrier(RGIBarrier.STORAGE_BUFFER);
    }

    private void prepareQueue(RenderQueue queue) {
        if (!isActive()) {
            return;
        }
        if (useWorldLod) {
            updateWorldLod();
        }
        temporalFrame++;
        if (viewport.getTemporalScene() == null) {
            for (VisibilityDispatch dispatch : dispatches) {
                dispatch.releaseTemporal();
            }
        }
        // Frozen culling still needs fresh motion attributes.
        boolean submitted = false;
        if (viewport.getTemporalScene() != null || !freezeCulling || !frozenSnapshot || !structuralChanges.isEmpty()) {
            submitted = updateVisibility(queue);
            if (freezeCulling) {
                frozenSnapshot = true;
                frozenCamera = viewport.getCamera().clone();
            }
        } else if (hizDiagnostics != null) {
            hizDiagnostics.poll();
        }
        if (!submitted) {
            submitQueue(queue);
        }
        if (viewport.getTemporalScene() != null) {
            List<Geometry> packets = new ArrayList<>();
            for (FastVisibility layer : fastLayers.values()) {
                if (!layer.source.isEmpty()) {
                    packets.addAll(layer.packets);
                }
            }
            for (Batch batch : batches) {
                for (int draw = 0; draw < batch.drawPacketCount(); draw++) {
                    packets.add(batch.proxies.get(draw));
                }
            }
            viewport.getTemporalScene().registerGpuPackets(handled, packets);
            // Each root registers its packets, but captureScene walks the whole view.
            // Wait for the last active root so new GPU owners are known this frame.
            if (!hasDownstreamGpuScene()) {
                viewport.getTemporalScene().captureScene();
            }
        }
    }

    private void updateWorldLod() {
        if (worldLodDirty) {
            lodWorlds.clear();
            root.depthFirstTraversal(spatial -> {
                com.jme3.post.WorldSettings world = spatial.getControl(com.jme3.post.WorldSettings.class);
                if (world != null) {
                    lodWorlds.add(world);
                }
            });
            worldLodDirty = false;
        }
        com.jme3.post.WorldSettings selected = null;
        if (lodScales.update(lodWorlds, viewport.getProjectGpuLodThresholdScale())) {
            clear();
        }
        for (com.jme3.post.WorldSettings candidate : lodWorlds) {
            if (candidate.isEnabled() && candidate.hasGpuLodThresholds()
                    && (selected == null || candidate.getPriority() > selected.getPriority())) {
                selected = candidate;
            }
        }
        long revision = selected == null ? -1 : selected.getRevision();
        if (selected != lodWorld || revision != lodWorldRevision) {
            lodWorld = selected;
            lodWorldRevision = revision;
            setLodThresholds(selected == null ? DEFAULT_WORLD_LOD_THRESHOLDS : selected.getGpuLodThresholds());
        }
    }

    private boolean useOcclusion() {
        return !viewport.isDepthPrePassDisabled() && (occlusion
                || viewport.getDepthPrePassMode() == com.jme3.renderer.DepthPrePassMode.OccludersOnly);
    }

    // Queue ownership is per pipeline, even when several roots share a viewport.
    private boolean updateVisibility(RenderQueue queue) {
        boolean submitted = false;
        if (rebuild) {
            clear();
            collect(root);
            fullRegistrationCount++;
            indexOwnedSubtrees(root);
            rebuild = false;
        }
        applyStructuralChanges();
        for (Spatial spatial : dirtySpatials) {
            markDirty(spatial);
        }
        dirtySpatials.clear();
        manager.setCamera(viewport.getCamera(), false,
                viewport.getRenderTargetWidth(), viewport.getRenderTargetHeight());
        manager.setWorldMatrix(Matrix4f.IDENTITY);
        initializeDispatches();
        Camera cameraForCull = viewport.getCamera();
        boolean reuse = visibilityInputs.update(cameraForCull, viewport.getRenderTargetHeight(),
                frustum, maxDistance, minPixels, !useOcclusion() && viewport.getTemporalScene() == null);
        for (VisibilityDispatch dispatch : dispatches) {
            if (!reuse || !dispatch.initialized || dispatch.hasChanges()) {
                dispatch.prepare(false);
            }
        }
        boolean buildDepth = useOcclusion() && (!batches.isEmpty() || !fastLayers.isEmpty());
        for (FastVisibility layer : fastLayers.values()) {
            if (!buildDepth || viewport.getDepthPrePass() != null || !occlusionQueryFilter.test(layer.source)) {
                layer.prepare(manager, viewport, frustum, maxDistance, minPixels, null);
            }
        }
        if (buildDepth) {
            if (hizDiagnosticsEnabled && hizDiagnostics == null) {
                hizDiagnostics = new HiZDiagnostics(manager.getRenderer());
            }
            if (hizDiagnostics != null) {
                hizDiagnostics.beginSample(freezeCulling);
                for (Batch batch : batches) {
                    hizDiagnostics.snapshot(batch.dispatch.commands, batch.firstDraw, batch.proxies.size(), false,
                            batch.occluder && batch.proxy.getMaterial().getMaterialDef().getTechniqueDefs("PreShadow") != null);
                }
            }
            if (hizDiagnostics != null) {
                hizDiagnostics.start(3);
            }
            try {
                Camera camera = viewport.getCamera();
                boolean useHistory = viewport.getDepthPrePass() == null
                        && hiZMode == HiZMode.HISTORY_TWO_PHASE && historyValid
                        && hiz != null && hiz.width == viewport.getRenderTargetWidth() && hiz.height == viewport.getRenderTargetHeight();
                if (useHistory) {
                    for (VisibilityDispatch dispatch : dispatches) {
                        if (dispatch.occluder && dispatch.queryOcclusion) {
                            dispatch.prepare(true, historyViewProjection);
                        }
                    }
                }
            } finally {
                if (hizDiagnostics != null) {
                    hizDiagnostics.stop();
                }
            }
            if (hizDiagnostics != null) {
                for (Batch batch : batches) {
                    hizDiagnostics.snapshotDepth(batch.dispatch.commands, batch.firstDraw, batch.proxies.size());
                }
            }
            if (viewport.getDepthPrePass() != null) {
                submitQueue(queue);
                submitted = true;
            }
            buildHiZ(queue);
            for (FastVisibility layer : fastLayers.values()) {
                if (occlusionQueryFilter.test(layer.source)) {
                    layer.prepare(manager, viewport, frustum, maxDistance, minPixels, hiz);
                }
            }
            historyViewProjection.set(viewport.getCamera().getViewProjectionMatrix());
            historyValid = true;
            if (hizDiagnostics != null) {
                hizDiagnostics.start(2);
            }
            try {
                for (VisibilityDispatch dispatch : dispatches) {
                    // Query-exempt batches keep the first cull and LOD results.
                    // Leave their command buffers intact.
                    if (dispatch.queryOcclusion) {
                        dispatch.prepare(true);
                    }
                }
            } finally {
                if (hizDiagnostics != null) {
                    hizDiagnostics.stop();
                }
            }
            if (hizDiagnostics != null) {
                for (Batch batch : batches) {
                    hizDiagnostics.snapshot(batch.dispatch.commands, batch.firstDraw, batch.proxies.size(), true, false);
                }
                hizDiagnostics.finishSample();
            }
        }
        return submitted;
    }

    private static int depth(Spatial spatial) {
        int depth = 0;
        for (Spatial parent = spatial.getParent(); parent != null; parent = parent.getParent()) {
            depth++;
        }
        return depth;
    }

    private boolean belongsToRoot(Spatial spatial) {
        for (Spatial ancestor = spatial; ancestor != null; ancestor = ancestor.getParent()) {
            if (ancestor == root) {
                return true;
            }
        }
        return false;
    }

    /**
     * Swap a set of materials on the render thread before queue preparation.
     * Complete registered batches with unchanged layout and culling policies
     * can retain packed meshes and buffers. All changes notify scene listeners.
     * Partial batches, pending edits and incompatible inputs follow normal
     * registration. Ordinary setters remain unchanged.
     * <pre>{@code
     * // 第一步：在帧间保存原始材质。
     * var original = Map.of(first, first.getMaterial(), second, second.getMaterial());
     * // 第二步：一次替换整批材质，网格和实例数据不变时可复用。
     * pipeline.replaceMaterials(Map.of(first, surface, second, surface));
     * // 第三步：在后续帧开始前换回原材质。
     * pipeline.replaceMaterials(original);
     * }</pre>
     *
     * @param replacements source geometries and their new materials
     */
    public void replaceMaterials(Map<Geometry, Material> replacements) {
        boolean clean = !rebuild && structuralChanges.isEmpty();
        replacements.forEach(Geometry::setMaterial);
        if (!clean || structuralChanges.isEmpty()) {
            return;
        }
        // Consume only events raised by these setters. Never absorb an
        // earlier mesh, attachment or policy edit.
        Set<Batch> touched = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Spatial spatial : structuralChanges) {
            if (spatial.getClass() != Geometry.class || !replacements.containsKey(spatial)) {
                return;
            }
            Batch batch = owners.get(spatial);
            if (batch != null) {
                touched.add(batch);
            }
        }
        for (Batch batch : touched) {
            if (!canRetainBatch(batch)) {
                continue;
            }
            for (int draw = 0; draw < batch.proxies.size(); draw++) {
                GpuSceneGeometry proxy = batch.proxies.get(draw);
                proxy.refreshMaterial(batch.plan.sources.get(draw));
                proxy.getMaterial().setBindlessTextures(bindlessTextures);
            }
            for (Geometry geometry : batch.instances) {
                unwatch(geometry);
                watch(geometry);
                structuralChanges.remove(geometry);
            }
            historyValid = false;
            frozenSnapshot = false;
        }
        if (structuralChanges.isEmpty()) {
            refreshOwnership();
        }
    }

    private boolean canRetainBatch(Batch batch) {
        if (batch.plan == null) {
            return false;
        }
        Material first = batch.instances.get(0).getMaterial();
        for (Geometry geometry : batch.instances) {
            Material next = geometry.getMaterial();
            Material previous = watchedGeometries.get(geometry);
            if (!structuralChanges.contains(geometry) || previous == null || !supportsGeometry(geometry)
                    || next.getMaterialDef() != previous.getMaterialDef()
                    || occluderFilter.test(geometry) != batch.occluder
                    || occlusionQueryFilter.test(geometry) != batch.queryOcclusion) {
                return false;
            }
            if (next != first && (!materialMerging || next.isReceivesShadows() != first.isReceivesShadows()
                    || !first.contentEquals(next))) {
                return false;
            }
        }
        return true;
    }

    private void unwatch(Geometry geometry) {
        Material oldMaterial = watchedGeometries.remove(geometry);
        if (oldMaterial != null) {
            MaterialWatch watch = materialWatches.get(oldMaterial);
            watch.users.remove(geometry);
            if (watch.users.isEmpty()) {
                materialWatches.remove(oldMaterial);
            }
        }
    }

    private void unregister(Spatial spatial) {
        ownedSubtrees.remove(spatial);
        if (spatial instanceof FastInstancedNode.Batch) {
            FastVisibility layer = fastLayers.remove(spatial);
            if (layer != null) {
                layer.release(manager.getRenderer());
            }
        }
        if (spatial instanceof InstancedGeometry) {
            InstancedGeometry group = (InstancedGeometry) spatial;
            adoptedGroups.remove(group);
            List<Geometry> sources = instanceGroups.remove(group);
            if (sources != null) {
                for (Geometry source : sources) {
                    instanceSources.remove(source, group);
                    unregister(source);
                    for (Spatial ancestor = source.getParent(); ancestor != null; ancestor = ancestor.getParent()) {
                        ownedSubtrees.remove(ancestor);
                        ownershipChanges.add(ancestor);
                    }
                }
            }
        }
        if (spatial instanceof Geometry) {
            Geometry geometry = (Geometry) spatial;
            unwatch(geometry);
            Batch batch = owners.remove(geometry);
            handled.remove(geometry);
            if (batch != null) {
                batch.indices.remove(geometry);
                changedBatches.add(batch);
            }
        } else if (spatial instanceof Node) {
            for (Spatial child : ((Node) spatial).getChildren()) {
                unregister(child);
            }
        }
    }

    // Rebuild touched batches using the final scene ancestry; several moves
    // or attachments can have been queued in the same frame.
    private void applyStructuralChanges() {
        if (structuralChanges.isEmpty()) {
            return;
        }
        historyValid = false;
        frozenSnapshot = false;
        canonicalMaterials.clear();
        materialRepresentatives.clear();
        for (Spatial spatial : structuralChanges) {
            unregister(spatial);
        }
        for (Batch batch : changedBatches) {
            batch.instances.removeIf(geometry -> !batch.indices.containsKey(geometry));
        }
        for (Spatial spatial : structuralChanges) {
            if (belongsToRoot(spatial)) {
                collect(spatial);
                if (!indexOwnedSubtrees(spatial)) {
                    for (Spatial parent = spatial.getParent(); parent != null; parent = parent.getParent()) {
                        ownedSubtrees.remove(parent);
                    }
                }
            }
        }
        for (Batch previous : changedBatches) {
            int position = batches.indexOf(previous);
            previous.release();
            if (previous.instances.isEmpty()) {
                batches.remove(position);
                continue;
            }
            Batch replacement = new Batch(previous.instances.get(0), previous.occluder, previous.queryOcclusion);
            for (Geometry geometry : previous.instances) {
                replacement.indices.put(geometry, replacement.instances.size());
                replacement.instances.add(geometry);
                owners.put(geometry, replacement);
            }
            batches.set(position, replacement);
        }
        dispatches.removeIf(dispatch -> dispatch.members.isEmpty());
        refreshOwnership();
        structuralChanges.clear();
        changedBatches.clear();
        // Drop cached references to unloaded materials without walking the live scene.
        canonicalMaterials.clear();
        materialRepresentatives.clear();
    }

    private void refreshOwnership() {
        // Walk the ancestor paths that changed and leave cached ownership
        // in unchanged descendant subtrees.
        List<Spatial> ancestors = new ArrayList<>(ownershipChanges);
        ancestors.sort((a, b) -> Integer.compare(depth(b), depth(a)));
        for (Spatial ancestor : ancestors) {
            if (!belongsToRoot(ancestor)) {
                continue;
            }
            boolean owned = canSkipRenderControls(ancestor);
            if (ancestor instanceof Node) {
                for (Spatial child : ((Node) ancestor).getChildren()) {
                    if (!ownedSubtrees.contains(child)) {
                        owned = false;
                        break;
                    }
                }
            } else {
                owned &= handled.contains(ancestor) || adoptedGroups.contains(ancestor);
            }
            if (owned) {
                ownedSubtrees.add(ancestor);
            }
        }
        ownershipChanges.clear();
    }

    private void submitQueue(RenderQueue queue) {
        GeometryList opaque = queue.getOpaqueQueue();
        List<Geometry> fallback = new ArrayList<>();
        for (int i = 0; i < opaque.size(); i++) {
            Geometry draw = opaque.get(i);
            if (!handled.contains(draw) && !adoptedGroups.contains(draw)
                    && !draw.isDistanceCulled(viewport.getCamera())) {
                fallback.add(draw);
            }
        }
        opaque.clear();
        for (FastVisibility layer : fastLayers.values()) {
            if (!layer.source.isEmpty()) {
                for (GpuSceneGeometry packet : layer.packets) {
                    opaque.add(packet);
                }
            }
        }
        for (Batch batch : batches) {
            for (int draw = 0; draw < batch.drawPacketCount(); draw++) {
                opaque.add(batch.proxies.get(draw));
            }
        }
        for (Geometry geometry : fallback) {
            opaque.add(geometry);
        }
    }

    private void buildHiZ(RenderQueue queue) {
        Renderer renderer = manager.getRenderer();
        Camera camera = viewport.getCamera();
        if (hiz == null || hiz.width != viewport.getRenderTargetWidth() || hiz.height != viewport.getRenderTargetHeight()) {
            if (hiz != null) {
                hiz.close();
            }
            hiz = new HiZPyramid(assets, viewport.getRenderTargetWidth(), viewport.getRenderTargetHeight());
        }
        com.jme3.texture.FrameBuffer output = renderer.getCurrentFrameBuffer();
        String previousTechnique = manager.getForcedTechnique();
        com.jme3.material.Material previousMaterial = manager.getForcedMaterial();
        try {
            if (hizDiagnostics != null) {
                hizDiagnostics.start(0);
            }
            renderer.setFrameBuffer(hiz.targets.get(0));
            renderer.setViewPort(0, 0, viewport.getRenderTargetWidth(), viewport.getRenderTargetHeight());
            renderer.clearBuffers(false, true, false);
            manager.setForcedMaterial(null);
            if (viewport.getDepthPrePass() != null) {
                viewport.getDepthPrePass().renderPyramid(manager, hiz.targets.get(0), queue.getOpaqueQueue());
            } else {
                manager.setForcedTechnique("PreShadow");
                for (Batch batch : batches) {
                    if (batch.occluder && batch.proxy.getMaterial().getMaterialDef().getTechniqueDefs("PreShadow") != null) {
                        for (int draw = 0; draw < batch.drawPacketCount(); draw++) {
                            manager.renderGeometry(batch.proxies.get(draw));
                        }
                    }
                }
            }
            manager.setForcedTechnique(previousTechnique);
            manager.setForcedMaterial(previousMaterial);
            if (hizDiagnostics != null) {
                hizDiagnostics.stop();
                hizDiagnostics.start(1);
            }
            hiz.reduce(manager);
        } finally {
            if (hizDiagnostics != null) {
                hizDiagnostics.stop();
            }
            manager.setForcedTechnique(previousTechnique);
            manager.setForcedMaterial(previousMaterial);
            renderer.setFrameBuffer(output);
            camera.setViewPort(camera.getViewPortLeft(), camera.getViewPortRight(),
                    camera.getViewPortBottom(), camera.getViewPortTop());
            manager.setCamera(camera, false,
                    viewport.getRenderTargetWidth(), viewport.getRenderTargetHeight());
        }
    }

    private boolean sameLights(Geometry a, Geometry b) {
        if (a.getWorldLightList().size() != b.getWorldLightList().size()) {
            return false;
        }
        for (int i = 0; i < a.getWorldLightList().size(); i++) {
            if (a.getWorldLightList().get(i) != b.getWorldLightList().get(i)) {
                return false;
            }
        }
        return true;
    }

    private void markDirty(Spatial spatial) {
        if (spatial instanceof Geometry) {
            Batch batch = owners.get(spatial);
            if (batch != null) {
                batch.dirty.set(batch.indices.get(spatial));
            }
        } else if (spatial instanceof Node) {
            for (Spatial child : ((Node) spatial).getChildren()) {
                markDirty(child);
            }
        }
    }

    private void enqueueDirty(Spatial spatial) {
        // A parent transform also dirties all descendants. Queue the whole
        // subtree once so each child event does not queue the same work.
        for (Spatial ancestor = spatial; ancestor != null; ancestor = ancestor.getParent()) {
            if (dirtySpatials.contains(ancestor)) {
                return;
            }
            if (ancestor == root) {
                break;
            }
        }
        dirtySpatials.add(spatial);
    }

    private boolean indexOwnedSubtrees(Spatial spatial) {
        boolean owned = canSkipRenderControls(spatial);
        if (spatial instanceof Geometry) {
            owned &= handled.contains(spatial) || adoptedGroups.contains(spatial);
        } else if (spatial instanceof Node) {
            for (Spatial child : ((Node) spatial).getChildren()) {
                // A fallback branch can still have eligible siblings.
                boolean childOwned = indexOwnedSubtrees(child);
                owned &= childOwned;
            }
        } else {
            owned = false;
        }
        if (owned) {
            ownedSubtrees.add(spatial);
        }
        return owned;
    }

    private static boolean canSkipRenderControls(Spatial spatial) {
        return spatial.getNumControls() == 0
                || (spatial instanceof Geometry && ((Geometry) spatial).isGrouped()
                && supportsInstanceControls((Geometry) spatial))
                || (spatial instanceof InstancedNode
                && ((InstancedNode) spatial).hasOnlyInstanceRenderControl());
    }

    // The mesh can carry skinning data before its material receives animation uniforms.
    // Leave skinned, morphed and transparent geometry on the regular draw path.
    static boolean supportsGeometry(Geometry geometry) {
        return supportsGeometry(geometry, false);
    }

    private static boolean supportsGeometry(Geometry geometry, boolean instanceSource) {
        return !((geometry.isGrouped() && !instanceSource)
                    || geometry instanceof com.jme3.scene.instancing.InstancedGeometry
                    || geometry.getMaterial() == null || geometry.getMaterial().isTransparent()
                    || geometry.getQueueBucket() != RenderQueue.Bucket.Opaque
                    || geometry.getCullHint() == Spatial.CullHint.Always
                    || geometry.getBatchHint() == Spatial.BatchHint.Never
                    || geometry.getWorldBound() == null
                    || geometry.getMesh() == null
                    || geometry.getMesh().isAnimated()
                    || geometry.getMesh().getMorphTargets().length > 0
                    || geometry.getMaterial().getAdditionalRenderState().getBlendMode() != com.jme3.material.RenderState.BlendMode.Off
                    || geometry.getMesh().getMode() != Mesh.Mode.Triangles
                    || geometry.getMesh().getBuffer(VertexBuffer.Type.Index) == null
                    || geometry.getMaterial().getParam("NumberOfBones") != null
                    || geometry.getMaterial().getParam("NumberOfMorphTargets") != null
                    || geometry.getMaterial().getMaterialDef().getMaterialParam("UseInstancing") == null
                    || !geometry.getWorldMatParamOverrides().isEmpty());
    }

    // All-or-nothing adoption prevents a legacy packet drawing the GPU subset twice.
    static boolean supportsInstanceGroup(InstancedGeometry group) {
        java.util.function.BiFunction<Camera, Geometry, Boolean> predicate =
                InstancedGeometry.getInstanceCullingFunction();
        if (group.getClass() != InstancedGeometry.class || group.hasCustomInstanceData()
                || (predicate != null && predicate.getClass() != InstancedGeometry.DefaultInstanceCullingFunction.class)
                || group.getQueueBucket() != RenderQueue.Bucket.Opaque
                || group.getCullHint() == Spatial.CullHint.Always
                || group.getNumControls() != 0 || !group.getWorldMatParamOverrides().isEmpty()) {
            return false;
        }
        boolean found = false;
        for (Geometry source : group.getGeometries()) {
            if (source == null) {
                continue;
            }
            if (!source.isGrouped() || !supportsGeometry(source, true) || !supportsInstanceControls(source)
                    || source.getMaterial() != group.getMaterial() || source.getMesh() != group.getMesh()
                    || source.getLodLevel() != group.getLodLevel()) {
                return false;
            }
            boolean owned = false;
            for (Spatial parent = source.getParent(); parent != null; parent = parent.getParent()) {
                if (parent instanceof InstancedNode && ((InstancedNode) parent).getInstanceBatch(source) == group) {
                    owned = true;
                    break;
                }
            }
            if (!owned) {
                return false;
            }
            found = true;
        }
        return found;
    }

    private static boolean supportsInstanceControls(Geometry source) {
        if (source.getNumControls() == 0) {
            return true;
        }
        if (source.getNumControls() != 1 || source.getControl(0).getClass() != com.jme3.scene.control.LodControl.class
                || source.getLodLevel() != 0) {
            return false;
        }
        var lod = (com.jme3.scene.control.LodControl) source.getControl(0);
        return lod.isEnabled() && lod.getDesktopStartLevel() == 0 && lod.getMobileStartLevel() == 0;
    }

    private void collectInstanceGroup(InstancedGeometry group) {
        List<Geometry> sources = new ArrayList<>();
        for (Geometry source : group.getGeometries()) {
            if (source != null) {
                sources.add(source);
                instanceSources.put(source, group);
            }
        }
        instanceGroups.put(group, sources);
        for (Geometry source : sources) {
            watch(source);
        }
        if (!supportsInstanceGroup(group)) {
            return;
        }
        for (Geometry source : sources) {
            if (!belongsToRoot(source)) {
                return;
            }
        }
        for (Geometry source : sources) {
            collectGeometry(source, true);
            indexOwnedSubtrees(source);
            if (!rebuild) {
                for (Spatial ancestor = source.getParent(); ancestor != null; ancestor = ancestor.getParent()) {
                    ownershipChanges.add(ancestor);
                }
            }
        }
        adoptedGroups.add(group);
    }

    private void collect(Spatial spatial) {
        if (spatial instanceof FastInstancedNode.Batch) {
            FastInstancedNode.Batch layer = (FastInstancedNode.Batch) spatial;
            if (layer.getQueueBucket() == RenderQueue.Bucket.Opaque
                    && layer.getCullHint() != Spatial.CullHint.Always
                    && layer.getMesh().getMode() == Mesh.Mode.Triangles
                    && layer.getMesh().getBuffer(VertexBuffer.Type.Index) != null
                    && layer.getWorldMatParamOverrides().isEmpty()
                    && handled.add(layer)) {
                fastLayers.put(layer, new FastVisibility(assets, layer, lodThresholds.length + 1,
                        lodScales.thresholds(lodThresholds, lodScales.slot(layer))));
            }
        } else if (spatial instanceof InstancedGeometry) {
            collectInstanceGroup((InstancedGeometry) spatial);
        } else if (spatial instanceof Geometry) {
            collectGeometry((Geometry) spatial, false);
        } else if (spatial instanceof Node) {
            for (Spatial child : ((Node) spatial).getChildren()) {
                collect(child);
            }
        }
    }

    private void collectGeometry(Geometry geometry, boolean instanceSource) {
        if (owners.containsKey(geometry)) {
            return;
        }
        watch(geometry);
        if (!supportsGeometry(geometry, instanceSource)) {
            return;
        }
        boolean staticGiReceiver = geometry.getMobility() == com.jme3.scene.Mobility.Static;
        boolean writesOcclusion = occluderFilter.test(geometry);
        boolean queriesOcclusion = occlusionQueryFilter.test(geometry);
        Batch found = null;
        for (Batch batch : batches) {
            if (batch.instances.isEmpty()) {
                continue;
            }
            // The original source can have changed its mesh and left this
            // batch. Compare against a surviving instance, not that source.
            Geometry representative = batch.instances.get(0);
            if (canonical(representative.getMaterial()) == canonical(geometry.getMaterial())
                    && batch.instances.size() < 65536
                    && (representative.getMesh() == geometry.getMesh()
                        || (!instanceSource && !representative.isGrouped() && multiDrawIndirect && meshMerging
                        && MeshDrawPlan.compatible(representative.getMesh(), geometry.getMesh())))
                    && batch.occluder == writesOcclusion
                    && batch.staticGiReceiver == staticGiReceiver
                    && batch.queryOcclusion == queriesOcclusion
                    && representative.getShadowMode() == geometry.getShadowMode()
                    && sameLights(representative, geometry)) {
                found = batch;
                break;
            }
        }
        if (found == null) {
            found = new Batch(geometry, writesOcclusion, queriesOcclusion);
            batches.add(found);
        }
        if (owners.containsKey(geometry)) {
            return;
        }
        if (found.plan != null) {
            changedBatches.add(found);
        }
        found.indices.put(geometry, found.instances.size());
        found.instances.add(geometry);
        owners.put(geometry, found);
        handled.add(geometry);
    }

    private void clear() {
        historyValid = false;
        frozenSnapshot = false;
        frozenCamera = null;
        if (hizDiagnostics != null) {
            hizDiagnostics.close();
            hizDiagnostics = null;
        }
        if (hiz != null) {
            hiz.close();
            hiz = null;
        }
        for (Batch batch : batches) {
            batch.release();
        }
        batches.clear();
        for (FastVisibility layer : fastLayers.values()) {
            layer.release(manager.getRenderer());
        }
        fastLayers.clear();
        dispatches.clear();
        ownershipChanges.clear();
        structuralChanges.clear();
        changedBatches.clear();
        canonicalMaterials.clear();
        materialRepresentatives.clear();
        materialWatches.clear();
        watchedGeometries.clear();
        instanceGroups.clear();
        instanceSources.clear();
        adoptedGroups.clear();
        handled.clear();
        owners.clear();
        ownedSubtrees.clear();
        dirtySpatials.clear();
        rebuild = true;
    }

    @Override
    public void cleanup() {
        if (ownsUpdateIndex) {
            ((Node) root).setIncrementalUpdatesEnabled(false);
            ownsUpdateIndex = false;
        }
        root.removeSceneChangeListener(sceneListener);
        clear();
        shading.cleanup();
        manager = null;
        viewport = null;
    }

    // Group compute work only. Draw batching, material binding and mesh storage
    // stay independent. Seal a group on first use so later registration cannot
    // move an existing indirect command or invalidate its temporal history.
    private void initializeDispatches() {
        VisibilityDispatch pending = null;
        for (Batch batch : batches) {
            if (batch.dispatch != null) {
                continue;
            }
            batch.initializeDraws();
            if (pending == null || !pending.accepts(batch)) {
                pending = new VisibilityDispatch(batch);
                dispatches.add(pending);
            }
            pending.add(batch);
        }
    }

    private final class Batch {
        MeshDrawPlan plan;

        int drawPacketCount() {
            return multiDrawIndirect ? 1 : proxies.size();
        }

        final boolean occluder;
        final boolean queryOcclusion;
        // Mobility selects one diffuse GI policy for the entire indirect draw.
        final boolean staticGiReceiver;
        final List<Geometry> instances = new ArrayList<>();
        final Map<Geometry, Integer> indices = new IdentityHashMap<>();
        final BitSet dirty = new BitSet();
        final List<GpuSceneGeometry> proxies = new ArrayList<>();
        GpuSceneGeometry proxy;
        VisibilityDispatch dispatch;
        int firstDraw;
        int firstInstance;

        Batch(Geometry source, boolean occluder, boolean queryOcclusion) {
            this.occluder = occluder;
            this.queryOcclusion = queryOcclusion;
            this.staticGiReceiver = source.getMobility() == com.jme3.scene.Mobility.Static;
        }

        void release() {
            Renderer renderer = manager == null ? null : manager.getRenderer();
            if (dispatch != null) {
                dispatch.remove(this, renderer);
            }
            if (plan != null) {
                plan.release(renderer);
            }
        }

        private void initializeDraws() {
            batchBuildCount++;
            plan = new MeshDrawPlan(instances, lodThresholds.length + 1, multiDrawIndirect);
            for (int draw = 0; draw < plan.sources.size(); draw++) {
                GpuSceneGeometry packet = new GpuSceneGeometry(plan.sources.get(draw), plan.lods.get(draw));
                packet.getMaterial().setBindlessTextures(bindlessTextures);
                proxies.add(packet);
            }
            proxy = proxies.get(0);
            if (multiDrawIndirect) {
                proxy.enableMultiDraw(plan.packed, proxies.size(), plan.vertexCounts);
            }
        }
    }

    // Only inputs read by the non-temporal, non-Hi-Z cull matter here.
    // Geometry dirtiness stays local to each dispatch. LOD/layout changes
    // allocate new dispatches and therefore always initialize new outputs.
    static final class VisibilityInputs {
        private final Matrix4f viewProjection = new Matrix4f();
        private final Matrix4f view = new Matrix4f();
        private final Vector3f position = new Vector3f();
        private boolean valid;
        private boolean parallel;
        private boolean frustum;
        private float maxDistance;
        private float minPixels;
        private float projectionScale;

        boolean update(Camera camera, int height, boolean testFrustum, float distance, float pixels, boolean cacheable) {
            if (!cacheable) {
                valid = false;
                return false;
            }
            float scale = height * Math.abs(camera.getProjectionMatrix().m11) * .5f;
            if (valid && parallel == camera.isParallelProjection() && frustum == testFrustum
                    && distance == maxDistance && pixels == minPixels && scale == projectionScale
                    && position.equals(camera.getLocation()) && view.equals(camera.getViewMatrix())
                    && viewProjection.equals(camera.getViewProjectionMatrix())) {
                return true;
            }
            viewProjection.set(camera.getViewProjectionMatrix());
            view.set(camera.getViewMatrix());
            position.set(camera.getLocation());
            projectionScale = scale;
            parallel = camera.isParallelProjection();
            frustum = testFrustum;
            maxDistance = distance;
            minPixels = pixels;
            valid = true;
            return false;
        }
    }

    private final class VisibilityDispatch {
        // Bound unused capacity when an independently edited batch leaves.
        private static final int MAX_BATCHES = 64;
        private static final int MAX_INSTANCES = 4096;
        private static final int MAX_DRAWS = 1024;

        final List<Batch> members = new ArrayList<>();
        final boolean occluder;
        final boolean queryOcclusion;
        final boolean compactCommands;
        int count;
        int totalDraws;
        int capacity;
        final BufferObject data = buffer(0);
        final BufferObject visible = buffer(1);
        final BufferObject commands = buffer(2);
        final BufferObject updates = buffer(3);
        final BufferObject drawMetadata = buffer(4);
        final BufferObject instanceDraws = buffer(5);
        final BufferObject compacted = buffer(6);
        final BufferObject drawCount = buffer(7);
        Material compact;
        BufferObject temporalHistory;
        BufferObject previousVisible;
        Material temporalCommit;

        final boolean lightmapped;

        private boolean baked(Batch batch) {
            InstancedGeometry group = instanceSources.get(batch.instances.get(0));
            return group != null && group.hasInstanceLightmap();
        }

        VisibilityDispatch(Batch first) {
            lightmapped = baked(first);
            occluder = first.occluder;
            queryOcclusion = first.queryOcclusion;
            compactCommands = multiDrawIndirect && commandCompaction
                    && manager.getRenderer().getCaps().contains(Caps.IndirectDrawCount);
        }

        boolean accepts(Batch batch) {
            return !compactCommands
                    && batch.occluder == occluder && batch.queryOcclusion == queryOcclusion
                    && members.size() < MAX_BATCHES && count + batch.instances.size() <= MAX_INSTANCES
                    && totalDraws + batch.proxies.size() <= MAX_DRAWS
                    && lightmapped == baked(batch);
        }

        void add(Batch batch) {
            batch.dispatch = this;
            batch.firstDraw = totalDraws;
            batch.firstInstance = count;
            members.add(batch);
            for (GpuSceneGeometry packet : batch.proxies) {
                packet.bindVisibility(commands, visible, totalDraws);
                totalDraws++;
            }
            count += batch.instances.size();
            capacity = Math.addExact(capacity, batch.plan.visibleCapacity);
        }

        void prepareTemporal(boolean useHiZ, Matrix4f occlusionProjection) {
            boolean active = viewport.getTemporalScene() != null;
            cull.setBoolean("Temporal", active);
            if (!active) {
                releaseTemporal();
                return;
            }
            if (temporalHistory == null) {
                temporalHistory = buffer(6);
                previousVisible = buffer(7);
                PackedBufferData.set(temporalHistory, new int[count * 20]);
                PackedBufferData.set(previousVisible, new int[capacity * 16]);
                cull.setShaderStorageBufferObject("TemporalHistory", temporalHistory);
                cull.setShaderStorageBufferObject("PreviousVisible", previousVisible);
                temporalCommit = new Material(assets, "Common/MatDefs/GpuScene/TemporalCommit.j3md");
                temporalCommit.setShaderStorageBufferObject("Instances", data);
                temporalCommit.setShaderStorageBufferObject("TemporalHistory", temporalHistory);
                temporalCommit.setInt("Count", count);
                for (Batch batch : members) {
                    for (GpuSceneGeometry packet : batch.proxies) {
                        packet.setTemporalTransforms(previousVisible);
                    }
                }
            }
            cull.setInt("TemporalFrame", temporalFrame);
            cull.setBoolean("TemporalMarkVisible", !useOcclusion() || !queryOcclusion
                    || (useHiZ && occlusionProjection != historyViewProjection));
        }

        void releaseTemporal() {
            if (temporalHistory != null) {
                Renderer renderer = manager == null ? null : manager.getRenderer();
                MeshDrawPlan.releaseBuffer(renderer, temporalHistory);
                MeshDrawPlan.releaseBuffer(renderer, previousVisible);
                temporalHistory = null;
                previousVisible = null;
                temporalCommit = null;
                cull.clearParam("TemporalHistory");
                cull.clearParam("PreviousVisible");
                for (Batch batch : members) {
                    for (GpuSceneGeometry packet : batch.proxies) {
                        packet.setTemporalTransforms(null);
                    }
                }
            }
        }


        final Material cull = new Material(assets, "Common/MatDefs/GpuScene/Cull.j3md");
        final Material update = new Material(assets, "Common/MatDefs/GpuScene/Update.j3md");
        final Vector3f extent = new Vector3f();
        boolean initialized;
        float[] updateRecords;

        void remove(Batch batch, Renderer renderer) {
            members.remove(batch);
            // Leave the vacated output range unsubmitted. It owns no Geometry
            // references. Survivors retain their offsets, data and history.
            if (!members.isEmpty()) {
                return;
            }
            releaseTemporal();
            MeshDrawPlan.releaseBuffer(renderer, data);
            MeshDrawPlan.releaseBuffer(renderer, visible);
            MeshDrawPlan.releaseBuffer(renderer, commands);
            MeshDrawPlan.releaseBuffer(renderer, updates);
            MeshDrawPlan.releaseBuffer(renderer, drawMetadata);
            MeshDrawPlan.releaseBuffer(renderer, instanceDraws);
            MeshDrawPlan.releaseBuffer(renderer, compacted);
            MeshDrawPlan.releaseBuffer(renderer, drawCount);
        }

        private void initialize() {
            // Only a baked dispatch appends one rectangle per source. The indirect
            // command prefix and the world-space culling records are unchanged.
            int[] metadata = new int[(totalDraws + (lightmapped ? count : 0)) * 4];
            if (lightmapped) {
                cull.setBoolean("UseInstanceLightmap", true);
            }
            int[] ranges = new int[count * 2];
            int uniformSlot = 0;
            float[] records = new float[count * 20];
            int firstVisible = 0;
            for (Batch batch : members) {
                batch.plan.writeVisibilityLayout(metadata, ranges, batch.firstDraw, batch.firstInstance, firstVisible);
                firstVisible += batch.plan.visibleCapacity;
                for (int i = 0; i < batch.instances.size(); i++) {
                    Geometry source = batch.instances.get(i);
                    int instance = batch.firstInstance + i;
                    int slot = lodScales.slot(source);
                    ranges[instance * 2 + 1] |= slot << 8;
                    if (instance == 0) {
                        uniformSlot = slot;
                    } else if (slot != uniformSlot) {
                        uniformSlot = -1;
                    }
                    packRecord(source, records, instance * 20, extent);
                    if (lightmapped) {
                        instanceSources.get(source).writeLightmapRect(source, metadata, (totalDraws + instance) * 4);
                    }
                }
                batch.proxy.refresh(batch.instances);
                for (int level = 1; level < batch.proxies.size(); level++) {
                    batch.proxies.get(level).shareBoundsAndLights(batch.proxy);
                }
                batch.dirty.clear();
            }
            PackedBufferData.set(commands, new int[totalDraws * 5]);
            PackedBufferData.set(drawMetadata, metadata);
            PackedBufferData.set(instanceDraws, lodScales.finish(ranges, uniformSlot));
            PackedBufferData.set(visible, new int[Math.multiplyExact(capacity, 16)]);
            PackedBufferData.set(data, records);
            if (compactCommands) {
                compact = new Material(assets, "Common/MatDefs/GpuScene/Compact.j3md");
                PackedBufferData.set(compacted, new int[totalDraws * 5]);
                PackedBufferData.set(drawCount, new int[1]);
                compact.setShaderStorageBufferObject("Commands", commands);
                compact.setShaderStorageBufferObject("Compacted", compacted);
                compact.setShaderStorageBufferObject("DrawCount", drawCount);
                compact.setInt("Capacity", totalDraws);
                members.get(0).proxy.enableCompaction(compacted, drawCount);
            }
            cull.setInt("DrawCount", totalDraws);
            cull.setBoolean("MixedLodScales", uniformSlot < 0);
            float[] thresholds = uniformSlot < 0 ? Arrays.copyOf(lodThresholds, 8)
                    : lodScales.thresholds(lodThresholds, uniformSlot);
            cull.setParam("LodThresholds", VarType.FloatArray, thresholds);
            cull.setShaderStorageBufferObject("Instances", data);
            cull.setShaderStorageBufferObject("Visible", visible);
            cull.setShaderStorageBufferObject("Commands", commands);
            cull.setShaderStorageBufferObject("DrawMetadata", drawMetadata);
            cull.setShaderStorageBufferObject("InstanceDraws", instanceDraws);
            update.setShaderStorageBufferObject("Instances", data);
            update.setShaderStorageBufferObject("Updates", updates);
        }

        boolean hasChanges() {
            for (Batch batch : members) {
                if (!batch.dirty.isEmpty()) {
                    return true;
                }
            }
            return false;
        }

        private void uploadChanges() {
            int changed = 0;
            for (Batch batch : members) {
                changed += batch.dirty.cardinality();
            }
            if (changed == 0) {
                return;
            }
            if (updateRecords == null || updateRecords.length != changed * 21) {
                updateRecords = new float[changed * 21];
            }
            int offset = 0;
            for (Batch batch : members) {
                BitSet dirty = batch.dirty;
                for (int i = dirty.nextSetBit(0); i >= 0; i = dirty.nextSetBit(i + 1)) {
                    Geometry geometry = batch.instances.get(i);
                    updateRecords[offset] = batch.firstInstance + i;
                    packRecord(geometry, updateRecords, offset + 1, extent);
                    batch.proxy.expandBound(geometry.getWorldBound());
                    offset += 21;
                }
                dirty.clear();
            }
            PackedBufferData.set(updates, updateRecords);
            update.setInt("UpdateCount", changed);
            update.dispatchCompute(manager, (changed + 63) / 64, 1, 1);
        }

        void prepare(boolean useHiZ) {
            prepare(useHiZ, viewport.getCamera().getViewProjectionMatrix());
        }

        void prepare(boolean useHiZ, Matrix4f occlusionViewProjection) {
            if (!initialized) {
                initialize();
                initialized = true;
            } else {
                uploadChanges();
            }
            Camera camera = viewport.getCamera();
            prepareTemporal(useHiZ, occlusionViewProjection);
            cull.setMatrix4("ViewProjection", camera.getViewProjectionMatrix());
            cull.setMatrix4("OcclusionViewProjection", occlusionViewProjection);
            cull.setMatrix4("View", camera.getViewMatrix());
            cull.setVector3("CameraPosition", camera.getLocation());
            cull.setFloat("MaxDistance", maxDistance);
            cull.setFloat("MinPixels", minPixels);
            cull.setBoolean("Orthographic", camera.isParallelProjection());
            cull.setFloat("ProjectionScale", viewport.getRenderTargetHeight() * Math.abs(camera.getProjectionMatrix().m11) * .5f);
            cull.setInt("Count", count);
            cull.setBoolean("Frustum", frustum);
            cull.setBoolean("Occlusion", useHiZ && queryOcclusion);
            if (useHiZ) {
                hiz.bind(cull);
            }
            cull.setBoolean("Reset", true);
            cull.dispatchCompute(manager, (totalDraws + 63) / 64, 1, 1);
            cull.setBoolean("Reset", false);
            cull.dispatchCompute(manager, (count + 63) / 64, 1, 1);
            if (compact != null) {
                compact.setBoolean("Reset", true);
                compact.dispatchCompute(manager, 1, 1, 1);
                compact.setBoolean("Reset", false);
                compact.dispatchCompute(manager, (totalDraws + 63) / 64, 1, 1);
            }
            // SSBO output is consumed both as indirect commands and vertex attributes.
            manager.getRenderer().resourceBarrier(RGIBarrier.STORAGE_BUFFER | RGIBarrier.INDIRECT_COMMAND | RGIBarrier.VERTEX_BUFFER);
        }
    }

    // Main and shadow visibility use the same Cull.comp record format.
    static void packRecord(Geometry geometry, float[] records, int base, Vector3f extent) {
        Matrix4f world = geometry.getWorldMatrix();
        for (int column = 0; column < 4; column++) {
            for (int row = 0; row < 3; row++) {
                records[base + column * 4 + row] = world.get(row, column);
            }
        }
        com.jme3.bounding.BoundingVolume bound = geometry.getWorldBound();
        Vector3f center = bound.getCenter();
        // Pack the AABB into the unused affine row without growing either SSBO.
        // Cull and TemporalCommit restore the row before publishing matrices.
        if (bound instanceof BoundingBox) {
            ((BoundingBox) bound).getExtent(extent);
            records[base + 3] = extent.x;
            records[base + 7] = extent.y;
            records[base + 11] = extent.z;
            records[base + 19] = extent.length();
        } else {
            records[base + 3] = -1f;
            records[base + 7] = 0f;
            // Sphere records have two unused extent lanes. Cards use one to
            // reject the inactive near region before indirect compaction.
            Material material = geometry.getMaterial();
            if (material != null && Boolean.TRUE.equals(material.getParamValue("BillboardCard"))) {
                com.jme3.math.Vector4f range = material.getParamValue("BillboardLod");
                if (range != null) {
                    records[base + 7] = range.x;
                }
            }
            records[base + 11] = 0f;
            records[base + 19] = ((BoundingSphere) bound).getRadius();
        }
        // The affine row is restored before either draw or history publication.
        records[base + 15] = geometry.getDistanceCull();
        records[base + 16] = center.x;
        records[base + 17] = center.y;
        records[base + 18] = center.z;
    }

    private static BufferObject buffer(int binding) {
        return com.jme3.renderer.framegraph.PackedBufferData.create(binding);
    }
}
