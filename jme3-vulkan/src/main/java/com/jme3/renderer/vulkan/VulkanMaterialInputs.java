/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.material.MatParam;
import com.jme3.material.MatParamOverride;
import com.jme3.material.Material;
import com.jme3.renderer.rgi.RGIShaderBindings;
import com.jme3.shader.VarType;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.util.ChangeTracker;
import com.jme3.util.ListMap;
import java.lang.ref.WeakReference;
import java.nio.Buffer;
import java.util.Objects;
import java.util.WeakHashMap;

/** Shared, owner-thread material inputs. Draw-specific state remains in each record. */
final class VulkanMaterialInputs implements AutoCloseable {
    /** Context-owned lookup; neither dead materials nor retired snapshots stay alive here. */
    static final class Cache {
        private final WeakHashMap<Material, WeakReference<VulkanMaterialInputs>> snapshots = new WeakHashMap<>();

        VulkanMaterialInputs acquire(Material material) {
            WeakReference<VulkanMaterialInputs> reference = snapshots.get(material);
            VulkanMaterialInputs saved = reference == null ? null : reference.get();
            if (saved != null && !saved.closed && saved.matches()) {
                saved.users++;
                return saved;
            }
            saved = new VulkanMaterialInputs(material);
            snapshots.put(material, new WeakReference<>(saved));
            return saved;
        }
    }

    private final Material observedMaterial;
    private final ChangeTracker materialChanges;
    private final ListMap<String, MatParam> parameterMap;
    private final ChangeTracker mappingChanges;
    private boolean trackedMappings;
    private boolean inputsDirty;
    private final Runnable mappingInvalidated = this::mappingInvalidated;
    private final Parameter[] parameters;
    private int invalidParameters;
    private int invalidNumericParameters;
    private final boolean trackedParameterInputs;
    private VulkanInputDependencies resources;
    private final long resourceVersion;
    private ChangeTracker changed;
    private boolean validatedResult = true;
    private boolean publishedDirty;
    private int users = 1;
    private boolean closed;
    private final Runnable materialInvalidated = () -> {
        inputsDirty = true;
        // Parameter setters also publish through the owned ListMap. Defer the
        // Draw notification to that event, avoiding duplicate fanout. Replacing
        // the whole map remains observable through matches() below.
    };

    VulkanMaterialInputs(Material material) {
        this(material, material.getParamsMap());
    }

    VulkanMaterialInputs(ListMap<String, MatParam> values) {
        this(null, values);
    }

    private VulkanMaterialInputs(Material material, ListMap<String, MatParam> values) {
        observedMaterial = material;
        materialChanges = material == null ? null : material.getInputChangeTracker();
        parameterMap = values;
        mappingChanges = values.getInputChangeTracker();
        trackedMappings = values.getContentRevision() >= 0;
        parameters = new Parameter[values.size()];
        try {
            boolean tracked = true;
            for (int i = 0; i < parameters.length; i++) {
                Parameter parameter = new Parameter(values.getValue(i));
                parameters[i] = parameter;
                parameter.watchBinding(values.getInputBinding(parameter.name));
                tracked &= parameter.texture == null || VulkanSampledState.tracked(parameter.texture);
            }
            trackedParameterInputs = tracked;
            resourceVersion = resources == null ? 0 : resources.version();
            mappingChanges.addListener(mappingInvalidated);
            mappingChanges.acknowledge();
            if (materialChanges != null) {
                materialChanges.addListener(materialInvalidated);
                materialChanges.acknowledge();
            }
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    ChangeTracker changes() {
        if (changed == null) {
            changed = new ChangeTracker();
        }
        return changed;
    }

    private void mappingInvalidated() {
        trackedMappings = parameterMap.getContentRevision() >= 0;
        inputsDirty = true;
        publishInvalidation();
    }

    private void publishInvalidation() {
        if (!publishedDirty) {
            publishedDirty = true;
            if (changed != null) {
                changed.invalidate();
            }
        }
    }

    boolean matches() {
        if (closed || resources != null && !resources.isCurrent(resourceVersion)) {
            return false;
        }
        if (!inputsDirty && trackedMappings && trackedParameterInputs) {
            return validatedResult;
        }
        boolean result = validateInputs();
        validatedResult = result;
        inputsDirty = false;
        publishedDirty = false;
        mappingChanges.acknowledge();
        if (materialChanges != null) {
            materialChanges.acknowledge();
        }
        return result;
    }

    /** Only used on a cache miss when deciding whether an old binding may recur. */
    boolean hasOnlySampledChanges() {
        return !closed && trackedMappings && trackedParameterInputs
                && invalidParameters != 0 && invalidNumericParameters == 0
                && parameters.length == parameterMap.size()
                && (observedMaterial == null || observedMaterial.getParamsMap() == parameterMap)
                && (resources == null || resources.isCurrent(resourceVersion));
    }

    /** Called only after a publication, or for an explicitly untracked input. */
    private boolean validateInputs() {
        if (closed || observedMaterial != null && observedMaterial.getParamsMap() != parameterMap
                || parameters.length != parameterMap.size()) {
            return false;
        }
        long mapping = parameterMap.getContentRevision();
        boolean tracked = trackedParameterInputs && mapping >= 0;
        // Every captured name has a binding subscription, including removal
        // and replacement. Equal cardinality plus unchanged captured names
        // proves membership. Callbacks already reconciled the changed values.
        boolean same = invalidParameters == 0;
        if (!tracked) {
            same = true;
            for (int i = 0; i < parameters.length; i++) {
                Parameter saved = parameters[i];
                MatParam current = parameterMap.get(saved.name);
                if (current != null && !saved.name.equals(current.getName())) {
                    current = parameterMap.get(saved.name);
                }
                if (!saved.matches(current, true)) {
                    same = false;
                    break;
                }
            }
        }
        return same;
    }

    @Override
    public void close() {
        if (closed || --users > 0) {
            return;
        }
        closed = true;
        if (resources != null) {
            resources.close();
        }
        mappingChanges.removeListener(mappingInvalidated);
        if (materialChanges != null) {
            materialChanges.removeListener(materialInvalidated);
        }
        for (Parameter parameter : parameters) {
            if (parameter != null) {
                parameter.close();
            }
        }
    }

    private ChangeTracker valueChanges(MatParam parameter) {
        return observedMaterial != null && parameter.isOwnedBy(observedMaterial)
                ? null : parameter.getChangeTracker();
    }

    private final class Parameter {
        MatParam source;
        private MatParam watchedSource;
        final VarType type;
        final String name;
        final Object value;
        final boolean array;
        final Texture texture;
        final Image image;
        final Texture.MinFilter min;
        final Texture.MagFilter mag;
        final Texture.WrapMode s;
        final Texture.WrapMode t;
        final Texture.WrapMode r;
        final Texture.ShadowCompareMode compare;
        final int anisotropy;
        com.jme3.util.ChangeTracker changes;
        com.jme3.util.ChangeTracker sourceRevision;
        final com.jme3.util.ChangeTracker textureChanges;
        long valueRevision;
        long textureRevision;

        private final Runnable invalidated = this::invalidate;
        private ListMap.InputBinding<MatParam> binding;
        private boolean valid = true;

        Parameter(MatParam source) {
            if (source.getClass() != MatParam.class && source.getClass() != MatParamOverride.class
                    && source.getClass() != com.jme3.material.MatParamTexture.class) {
                throw new UnsupportedOperationException("Custom material parameter needs its own mutation contract");
            }
            this.source = source;
            watchedSource = source;
            changes = valueChanges(source);
            // Owned values already publish through their named binding. Do not
            // allocate another tracker on every scoped MatParam replacement.
            sourceRevision = changes;
            valueRevision = sourceRevision == null ? 0 : sourceRevision.getRevision();
            type = source.getVarType();
            name = source.getName();
            Object original = source.getValue();
            if (original instanceof Buffer || source.getVarType().isImageType()
                    || source.getVarType() == com.jme3.shader.VarType.UniformBufferObject
                    || source.getVarType() == com.jme3.shader.VarType.ShaderStorageBufferObject) {
                throw new UnsupportedOperationException("Retained material needs tracked numeric or sampled inputs");
            }
            texture = original instanceof Texture ? (Texture) original : null;
            textureChanges = texture != null && VulkanSampledState.tracked(texture)
                    ? texture.getChangeTracker() : null;
            textureRevision = textureChanges == null ? 0 : textureChanges.getRevision();
            if (texture != null) {
                image = texture.getImage();
                if (image != null) {
                    if (resources == null) {
                        resources = new VulkanInputDependencies();
                    }
                    resources.addResource(image);
                }
                value = texture;
                min = texture.getMinFilter();
                mag = texture.getMagFilter();
                s = texture.getWrap(Texture.WrapAxis.S);
                t = texture.getWrap(Texture.WrapAxis.T);
                r = texture.getType() == Texture.Type.ThreeDimensional || texture.getType() == Texture.Type.CubeMap
                        ? texture.getWrap(Texture.WrapAxis.R) : null;
                compare = texture.getShadowCompareMode();
                anisotropy = texture.getAnisotropicFilter();
            } else {
                value = original == null ? null : new RGIShaderBindings.Value(source.getName(), source.getVarType(), original).value;
                image = null;
                min = null;
                mag = null;
                s = null;
                t = null;
                r = null;
                compare = null;
                anisotropy = 0;
            }
            array = value != null && value.getClass().isArray();
            if (changes != null) {
                changes.addListener(invalidated);
            }
            if (textureChanges != null) {
                textureChanges.addListener(invalidated);
            }
        }

        void watchBinding(ListMap.InputBinding<MatParam> binding) {
            this.binding = binding;
            binding.getChanges().addListener(invalidated);
        }

        private void invalidate() {
            inputsDirty = true;
            if (trackedMappings && trackedParameterInputs && binding != null) {
                // Setter callbacks run on the preparation owner thread. Restoring
                // a known value restores validity without deferring a scan to Draw.
                MatParam currentSource = binding.getValue();
                watchSource(currentSource);
                boolean current = matches(currentSource, true);
                if (valid != current) {
                    invalidParameters += current ? -1 : 1;
                    if (texture == null) {
                        invalidNumericParameters += current ? -1 : 1;
                    }
                    valid = current;
                }
            }
            publishInvalidation();
        }

        void close() {
            if (changes != null) {
                changes.removeListener(invalidated);
            }
            if (textureChanges != null) {
                textureChanges.removeListener(invalidated);
            }
            if (binding != null) {
                binding.getChanges().removeListener(invalidated);
            }
        }

        private void watchSource(MatParam current) {
            if (current != watchedSource) {
                // Follow replacements even while their value does not match.
                // A foreign MatParam setter does not publish through this map.
                com.jme3.util.ChangeTracker next = current == null ? null : valueChanges(current);
                if (changes != next) {
                    if (changes != null) {
                        changes.removeListener(invalidated);
                    }
                    changes = next;
                    if (changes != null) {
                        changes.addListener(invalidated);
                    }
                }
                watchedSource = current;
            }
        }

        private void adoptSource(MatParam current) {
            watchSource(current);
            source = current;
            sourceRevision = changes;
        }

        boolean matches(MatParam current) {
            return matches(current, false);
        }

        boolean matches(MatParam current, boolean allowReplacement) {
            if (source == current && sourceRevision != null && sourceRevision.getRevision() == valueRevision
                    && (texture == null || textureChanges != null
                    && textureChanges.getRevision() == textureRevision)) {
                return true;
            }
            if (current == null || (!allowReplacement && source != current)
                    || current.getClass() != source.getClass()
                    || current.getVarType() != type || !name.equals(current.getName())) {
                return false;
            }
            if (texture == null) {
                Object next = current.getValue();
                boolean same = array ? Objects.deepEquals(value, next) : Objects.equals(value, next);
                if (same) {
                    adoptSource(current);
                    valueRevision = sourceRevision == null ? 0 : sourceRevision.getRevision();
                }
                return same;
            }
            if (current.getValue() == texture && textureChanges != null
                    && textureChanges.getRevision() == textureRevision) {
                adoptSource(current);
                valueRevision = sourceRevision == null ? 0 : sourceRevision.getRevision();
                return true;
            }
            boolean same = current.getValue() == texture && texture.getImage() == image
                    && texture.getMinFilter() == min && texture.getMagFilter() == mag
                    && texture.getWrap(Texture.WrapAxis.S) == s && texture.getWrap(Texture.WrapAxis.T) == t
                    && (r == null || texture.getWrap(Texture.WrapAxis.R) == r)
                    && texture.getShadowCompareMode() == compare && texture.getAnisotropicFilter() == anisotropy;
            if (same) {
                adoptSource(current);
                valueRevision = sourceRevision == null ? 0 : sourceRevision.getRevision();
                textureRevision = textureChanges == null ? 0 : textureChanges.getRevision();
            }
            return same;
        }
    }

}
