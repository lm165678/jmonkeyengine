/*
 * Copyright (c) 2009-2026 jMonkeyEngine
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
package com.jme3.renderer.opengl;

import com.jme3.material.RenderState;
import com.jme3.material.RenderState.BlendFunc;
import com.jme3.material.RenderState.BlendMode;
import com.jme3.material.RenderState.StencilOperation;
import com.jme3.material.RenderState.TestFunction;
import com.jme3.math.*;
import com.jme3.renderer.*;
import com.jme3.renderer.rgi.*;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.renderer.rgi.RGIFence;
import com.jme3.scene.Mesh;
import com.jme3.scene.Mesh.Mode;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.VertexBuffer.Format;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.VertexBuffer.Usage;
import com.jme3.shader.*;
import com.jme3.shader.Shader.ShaderSource;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.system.JmeSystem;
import com.jme3.system.Platform;
import com.jme3.shader.ShaderBufferBlock.BufferType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.bufferobject.BufferRegion;
import com.jme3.shader.bufferobject.DirtyRegionsIterator;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.FrameBuffer.RenderBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.Texture.ShadowCompareMode;
import com.jme3.texture.Texture.WrapAxis;
import com.jme3.texture.TextureImage;
import com.jme3.texture.image.ColorSpace;
import com.jme3.texture.image.LastTextureState;
import com.jme3.util.ByteBufferUtils;
import com.jme3.util.BufferUtils;
import com.jme3.util.IntMap;
import com.jme3.util.ListMap;
import com.jme3.util.MipMapGenerator;
import com.jme3.util.NativeObject;
import com.jme3.util.NativeObjectManager;

import jme3tools.shader.ShaderDebug;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


/**
 * OpenGL implementation of the RGI command contract.
 * Pending graphics state is committed at Draw/Dispatch against the existing
 * native-state cache. Legacy synchronous entry points remain for compatibility.
 * All calls require the owning rendering context/thread.
 * See {@link RGIInterface} for the backend-neutral usage and lifecycle example.
 * Explicit sampler bindings and GPU completion tokens require OpenGL 4.3 here.
 * Normal cleanup rejects pending completion tokens before changing resource state.
 * Context reset abandons their native names without deletion; cancel retained CPU
 * batches and retry if those batches still prevent the remaining resource reset.
 * Sampler overrides are cleared after each explicit draw/dispatch, including failures,
 * so subsequent ordinary Material rendering again uses its Texture parameters.
 * Opt-in tracked command lists reserve at most 256 GPU uses and 65,536 distinct
 * dependency references in this driver. Successful native completion retirement
 * releases those references; failed uses require context recovery. This does not
 * remove the synchronization required by untracked direct submissions.
 */
public final class OpenGLDrv implements RGILegacyBackend, RGILegacyBridge, RGICommandContext {
    @Override
    public void RGIResourceBarrier(int domains) {
        RGIMemoryBarrier(OpenGLBarrierMapping.toNative(domains));
    }

    @Override
    public com.jme3.renderer.rgi.RGISdsmFitter RGICreateSdsmFitter(com.jme3.asset.AssetManager assetManager) {
        if (gl4 == null) {
            throw new UnsupportedOperationException("SDSM shadows require OpenGL 4.3 or higher");
        }
        return new OpenGLSdsmFitter(gl4, resourceOwner, assetManager);
    }


    private static final Logger logger = Logger.getLogger("com.jme3.renderer.opengl.GLRenderer");
    private static final boolean VALIDATE_SHADER = false;
    private static final Pattern GLVERSION_PATTERN = Pattern.compile(".*?(\\d+)\\.(\\d+).*");

    private final ByteBuffer nameBuf = BufferUtils.createByteBuffer(250);
    private final FloatBuffer floatBuf16 = BufferUtils.createFloatBuffer(16);
    private final StringBuilder stringBuf = new StringBuilder(250);
    private final IntBuffer intBuf1 = BufferUtils.createIntBuffer(1);
    private final IntBuffer intBuf16 = BufferUtils.createIntBuffer(16);
    private final RenderContext context = new RenderContext();
    private boolean depthRangeKnown;
    private int depthRangeStartBits;
    private int depthRangeEndBits;
    private final OpenGLPendingState pendingState = new OpenGLPendingState();
    private final Set<ExplicitHandle> ownedExplicitResources = Collections.newSetFromMap(new IdentityHashMap<>());
    private final WeakHashMap<Shader, ExplicitProgram> explicitPrograms = new WeakHashMap<>();
    private final WeakHashMap<Shader, List<LegacyProgramMirror>> legacyProgramMirrors = new WeakHashMap<>();
    private final WeakHashMap<Shader, List<ExplicitPipeline>> explicitPipelines = new WeakHashMap<>();
    private final WeakHashMap<VertexBuffer[], List<ExplicitInput>> explicitInputs = new WeakHashMap<>();
    private final WeakHashMap<BufferObject, ExplicitBuffer> explicitBuffers = new WeakHashMap<>();
    private int explicitIndirectBuffer;
    private final IntBuffer explicitIndirectData = BufferUtils.createIntBuffer(5);
    private final boolean[] vertexAttribDivisorsInvalid = new boolean[context.boundAttribs.length];
    private final NativeObjectManager objManager = new NativeObjectManager();
    // NativeObject retains the established Renderer deletion contract.
    private final Renderer resourceOwner;
    private OpenGLResourceCommands resourceCommands;
    private OpenGLResourceRetention resourceRetention;
    private static final int MAX_LEGACY_RESOURCE_OWNERS = 16;
    private final IdentityHashMap<OpenGLContextResourceOwner, LegacyResourceOwner> legacyResourceOwners = new IdentityHashMap<>();
    private boolean resourceLifecycleOperation;
    private boolean resourceCleanupPending;

    private static final class LegacyResourceOwner {
        final OpenGLContextResourceOwner owner;
        final OpenGLResourceRetention retention;
        boolean abandoned;

        LegacyResourceOwner(OpenGLContextResourceOwner owner, OpenGLResourceRetention retention) {
            this.owner = owner;
            this.retention = retention;
        }
    }
    private OpenGLGpuCompletionTracker gpuCompletions;
    private OpenGLSamplerBindings explicitSamplers;
    private boolean explicitSamplerCleanupPending;
    private Object explicitGeneration = new Object();
    private boolean explicitContextLost;
    private Thread resourceThread;
    private final EnumSet<Caps> caps = EnumSet.noneOf(Caps.class);
    private final EnumMap<Limits, Integer> limits = new EnumMap<>(Limits.class);

    private FrameBuffer mainFbOverride = null;
    private int defaultFBO = 0;

    /** Native storage state, allocated once per owned renderbuffer. */
    private static final class RenderBufferState {
        final RenderBuffer target;
        int internalFormat;

        RenderBufferState(RenderBuffer target) {
            this.target = target;
        }
    }

    /** Snapshot of the image actually attached, independent of Texture.setImage(). */
    private static final class ColorAttachmentState {
        Texture texture;
        Image image;
        int imageId;
    }

    /** Native attachment state, without a reference to the owning FrameBuffer. */
    private static final class FrameBufferState {
        // Bits 0..15 are color slots; 16 and 17 are depth and depth-stencil.
        int attachmentSlots;
        final ArrayList<RenderBufferState> renderBuffers = new ArrayList<>();
        final ColorAttachmentState[] colorTextures = new ColorAttachmentState[16];
        int colorTextureSlots;
        int depthTextureId = NativeObject.INVALID_ID;
        // Native image deletion can invalidate an otherwise unchanged Java FBO.
        boolean attachmentsDirty;

        void setTextureAttachment(int slot, Texture texture) {
            if (slot < 0) {
                depthTextureId = texture == null ? NativeObject.INVALID_ID : texture.getImage().getId();
                return;
            }
            ColorAttachmentState attachment = colorTextures[slot];
            if (texture == null) {
                colorTextureSlots &= ~(1 << slot);
                if (attachment != null) {
                    attachment.texture = null;
                    attachment.image = null;
                    attachment.imageId = NativeObject.INVALID_ID;
                }
            } else {
                if (attachment == null) {
                    attachment = new ColorAttachmentState();
                    colorTextures[slot] = attachment;
                }
                attachment.texture = texture;
                attachment.image = texture.getImage();
                attachment.imageId = attachment.image.getId();
                colorTextureSlots |= 1 << slot;
            }
        }

        void invalidateImage(int imageId) {
            int slots = colorTextureSlots;
            while (slots != 0) {
                int slot = Integer.numberOfTrailingZeros(slots);
                slots &= slots - 1;
                if (colorTextures[slot].imageId == imageId) {
                    setTextureAttachment(slot, null);
                    attachmentsDirty = true;
                }
            }
            if (depthTextureId == imageId) {
                depthTextureId = NativeObject.INVALID_ID;
                attachmentsDirty = true;
            }
        }

        RenderBufferState getRenderBuffer(RenderBuffer target) {
            for (int i = 0; i < renderBuffers.size(); i++) {
                RenderBufferState buffer = renderBuffers.get(i);
                if (buffer.target == target) {
                    return buffer;
                }
            }
            RenderBufferState buffer = new RenderBufferState(target);
            renderBuffers.add(buffer);
            return buffer;
        }
    }

    // Destructible framebuffer clones contain only an ID. Keep their resources
    // here so allocations and target changes after registration are also tracked.
    private final IntMap<FrameBufferState> frameBufferStates = new IntMap<>();
    private final Statistics statistics = new Statistics();
    private int vpX, vpY, vpW, vpH;
    private int clipX, clipY, clipW, clipH;
    private int defaultAnisotropicFilter = 1;
    private final BindlessTextureCache bindlessCache = new BindlessTextureCache(this);

    @Override
    public Shader RGIGetBindlessShader(Shader original) {
        return bindlessCache.variant(original);
    }

    @Override
    public int RGISetTextureParameter(int unit, Texture texture, Uniform uniform, boolean bindless) throws TextureUnitException {
        if (bindless && caps.contains(Caps.BindlessTextures) && bindlessCache.supports(uniform)) {
            long handle = bindlessCache.acquire(texture);
            if (handle != 0) {
                uniform.setTextureHandle(handle);
                return unit;
            }
        }
        RGISetTexture(unit, texture);
        uniform.setValue(VarType.Int, unit);
        return unit + 1;
    }

    @Override
    public int RGIGetBindlessTextureCount() {
        return bindlessCache.count();
    }

    @Override
    public long RGIGetBindlessTextureBytes() {
        return bindlessCache.bytes();
    }

    private boolean linearizeSrgbImages;
    private boolean mainFrameBufferSrgb;
    private HashSet<String> extensions;
    private boolean generateMipmapsForFramebuffers = true;

    private final GL gl;
    private BufferObject indirectCommands;
    private IndirectDrawStatistics indirectStatistics;
    private boolean profilingActive;
    private final java.util.Set<Integer> profilingQueries = new java.util.HashSet<>();
    private final java.util.Set<GLBufferReadback> bufferReadbacks = new java.util.HashSet<>();
    private long indirectOffset;
    private BufferObject indirectCountBuffer;
    private BufferObject statisticsCommands;
    private int indirectDrawCount = 1;
    private int[] indirectVertexCounts;

    private final GL2 gl2;
    private final GL3 gl3;
    private final GL4 gl4;
    private final GLExt glext;
    private final GLFbo glfbo;
    private final TextureUtil texUtil;
    private boolean debug = false;
    private int debugGroupId = 0;


    public OpenGLDrv(GL gl, GLExt glext, GLFbo glfbo) {
        this.gl = gl;
        this.gl2 = gl instanceof GL2 ? (GL2)gl : null;
        this.gl3 = gl instanceof GL3 ? (GL3)gl : null;
        this.gl4 = gl instanceof GL4 ? (GL4)gl : null;
        this.glfbo = glfbo;
        this.glext = glext;
        this.texUtil = new TextureUtil(gl, gl2, glext);
        this.resourceOwner = new RGIRenderer(this);
    }
    
    /**
     * Enable/Disable default automatic generation of mipmaps for framebuffers
     * @param v  Default is true
     */
    public void RGISetGenerateMipmapsForFrameBuffer(boolean v) {
        generateMipmapsForFramebuffers = v;
    }


    public void RGISetDebugEnabled(boolean v) {
        debug = v;
    }

    @Override
    public void RGIPopDebugGroup() {
        if (debug && caps.contains(Caps.GLDebug)) {
            glext.glPopDebugGroup();
            debugGroupId--;
        }
    }

    @Override
    public void RGIPushDebugGroup(String name) {
        if (debug && caps.contains(Caps.GLDebug)) {
            if (name == null) name = "Group " + debugGroupId;
            glext.glPushDebugGroup(GLExt.GL_DEBUG_SOURCE_APPLICATION, debugGroupId, name);
            debugGroupId++;
        }
    }

    


    @Override
    public Statistics RGIGetStatistics() {
        return statistics;
    }

    @Override 
    public EnumSet<Caps> RGIGetCaps() {
        return caps;
    }

    // Not making public yet ...
    @Override
    public EnumMap<Limits, Integer> RGIGetLimits() {
        return limits;
    }

    private HashSet<String> loadExtensions() {
        HashSet<String> extensionSet = new HashSet<>(64);
        if (caps.contains(Caps.OpenGL30)) {
            // If OpenGL3+ is available, use the non-deprecated way
            // of getting supported extensions.
            gl3.glGetInteger(GL3.GL_NUM_EXTENSIONS, intBuf16);
            int extensionCount = intBuf16.get(0);
            for (int i = 0; i < extensionCount; i++) {
                String extension = gl3.glGetString(GL3.GL_EXTENSIONS, i);
                extensionSet.add(extension);
            }
        } else if (caps.contains(Caps.OpenGLES30)) {
            GLES_30 gles = (GLES_30) gl;
            gles.glGetInteger(GLES_30.GL_NUM_EXTENSIONS, intBuf16);
            int extensionCount = intBuf16.get(0);
            for (int i = 0; i < extensionCount; i++) {
                String extension = gles.glGetString(GLES_30.GL_EXTENSIONS, i);
                extensionSet.add(extension);
            }
        } else {
            extensionSet.addAll(Arrays.asList(gl.glGetString(GL.GL_EXTENSIONS).split(" ")));
        }
        return extensionSet;
    }

    public static boolean RGIIsWebGL(String version) {
        return version.contains("WebGL");
    }

    public static int RGIExtractVersion(String version) {
        if (version.startsWith("WebGL 2.0")) return 300;
        Matcher m = GLVERSION_PATTERN.matcher(version);
        if (m.matches()) {
            int major = Integer.parseInt(m.group(1));
            int minor = Integer.parseInt(m.group(2));
            if (minor >= 10 && minor % 10 == 0) {
                // some versions can look like "1.30" instead of "1.3".
                // make sure to correct for this
                minor /= 10;
            }
            return major * 100 + minor * 10;
        } else {
            return -1;
        }
    }

    private boolean hasExtension(String extensionName) {
        if (extensions.contains(extensionName)) {
            return true;
        }

        if (extensionName.startsWith("GL_")) {
            return extensions.contains(extensionName.substring(3));
        } else {
            return extensions.contains("GL_" + extensionName);
        }
    }

    private boolean hasAnyExtension(String... extensionNames) {
        for (String extensionName : extensionNames) {
            if (hasExtension(extensionName)) {
                return true;
            }
        }
        return false;
    }

    private void loadCapabilitiesES() {
        String version = gl.glGetString(GL.GL_VERSION);
        int oglVer = RGIExtractVersion(version);
        if (RGIIsWebGL(version)) {
            caps.add(Caps.WebGL);       
        }
        caps.add(Caps.GLSL100);
        caps.add(Caps.OpenGLES20);

        caps.add(Caps.Multisample);

        if (oglVer >= 300) {
            caps.add(Caps.OpenGLES30);
            caps.add(Caps.GLSL300);
            // Instancing is core in GLES300
            caps.add(Caps.MeshInstancing);
        }
        if (oglVer >= 310) {
            caps.add(Caps.OpenGLES31);
            caps.add(Caps.GLSL310);
        }
        if (oglVer >= 320) {
            caps.add(Caps.OpenGLES32);
            caps.add(Caps.GLSL320);
            caps.add(Caps.GeometryShader);
            caps.add(Caps.TesselationShader);
        }
        // Important: Do not add OpenGL20 - that's the desktop capability!
    }

    private void loadCapabilitiesGL2() {
        int oglVer = RGIExtractVersion(gl.glGetString(GL.GL_VERSION));

        if (oglVer >= 200) {
            caps.add(Caps.OpenGL20);
            if (oglVer >= 210) {
                caps.add(Caps.OpenGL21);
            }
            if (oglVer >= 300) {
                caps.add(Caps.OpenGL30);
            }
            if (oglVer >= 310) {
                caps.add(Caps.OpenGL31);
            }
            if (oglVer >= 320) {
                caps.add(Caps.OpenGL32);
                caps.add(Caps.GeometryShader);
            }
            if (oglVer >= 330) {
                caps.add(Caps.OpenGL33);
            }
            if (oglVer >= 400) {
                caps.add(Caps.OpenGL40);
                caps.add(Caps.TesselationShader);
            }
            if (oglVer >= 410) {
                caps.add(Caps.OpenGL41);
            }
            if (oglVer >= 420) {
                caps.add(Caps.OpenGL42);
            }
            if (oglVer >= 430) {
                caps.add(Caps.OpenGL43);
                caps.add(Caps.ComputeShader);
                caps.add(Caps.IndirectDraw);
            }
            if (oglVer >= 440) {
                caps.add(Caps.OpenGL44);
            }
            if (oglVer >= 450) {
                caps.add(Caps.OpenGL45);
            }
        }

        int glslVer = RGIExtractVersion(gl.glGetString(GL.GL_SHADING_LANGUAGE_VERSION));

        switch (glslVer) {
            default:
                if (glslVer < 400) {
                    break;
                }
                // so that future OpenGL revisions won't break jme3
                // fall through intentional
            case 450:
                caps.add(Caps.GLSL450);
            case 440:
                caps.add(Caps.GLSL440);
            case 430:
                caps.add(Caps.GLSL430);
            case 420:
                caps.add(Caps.GLSL420);
            case 410:
                caps.add(Caps.GLSL410);
            case 400:
                caps.add(Caps.GLSL400);
            case 330:
                caps.add(Caps.GLSL330);
            case 150:
                caps.add(Caps.GLSL150);
            case 140:
                caps.add(Caps.GLSL140);
            case 130:
                caps.add(Caps.GLSL130);
            case 120:
                caps.add(Caps.GLSL120);
            case 110:
                caps.add(Caps.GLSL110);
            case 100:
                caps.add(Caps.GLSL100);
                break;
        }

        // Workaround, always assume we support GLSL100 & GLSL110
        // Supporting OpenGL 2.0 means supporting GLSL 1.10.
        caps.add(Caps.GLSL110);
        caps.add(Caps.GLSL100);

        // Fix issue in TestRenderToMemory when GL.GL_FRONT is the main
        // buffer being used.
        context.initialDrawBuf = getInteger(GL2.GL_DRAW_BUFFER);
        context.initialReadBuf = getInteger(GL2.GL_READ_BUFFER);

        // XXX: This has to be GL.GL_BACK for canvas on Mac
        // Since initialDrawBuf is GL.GL_FRONT for pbuffer, gotta
        // change this value later on ...
//        initialDrawBuf = GL.GL_BACK;
//        initialReadBuf = GL.GL_BACK;
    }

    private void loadCapabilitiesCommon() {
        extensions = loadExtensions();
        if (gl4 != null && hasExtension("GL_ARB_indirect_parameters")) {
            caps.add(Caps.IndirectDrawCount);
        }
        if (gl4 != null && hasExtension("GL_ARB_bindless_texture")) {
            caps.add(Caps.BindlessTextures);
        }

        limits.put(Limits.VertexTextureUnits, getInteger(GL.GL_MAX_VERTEX_TEXTURE_IMAGE_UNITS));
        if (limits.get(Limits.VertexTextureUnits) > 0) {
            caps.add(Caps.VertexTextureFetch);
        }

        limits.put(Limits.FragmentTextureUnits, getInteger(GL.GL_MAX_TEXTURE_IMAGE_UNITS));
        int combinedTextureUnits = getInteger(GL.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS);
        if (combinedTextureUnits > 0) {
            context.boundTextures = java.util.Arrays.copyOf(context.boundTextures, combinedTextureUnits);
        }

        if (caps.contains(Caps.OpenGLES20)) {
            limits.put(Limits.FragmentUniformVectors, getInteger(GL.GL_MAX_FRAGMENT_UNIFORM_VECTORS));
            limits.put(Limits.VertexUniformVectors, getInteger(GL.GL_MAX_VERTEX_UNIFORM_VECTORS));
        } else {
            limits.put(Limits.FragmentUniformVectors, getInteger(GL.GL_MAX_FRAGMENT_UNIFORM_COMPONENTS) / 4);
            limits.put(Limits.VertexUniformVectors, getInteger(GL.GL_MAX_VERTEX_UNIFORM_COMPONENTS) / 4);
        }

        limits.put(Limits.VertexAttributes, getInteger(GL.GL_MAX_VERTEX_ATTRIBS));
        limits.put(Limits.TextureSize, getInteger(GL.GL_MAX_TEXTURE_SIZE));
        limits.put(Limits.CubemapSize, getInteger(GL.GL_MAX_CUBE_MAP_TEXTURE_SIZE));

        if ((hasExtension("GL_ARB_draw_instanced") &&
                hasExtension("GL_ARB_instanced_arrays"))
                || caps.contains(Caps.OpenGL33)
                || caps.contains(Caps.OpenGLES30)
                || caps.contains(Caps.WebGL)) {
            // TODO: If there were a way to call the EXT extension for GLES2, should check also (hasExtension("GL_EXT_draw_instanced") && hasExtension("GL_EXT_instanced_arrays"))
            caps.add(Caps.MeshInstancing);
        }

        if (hasExtension("GL_OES_element_index_uint") || gl2 != null
                || caps.contains(Caps.OpenGLES30) || caps.contains(Caps.WebGL)) {
            caps.add(Caps.IntegerIndexBuffer);
        }

        if (hasAnyExtension("GL_OES_texture_buffer", "GL_EXT_texture_buffer") 
            || caps.contains(Caps.OpenGL31)
            || caps.contains(Caps.OpenGLES32)
        ) {
            caps.add(Caps.TextureBuffer);
        }

        // == texture format extensions ==

        boolean coreFloatTextures = caps.contains(Caps.OpenGL30)
                || caps.contains(Caps.OpenGLES30)
                || caps.contains(Caps.WebGL);
        boolean arbFloatTextures = hasExtension("GL_ARB_texture_float");
        boolean hasFloatTexture = coreFloatTextures || arbFloatTextures || hasExtension("GL_OES_texture_float");
        boolean hasHalfFloatTexture = coreFloatTextures || hasExtension("GL_OES_texture_half_float")
                || (arbFloatTextures && hasExtension("GL_ARB_half_float_pixel"));

        if (hasFloatTexture) {
            caps.add(Caps.FloatTexture);
        }

        if (hasHalfFloatTexture) {
            caps.add(Caps.HalfFloatTexture);
        }

        if (hasFloatTexture && (caps.contains(Caps.OpenGL30) || hasExtension("GL_OES_texture_float_linear"))) {
            caps.add(Caps.FloatTextureFilter);
        }

        if (hasHalfFloatTexture && (caps.contains(Caps.OpenGL30)
                || caps.contains(Caps.OpenGLES30)
                || hasExtension("GL_OES_texture_half_float_linear"))) {
            caps.add(Caps.HalfFloatTextureFilter);
        }

        // integer texture format extensions
        if (hasExtension("GL_EXT_texture_integer") || caps.contains(Caps.OpenGL30)
                || caps.contains(Caps.OpenGLES30) || caps.contains(Caps.WebGL)) {
            caps.add(Caps.IntegerTexture);
        }

        if (hasExtension("GL_OES_depth_texture") || hasExtension("WEBGL_depth_texture") || gl2 != null
                || caps.contains(Caps.OpenGLES30) || caps.contains(Caps.WebGL)) {
            caps.add(Caps.DepthTexture);
        }

        if (gl2 != null || caps.contains(Caps.OpenGLES30)) {
            caps.add(Caps.TextureShadowCompare);
        }

        if (caps.contains(Caps.OpenGL20) || caps.contains(Caps.OpenGLES30) || caps.contains(Caps.WebGL)
                || hasExtension("GL_OES_depth24")) {
            caps.add(Caps.Depth24);
        }

        if (caps.contains(Caps.OpenGL20) || hasExtension("GL_OES_depth32")) {
            caps.add(Caps.Depth32);
        }

        if (caps.contains(Caps.OpenGL20) || caps.contains(Caps.OpenGLES30) || caps.contains(Caps.WebGL) ||
                hasExtension("GL_OES_rgb8_rgba8") ||
                hasExtension("GL_ARM_rgba8") ||
                hasExtension("GL_EXT_texture_format_BGRA8888")) {
            caps.add(Caps.Rgba8);
        }

        if (caps.contains(Caps.OpenGL30) || caps.contains(Caps.OpenGLES30) || caps.contains(Caps.WebGL)
                || hasAnyExtension("GL_OES_packed_depth_stencil", "GL_EXT_packed_depth_stencil")) {
            caps.add(Caps.PackedDepthStencilBuffer);
        }

        boolean hasDesktopFloatColorBuffer = (hasExtension("GL_ARB_color_buffer_float")
                && hasExtension("GL_ARB_texture_float")
                && hasExtension("GL_ARB_half_float_pixel"))
                || caps.contains(Caps.OpenGL30);
        boolean hasExtFloatColorBuffer = hasExtension("GL_EXT_color_buffer_float");
        boolean hasExtHalfFloatColorBuffer = hasExtension("GL_EXT_color_buffer_half_float");

        if (hasDesktopFloatColorBuffer || hasExtFloatColorBuffer) {
            caps.add(Caps.FloatColorBuffer);
            caps.add(Caps.FloatColorBufferR);
            caps.add(Caps.FloatColorBufferRG);
            caps.add(Caps.FloatColorBufferRGBA);
            caps.add(Caps.HalfFloatColorBufferR);
            caps.add(Caps.HalfFloatColorBufferRG);
            caps.add(Caps.HalfFloatColorBufferRGBA);
        } else if (hasExtHalfFloatColorBuffer && hasHalfFloatTexture) {
            caps.add(Caps.HalfFloatColorBufferRGBA);
        }

        if (hasDesktopFloatColorBuffer) {
            caps.add(Caps.FloatColorBufferRGB);
            caps.add(Caps.HalfFloatColorBufferRGB);
        }

        if (caps.contains(Caps.OpenGL30) || caps.contains(Caps.OpenGLES30) || caps.contains(Caps.WebGL)
                || hasExtension("GL_ARB_depth_buffer_float")) {
            caps.add(Caps.FloatDepthBuffer);
        }

        if ((hasExtension("GL_EXT_packed_float") && hasFloatTexture)
                || caps.contains(Caps.OpenGL30)
                || caps.contains(Caps.OpenGLES30)
                || caps.contains(Caps.WebGL)) {
            caps.add(Caps.PackedFloatTexture);
        }

        if ((hasExtension("GL_EXT_packed_float") && hasDesktopFloatColorBuffer)
                || caps.contains(Caps.OpenGL30) || hasExtFloatColorBuffer) {
            caps.add(Caps.PackedFloatColorBuffer);
        }

        if (hasExtension("GL_EXT_texture_shared_exponent") || caps.contains(Caps.OpenGL30)
                || caps.contains(Caps.OpenGLES30) || caps.contains(Caps.WebGL)) {
            caps.add(Caps.SharedExponentTexture);
        }

        if (hasAnyExtension("GL_EXT_texture_compression_s3tc",
                "WEBGL_compressed_texture_s3tc",
                "WEBKIT_WEBGL_compressed_texture_s3tc",
                "MOZ_WEBGL_compressed_texture_s3tc")) {
            caps.add(Caps.TextureCompressionS3TC);
        }

        if (hasAnyExtension("GL_ARB_texture_compression_bptc",
                "EXT_texture_compression_bptc")
                || caps.contains(Caps.OpenGL42)) {
            caps.add(Caps.TextureCompressionBPTC);
        }

        if (hasExtension("GL_EXT_texture_compression_rgtc") || caps.contains(Caps.OpenGL30)) {
            caps.add(Caps.TextureCompressionRGTC);
        }

        if (hasExtension("GL_ARB_ES3_compatibility")
                || caps.contains(Caps.OpenGL43)
                || caps.contains(Caps.OpenGLES30)
                || caps.contains(Caps.WebGL)
                || hasExtension("WEBGL_compressed_texture_etc")) {
            caps.add(Caps.TextureCompressionETC2);
            caps.add(Caps.TextureCompressionETC1);
        } else if (hasAnyExtension("GL_OES_compressed_ETC1_RGB8_texture",
                "WEBGL_compressed_texture_etc1")) {
            caps.add(Caps.TextureCompressionETC1);
        }

        // == end texture format extensions ==

        if (hasExtension("GL_ARB_vertex_array_object")
                || caps.contains(Caps.OpenGL30)
                || caps.contains(Caps.OpenGLES30)
                || caps.contains(Caps.WebGL)) {
            caps.add(Caps.VertexBufferArray);
        }

        if (hasExtension("GL_ARB_texture_non_power_of_two") ||
                hasExtension("GL_OES_texture_npot") ||
                caps.contains(Caps.OpenGL20) || caps.contains(Caps.OpenGLES30)
                || caps.contains(Caps.WebGL)) {
            caps.add(Caps.NonPowerOfTwoTextures);
        } else {
            logger.log(Level.WARNING, "Your graphics card does not "
                    + "support non-power-of-2 textures. "
                    + "Some features might not work.");
        }

        if (caps.contains(Caps.OpenGLES20)) {
            // OpenGL ES 2 has some limited support for NPOT textures
            caps.add(Caps.PartialNonPowerOfTwoTextures);
        }

        if (hasExtension("GL_EXT_texture_array") || caps.contains(Caps.OpenGL30)
                || caps.contains(Caps.OpenGLES30) || caps.contains(Caps.WebGL)) {
            caps.add(Caps.TextureArray);
        }

        if (hasExtension("GL_EXT_texture_filter_anisotropic")) {
            caps.add(Caps.TextureFilterAnisotropic);
            floatBuf16.clear();
            gl.glGetFloat(GLExt.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT, floatBuf16);
            limits.put(Limits.TextureAnisotropy,
                    Math.max(1, Math.round(floatBuf16.get(0))));
        } else {
            limits.put(Limits.TextureAnisotropy, 1);
        }

        if (hasExtension("GL_EXT_framebuffer_object")
                || caps.contains(Caps.OpenGL30)
                || caps.contains(Caps.OpenGLES20)) {
            caps.add(Caps.FrameBuffer);

            limits.put(Limits.RenderBufferSize, getInteger(GLFbo.GL_MAX_RENDERBUFFER_SIZE_EXT));
            limits.put(Limits.FrameBufferAttachments, getInteger(GLFbo.GL_MAX_COLOR_ATTACHMENTS_EXT));

            if (hasExtension("GL_EXT_framebuffer_blit") || caps.contains(Caps.OpenGL30)
                    || caps.contains(Caps.OpenGLES30) || caps.contains(Caps.WebGL)) {
                caps.add(Caps.FrameBufferBlit);
            }

            if (hasExtension("GL_EXT_framebuffer_multisample") || caps.contains(Caps.OpenGL30)
                    || caps.contains(Caps.OpenGLES30) || caps.contains(Caps.WebGL)) {
                caps.add(Caps.FrameBufferMultisample);
                limits.put(Limits.FrameBufferSamples, getInteger(GLExt.GL_MAX_SAMPLES_EXT));
            }


            // Current GLES backends do not implement multisample texture allocation,
            // even when the context reports OpenGL ES 3.1 or later.
            if (!caps.contains(Caps.OpenGLES20)
                    && (hasExtension("GL_ARB_texture_multisample") || caps.contains(Caps.OpenGL32))) {
                caps.add(Caps.TextureMultisample);
                limits.put(Limits.ColorTextureSamples, getInteger(GLExt.GL_MAX_COLOR_TEXTURE_SAMPLES));
                limits.put(Limits.DepthTextureSamples, getInteger(GLExt.GL_MAX_DEPTH_TEXTURE_SAMPLES));
                if (!limits.containsKey(Limits.FrameBufferSamples)) {
                    // In case they want to query samples on main FB ...
                    limits.put(Limits.FrameBufferSamples, limits.get(Limits.ColorTextureSamples));
                }
            }

            if (hasExtension("GL_ARB_draw_buffers")
                    || hasExtension("WEBGL_draw_buffers")
                    || caps.contains(Caps.OpenGL20)
                    || caps.contains(Caps.OpenGL30)
                    || caps.contains(Caps.OpenGLES30)
                    || caps.contains(Caps.WebGL)) {
                limits.put(Limits.FrameBufferMrtAttachments, getInteger(GLExt.GL_MAX_DRAW_BUFFERS_ARB));
                if (limits.get(Limits.FrameBufferMrtAttachments) > 1) {
                    caps.add(Caps.FrameBufferMRT);
                }
            } else {
                limits.put(Limits.FrameBufferMrtAttachments, 1);
            }
        }

        if (hasExtension("GL_ARB_multisample") || caps.contains(Caps.OpenGL20) /*|| caps.contains(Caps.OpenGLES20)*/) {
            boolean available = getInteger(GLExt.GL_SAMPLE_BUFFERS_ARB) != 0;
            int samples = getInteger(GLExt.GL_SAMPLES_ARB);
            logger.log(Level.FINER, "Samples: {0}", samples);
            boolean enabled = gl.glIsEnabled(GLExt.GL_MULTISAMPLE_ARB);
            if (samples > 0 && available && !enabled) {
                // Doesn't seem to be necessary. OGL spec says it's always
                // set by default?
                gl.glEnable(GLExt.GL_MULTISAMPLE_ARB);
            }
            caps.add(Caps.Multisample);
        }

        // Supports sRGB pipeline.
        if ((hasExtension("GL_ARB_framebuffer_sRGB") && hasExtension("GL_EXT_texture_sRGB"))
                || hasExtension("GL_EXT_sRGB")
                || caps.contains(Caps.OpenGL30) || caps.contains(Caps.OpenGLES30)
                || caps.contains(Caps.WebGL)) {
            caps.add(Caps.Srgb);
        }
        if (hasExtension("GL_ARB_framebuffer_sRGB")
                || caps.contains(Caps.OpenGL30)
                || hasExtension("GL_EXT_sRGB_write_control")) {
            caps.add(Caps.SrgbWriteControl);
        }

        // Supports seamless cubemap
        if (hasExtension("GL_ARB_seamless_cube_map") || caps.contains(Caps.OpenGL32)) {
            caps.add(Caps.SeamlessCubemap);
        }

        if ((caps.contains(Caps.OpenGLES30) || caps.contains(Caps.WebGL)
                || caps.contains(Caps.OpenGL32)) && !hasExtension("GL_ARB_compatibility")) {
            if (JmeSystem.getPlatform().getOs() != Platform.Os.iOS) { // some features are not supported on iOS
                caps.add(Caps.CoreProfile);
            }
        }

        if (hasExtension("GL_ARB_get_program_binary") || caps.contains(Caps.OpenGL41)) {
            int binaryFormats = getInteger(GLExt.GL_NUM_PROGRAM_BINARY_FORMATS);
            if (binaryFormats > 0) {
                caps.add(Caps.BinaryShader);
            }
        }

        if (gl.supportsGpuTimerQuery()
                && (caps.contains(Caps.OpenGL33)
                || hasExtension("GL_ARB_timer_query")
                || (caps.contains(Caps.OpenGLES20) && hasExtension("GL_EXT_disjoint_timer_query")))) {
            caps.add(Caps.GpuTimerQuery);
        }

        if (hasExtension("GL_OES_geometry_shader") || hasExtension("GL_EXT_geometry_shader")) {
            caps.add(Caps.GeometryShader);
        }

        if (hasExtension("GL_OES_tessellation_shader") || hasExtension("GL_EXT_tessellation_shader")) {
            caps.add(Caps.TesselationShader);
        }

        if (hasExtension("GL_ARB_shader_storage_buffer_object") || caps.contains(Caps.OpenGL43)
                || caps.contains(Caps.OpenGLES31)) {
            caps.add(Caps.ShaderStorageBufferObject);
            limits.put(Limits.ShaderStorageBufferObjectMaxBlockSize,
                    getInteger(GL4.GL_MAX_SHADER_STORAGE_BLOCK_SIZE));
            // Commented out until we support ComputeShaders and the ComputeShader Cap
            // limits.put(Limits.ShaderStorageBufferObjectMaxComputeBlocks, getInteger(GL4.GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS));
            if (caps.contains(Caps.GeometryShader)) {
                limits.put(Limits.ShaderStorageBufferObjectMaxGeometryBlocks,
                        getInteger(GL4.GL_MAX_GEOMETRY_SHADER_STORAGE_BLOCKS));
            }
            limits.put(Limits.ShaderStorageBufferObjectMaxFragmentBlocks,
                    getInteger(GL4.GL_MAX_FRAGMENT_SHADER_STORAGE_BLOCKS));
            limits.put(Limits.ShaderStorageBufferObjectMaxVertexBlocks,
                    getInteger(GL4.GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS));
            if (caps.contains(Caps.TesselationShader)) {
                limits.put(Limits.ShaderStorageBufferObjectMaxTessControlBlocks,
                        getInteger(GL4.GL_MAX_TESS_CONTROL_SHADER_STORAGE_BLOCKS));
                limits.put(Limits.ShaderStorageBufferObjectMaxTessEvaluationBlocks,
                        getInteger(GL4.GL_MAX_TESS_EVALUATION_SHADER_STORAGE_BLOCKS));
            }
            limits.put(Limits.ShaderStorageBufferObjectMaxCombineBlocks,
                    getInteger(GL4.GL_MAX_COMBINED_SHADER_STORAGE_BLOCKS));
        }

        if (hasExtension("GL_ARB_uniform_buffer_object") || caps.contains(Caps.OpenGL31)
                || caps.contains(Caps.WebGL)
                || (caps.contains(Caps.OpenGLES30) && JmeSystem.getPlatform().getOs() != Platform.Os.iOS)) {
            caps.add(Caps.UniformBufferObject);
            limits.put(Limits.UniformBufferObjectMaxBlockSize,
                    getInteger(GL3.GL_MAX_UNIFORM_BLOCK_SIZE));
            if (caps.contains(Caps.GeometryShader)) {
                limits.put(Limits.UniformBufferObjectMaxGeometryBlocks,
                        getInteger(GL3.GL_MAX_GEOMETRY_UNIFORM_BLOCKS));
            }
            limits.put(Limits.UniformBufferObjectMaxFragmentBlocks,
                    getInteger(GL3.GL_MAX_FRAGMENT_UNIFORM_BLOCKS));
            limits.put(Limits.UniformBufferObjectMaxVertexBlocks,
                    getInteger(GL3.GL_MAX_VERTEX_UNIFORM_BLOCKS));
        }

        if (caps.contains(Caps.OpenGL20) || caps.contains(Caps.OpenGLES30) || caps.contains(Caps.WebGL)) {
            caps.add(Caps.UnpackRowLength);
        }

        if (caps.contains(Caps.OpenGL43) || hasExtension("GL_KHR_debug") ) {
            caps.add(Caps.GLDebug);
        }

        // Print context information
        logger.log(Level.INFO, "OpenGL Renderer Information\n" +
                        " * Vendor: {0}\n" +
                        " * Renderer: {1}\n" +
                        " * OpenGL Version: {2}\n" +
                        " * GLSL Version: {3}\n" +
                        " * Profile: {4}",
                new Object[]{
                        gl.glGetString(GL.GL_VENDOR),
                        gl.glGetString(GL.GL_RENDERER),
                        gl.glGetString(GL.GL_VERSION),
                        gl.glGetString(GL.GL_SHADING_LANGUAGE_VERSION),
                        caps.contains(Caps.CoreProfile) ? "Core" : "Compatibility"
                });

        // Print capabilities (if fine logging is enabled)
        if (logger.isLoggable(Level.FINE)) {
            StringBuilder sb = new StringBuilder();
            sb.append("Supported capabilities: \n");
            for (Caps cap : caps)
            {
                sb.append("\t").append(cap.toString()).append("\n");
            }

            sb.append("\nHardware limits: \n");
            for (Limits limit : Limits.values()) {
                Integer value = limits.get(limit);
                if (value == null) {
                    value = 0;
                }
                sb.append("\t").append(limit.name()).append(" = ")
                  .append(value).append("\n");
            }

            logger.log(Level.FINE, sb.toString());
        }

        texUtil.initialize(caps);
    }

    private void loadCapabilities() {
        if (gl2 != null && !(gl instanceof GLES_30)) {
            loadCapabilitiesGL2();
        } else {
            loadCapabilitiesES();
        }
        loadCapabilitiesCommon();
    }

    private int getInteger(int en) {
        intBuf16.clear();
        gl.glGetInteger(en, intBuf16);
        return intBuf16.get(0);
    }

    private boolean getBoolean(int en) {
        gl.glGetBoolean(en, nameBuf);
        return nameBuf.get(0) != (byte)0;
    }

    private int getUniformBlockIndex(int program, String uniformBlockName) {
        if (gl3 != null) {
            return gl3.glGetUniformBlockIndex(program, uniformBlockName);
        }
        return glext.glGetUniformBlockIndex(program, uniformBlockName);
    }

    private void bindUniformBufferBase(int bindingPoint, int buffer) {
        if (gl3 != null) {
            gl3.glBindBufferBase(GL3.GL_UNIFORM_BUFFER, bindingPoint, buffer);
        } else {
            glext.glBindBufferBase(GL3.GL_UNIFORM_BUFFER, bindingPoint, buffer);
        }
    }

    private void bindUniformBlock(int program, int uniformBlockIndex, int uniformBlockBinding) {
        if (gl3 != null) {
            gl3.glUniformBlockBinding(program, uniformBlockIndex, uniformBlockBinding);
        } else {
            glext.glUniformBlockBinding(program, uniformBlockIndex, uniformBlockBinding);
        }
    }

    private int getProgramResourceIndex(int program, int programInterface, String name) {
        if (gl4 != null) {
            return gl4.glGetProgramResourceIndex(program, programInterface, name);
        }
        return glext.glGetProgramResourceIndex(program, programInterface, name);
    }

    private void bindShaderStorageBufferBase(int bindingPoint, int buffer) {
        if (gl4 != null) {
            gl4.glBindBufferBase(GL4.GL_SHADER_STORAGE_BUFFER, bindingPoint, buffer);
        } else {
            glext.glBindBufferBase(GL4.GL_SHADER_STORAGE_BUFFER, bindingPoint, buffer);
        }
    }

    private void bindShaderStorageBlock(int program, int storageBlockIndex, int storageBlockBinding) {
        if (gl4 != null) {
            gl4.glShaderStorageBlockBinding(program, storageBlockIndex, storageBlockBinding);
        } else {
            glext.glShaderStorageBlockBinding(program, storageBlockIndex, storageBlockBinding);
        }
    }

    @SuppressWarnings("fallthrough")
    @Override
    public void RGIInitialize() {
        resourceThread = Thread.currentThread();
        loadCapabilities();
        supportedLineWidth = Float.NaN;

        // Initialize default state..
        gl.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 1);

        if (caps.contains(Caps.SeamlessCubemap)) {
            // Enable this globally. Should be OK.
            gl.glEnable(GLExt.GL_TEXTURE_CUBE_MAP_SEAMLESS);
        }

        if (caps.contains(Caps.CoreProfile)) {
            // Core Profile requires VAO to be bound.
            if(gl3!=null){
                gl3.glGenVertexArrays(intBuf16);
                int vaoId = intBuf16.get(0);
                gl3.glBindVertexArray(vaoId);
            }else if(gl instanceof GLES_30){
                ((GLES_30)gl).glGenVertexArrays(intBuf16);
                int vaoId = intBuf16.get(0);
                ((GLES_30)gl).glBindVertexArray(vaoId);                
            }   else{
                throw new UnsupportedOperationException("Core profile not supported");
            }
        }
        if (gl2 != null && !(gl instanceof GLES_30)) {
            gl2.glEnable(GL2.GL_VERTEX_PROGRAM_POINT_SIZE);
            if (!caps.contains(Caps.CoreProfile)) {
                gl2.glEnable(GL2.GL_POINT_SPRITE);
            }
        }

        // Without FBO support, even querying GL_FRAMEBUFFER_BINDING is invalid.
        // Otherwise the presentation framebuffer can be nonzero, notably on iOS.
        defaultFBO = caps.contains(Caps.FrameBuffer) ? getInteger(GL.GL_FRAMEBUFFER_BINDING) : 0;
        context.boundFBO = defaultFBO;
        context.boundFB = null;
    }

    @Override
    public void RGIInvalidateState() {
        pendingState.clear();
        depthRangeKnown = false;
        // Restore native draw state before resetting the cache to the same defaults.
        // Do not use applyRenderState(): cached values may no longer match OpenGL.
        gl.glDisable(GL.GL_DEPTH_TEST);
        gl.glDepthFunc(GL.GL_LESS);
        gl.glDepthMask(true);
        gl.glColorMask(true, true, true, true);
        gl.glDisable(GL.GL_POLYGON_OFFSET_FILL);
        gl.glPolygonOffset(0f, 0f);
        gl.glDisable(GL.GL_CULL_FACE);
        gl.glCullFace(GL.GL_BACK);
        gl.glDisable(GL.GL_BLEND);
        gl.glBlendEquationSeparate(GL2.GL_FUNC_ADD, GL2.GL_FUNC_ADD);
        gl.glBlendFunc(GL.GL_ONE, GL.GL_ZERO);
        gl.glDisable(GL.GL_STENCIL_TEST);
        gl.glStencilOpSeparate(GL.GL_FRONT_AND_BACK, GL.GL_KEEP, GL.GL_KEEP, GL.GL_KEEP);
        gl.glStencilFuncSeparate(GL.GL_FRONT_AND_BACK, GL.GL_ALWAYS, 0, -1);
        gl.glLineWidth(1f);
        if (gl2 != null) {
            gl2.glPolygonMode(GL.GL_FRONT_AND_BACK, GL2.GL_FILL);
        }

        // Establish native binding defaults without trusting the old cache.
        gl.glActiveTexture(GL.GL_TEXTURE0);
        if (caps.contains(Caps.FrameBuffer)) {
            // Reset both read and draw bindings, including nonzero platform defaults.
            // Do not select mainFbOverride here: cleanup/resetGLObjects also call
            // invalidation, and must not allocate or recreate its resources.
            glfbo.glBindFramebufferEXT(GLFbo.GL_FRAMEBUFFER_EXT, defaultFBO);
        }
        if (caps.contains(Caps.SrgbWriteControl) && caps.contains(Caps.Srgb)) {
            if (mainFrameBufferSrgb) {
                gl.glEnable(GLExt.GL_FRAMEBUFFER_SRGB_EXT);
            } else {
                gl.glDisable(GLExt.GL_FRAMEBUFFER_SRGB_EXT);
            }
        }

        context.reset();
        context.boundFBO = defaultFBO;
        context.srgbWriteEnabled = mainFrameBufferSrgb;
        Arrays.fill(vertexAttribDivisorsInvalid, true);
        if (caps.contains(Caps.OpenGL20)) {
            context.initialDrawBuf = getInteger(GL2.GL_DRAW_BUFFER);
            context.initialReadBuf = getInteger(GL2.GL_READ_BUFFER);
        }
    }

    /**
     * Abandons native names after context loss; this is not a reversible close
     * preflight. Existing CPU lists can only discard their holds. If they prevent
     * completion, cancel those lists and retry on the owning context thread.
     * No abandoned name is deleted in the replacement context.
     *
     * <pre>{@code
     * // 第一步：宿主已确认旧 GL context 丢失，在设备线程执行 reset。
     * try {
     *     driver.RGIResetGLObjects();
     * } catch (IllegalStateException pendingCpuWork) {
     *     // 第二步：停止提交，通知准备线程 discard 旧列表并等待取消完成。
     *     // 第三步：回到设备线程重试 reset，再创建新代资源和录制新列表。
     * }
     * }</pre>
     */
    @Override
    public void RGIResetGLObjects() {
        if (resourceThread != null && resourceThread != Thread.currentThread()) {
            throw new IllegalStateException("Context reset requires the initialized rendering thread");
        }
        checkResourceLifecycleIdle();
        resourceLifecycleOperation = true;
        try {
            // Check every native callback guard before mutating any participant.
            if (resourceRetention != null) {
                resourceRetention.checkCanAbandonGeneration();
            }
            for (LegacyResourceOwner entry : legacyResourceOwners.values()) {
                entry.retention.checkCanAbandonGeneration();
                if (!entry.abandoned) {
                    entry.owner.checkCanAbandon();
                }
            }
            if (gpuCompletions != null) {
                gpuCompletions.checkCanAbandon();
            }
            resetContextResources();
        } finally {
            resourceLifecycleOperation = false;
        }
    }

    private void resetContextResources() {
        IllegalStateException contextLost = new IllegalStateException("OpenGL context was reset");
        explicitContextLost = true;
        explicitGeneration = new Object();
        if (resourceRetention != null) {
            // Freeze the old generation even if producer cancellation is still pending.
            resourceRetention.abandonGpuGeneration(contextLost);
        }
        for (LegacyResourceOwner entry : legacyResourceOwners.values()) {
            entry.retention.abandonGpuGeneration(contextLost);
        }
        if (gpuCompletions != null) {
            // Context loss invalidates old sync names even if retained CPU work
            // still prevents the remaining resource reset. Cancel that work and retry.
            gpuCompletions.abandon(contextLost);
            gpuCompletions = null;
        }
        // Registered NativeObject clones must not delete old names during a delayed reset.
        objManager.resetObjects();
        for (IntMap.Entry<FrameBufferState> entry : frameBufferStates) {
            FrameBufferState state = entry.getValue();
            for (int i = 0; i < state.renderBuffers.size(); i++) {
                state.renderBuffers.get(i).target.resetObject();
            }
        }
        frameBufferStates.clear();
        Throwable failure = null;
        for (LegacyResourceOwner entry : legacyResourceOwners.values()) {
            if (!entry.abandoned) {
                try {
                    entry.owner.abandonResources();
                    entry.abandoned = true;
                } catch (RuntimeException | Error cleanup) {
                    failure = appendResourceFailure(failure, cleanup);
                }
            }
        }
        if (explicitSamplers != null) {
            explicitSamplers.invalidate();
            explicitSamplers = null;
        }
        explicitSamplerCleanupPending = false;
        for (ExplicitHandle resource : ownedExplicitResources) {
            resource.destroyed = true;
        }
        ownedExplicitResources.clear();
        for (List<LegacyProgramMirror> versions : legacyProgramMirrors.values()) {
            for (LegacyProgramMirror mirror : versions) {
                LegacyUniformSnapshot.releaseExecutionUniforms(mirror.uniforms);
            }
        }
        legacyProgramMirrors.clear();
        explicitPrograms.clear();
        explicitPipelines.clear();
        explicitInputs.clear();
        explicitBuffers.clear();
        pendingState.clear();
        explicitIndirectBuffer = 0;
        if (resourceCommands != null) {
            resourceCommands.invalidate();
            resourceCommands = null;
        }
        if (resourceRetention != null) {
            // Retain the frozen registry until producers release their CPU holds.
            try {
                resourceRetention.invalidate();
                resourceRetention = null;
            } catch (RuntimeException | Error cleanup) {
                failure = appendResourceFailure(failure, cleanup);
            }
        }
        for (LegacyResourceOwner entry : legacyResourceOwners.values().toArray(new LegacyResourceOwner[0])) {
            try {
                entry.retention.invalidate();
                if (entry.abandoned) {
                    legacyResourceOwners.remove(entry.owner);
                }
            } catch (RuntimeException | Error cleanup) {
                failure = appendResourceFailure(failure, cleanup);
            }
        }
        bindlessCache.close(true);
        profilingActive = false;
        profilingQueries.clear();
        for (GLBufferReadback request : new java.util.ArrayList<>(bufferReadbacks)) {
            request.invalidate();
        }
        if (indirectStatistics != null) {
            indirectStatistics.close(true);
            indirectStatistics = null;
        }
        logger.log(Level.FINE, "Resetting objects and invalidating state");
        statistics.clearMemory();
        throwResourceFailure(failure);
        RGIInvalidateState();
        explicitContextLost = false;
        resourceCleanupPending = false;
    }

    @Override
    public void RGICleanup() {
        // Check recorded uses before changing any driver state.
        RGICloseResourceCommands();
        if (explicitIndirectBuffer != 0) {
            intBuf1.clear();
            intBuf1.put(explicitIndirectBuffer).flip();
            gl.glDeleteBuffers(intBuf1);
            explicitIndirectBuffer = 0;
        }
        explicitPrograms.clear();
        explicitPipelines.clear();
        explicitInputs.clear();
        explicitBuffers.clear();
        pendingState.clear();
        bindlessCache.close(false);
        if (profilingActive) {
            RGIStopProfiling();
        }
        for (int query : new java.util.ArrayList<>(profilingQueries)) {
            RGIDeleteProfilingTasks(query);
        }
        for (GLBufferReadback request : new java.util.ArrayList<>(bufferReadbacks)) {
            request.close();
        }
        if (indirectStatistics != null) {
            indirectStatistics.close(false);
            indirectStatistics = null;
        }
        logger.log(Level.FINE, "Deleting objects and invalidating state");
        texUtil.cleanup();
        objManager.deleteAllObjects(resourceOwner);
        statistics.clearMemory();
        RGIInvalidateState();
    }

    /*********************************************************************\
     |* Render State                                                      *|
     \*********************************************************************/
    @Override
    public void RGISetDepthRange(float start, float end) {
        int startBits = Float.floatToRawIntBits(start);
        int endBits = Float.floatToRawIntBits(end);
        if (depthRangeKnown && depthRangeStartBits == startBits && depthRangeEndBits == endBits) {
            return;
        }
        // Recorded draws restore this state per draw. As with other GL state,
        // native interoperation must invalidate the cache before returning.
        depthRangeKnown = false;
        gl.glDepthRange(start, end);
        depthRangeStartBits = startBits;
        depthRangeEndBits = endBits;
        depthRangeKnown = true;
    }

    @Override
    public void RGIClearBuffers(boolean color, boolean depth, boolean stencil) {
        int bits = 0;
        if (color) {
            //See explanations of the depth below, we must enable color write to be able to clear the color buffer
            if (context.colorWriteEnabled == false) {
                gl.glColorMask(true, true, true, true);
                context.colorWriteEnabled = true;
            }
            bits = GL.GL_COLOR_BUFFER_BIT;
        }
        if (depth) {
            // glClear(GL.GL_DEPTH_BUFFER_BIT) seems to not work when glDepthMask is false.
            // Here is a link to the openGL discussion:
            // http://www.opengl.org/discussion_boards/ubbthreads.php?ubb=showflat&Number=257223
            // If depth clear is requested, we enable the depth mask.
            if (context.depthWriteEnabled == false) {
                gl.glDepthMask(true);
                context.depthWriteEnabled = true;
            }
            bits |= GL.GL_DEPTH_BUFFER_BIT;
        }
        if (stencil) {
            // May need to set glStencilMask(0xFF) here if we ever allow users
            // to change the stencil mask.
            bits |= GL.GL_STENCIL_BUFFER_BIT;
        }
        if (bits != 0) {
            gl.glClear(bits);
        }
    }

    @Override
    public void RGISetBackgroundColor(ColorRGBA color) {
        if (!context.clearColor.equals(color)) {
            gl.glClearColor(color.r, color.g, color.b, color.a);
            context.clearColor.set(color);
        }
    }

    @Override
    public void RGISetDefaultAnisotropicFilter(int level) {
        if (level < 1) {
            throw new IllegalArgumentException("level cannot be less than 1");
        }
        this.defaultAnisotropicFilter = level;
    }

    @Override
    public void RGISetAlphaToCoverage(boolean value) {
        if (caps.contains(Caps.Multisample)) {
            if (value) {
                gl.glEnable(GLExt.GL_SAMPLE_ALPHA_TO_COVERAGE_ARB);
            } else {
                gl.glDisable(GLExt.GL_SAMPLE_ALPHA_TO_COVERAGE_ARB);
            }
        }
    }

    /** @deprecated Bind an {@link RGIGraphicsPipeline} with {@link #RGISetGraphicsPipeline(RGIGraphicsPipeline)} instead. */
    @Deprecated
    @Override
    public void RGIApplyRenderState(RenderState state) {
        if (gl2 != null) {
            if (state.isWireframe() && !context.wireframe) {
                gl2.glPolygonMode(GL.GL_FRONT_AND_BACK, GL2.GL_LINE);
                context.wireframe = true;
            } else if (!state.isWireframe() && context.wireframe) {
                gl2.glPolygonMode(GL.GL_FRONT_AND_BACK, GL2.GL_FILL);
                context.wireframe = false;
            }
        }

        if (state.isDepthTest() && !context.depthTestEnabled) {
            gl.glEnable(GL.GL_DEPTH_TEST);
            context.depthTestEnabled = true;
        } else if (!state.isDepthTest() && context.depthTestEnabled) {
            gl.glDisable(GL.GL_DEPTH_TEST);
            context.depthTestEnabled = false;
        }
        if (state.isDepthTest() && state.getDepthFunc() != context.depthFunc) {
            gl.glDepthFunc(convertTestFunction(state.getDepthFunc()));
            context.depthFunc = state.getDepthFunc();
        }

        if (state.isDepthWrite() && !context.depthWriteEnabled) {
            gl.glDepthMask(true);
            context.depthWriteEnabled = true;
        } else if (!state.isDepthWrite() && context.depthWriteEnabled) {
            gl.glDepthMask(false);
            context.depthWriteEnabled = false;
        }

        if (state.isColorWrite() && !context.colorWriteEnabled) {
            gl.glColorMask(true, true, true, true);
            context.colorWriteEnabled = true;
        } else if (!state.isColorWrite() && context.colorWriteEnabled) {
            gl.glColorMask(false, false, false, false);
            context.colorWriteEnabled = false;
        }

        if (state.isPolyOffset()) {
            if (!context.polyOffsetEnabled) {
                gl.glEnable(GL.GL_POLYGON_OFFSET_FILL);
                gl.glPolygonOffset(state.getPolyOffsetFactor(),
                        state.getPolyOffsetUnits());
                context.polyOffsetEnabled = true;
                context.polyOffsetFactor = state.getPolyOffsetFactor();
                context.polyOffsetUnits = state.getPolyOffsetUnits();
            } else {
                if (state.getPolyOffsetFactor() != context.polyOffsetFactor
                        || state.getPolyOffsetUnits() != context.polyOffsetUnits) {
                    gl.glPolygonOffset(state.getPolyOffsetFactor(),
                            state.getPolyOffsetUnits());
                    context.polyOffsetFactor = state.getPolyOffsetFactor();
                    context.polyOffsetUnits = state.getPolyOffsetUnits();
                }
            }
        } else {
            if (context.polyOffsetEnabled) {
                gl.glDisable(GL.GL_POLYGON_OFFSET_FILL);
                context.polyOffsetEnabled = false;
                context.polyOffsetFactor = 0;
                context.polyOffsetUnits = 0;
            }
        }

        if (state.getFaceCullMode() != context.cullMode) {
            if (state.getFaceCullMode() == RenderState.FaceCullMode.Off) {
                gl.glDisable(GL.GL_CULL_FACE);
            } else {
                gl.glEnable(GL.GL_CULL_FACE);
            }

            switch (state.getFaceCullMode()) {
                case Off:
                    break;
                case Back:
                    gl.glCullFace(GL.GL_BACK);
                    break;
                case Front:
                    gl.glCullFace(GL.GL_FRONT);
                    break;
                case FrontAndBack:
                    gl.glCullFace(GL.GL_FRONT_AND_BACK);
                    break;
                default:
                    throw new UnsupportedOperationException("Unrecognized face cull mode: "
                            + state.getFaceCullMode());
            }

            context.cullMode = state.getFaceCullMode();
        }

        // Always update the blend equations and factors when using custom blend mode.
        if (state.getBlendMode() == BlendMode.Custom) {
            changeBlendMode(BlendMode.Custom);

            blendFuncSeparate(
                    state.getCustomSfactorRGB(),
                    state.getCustomDfactorRGB(),
                    state.getCustomSfactorAlpha(),
                    state.getCustomDfactorAlpha());
            blendEquationSeparate(state.getBlendEquation(), state.getBlendEquationAlpha());

        // Update the blend equations and factors only on a mode change for all the other (common) blend modes.
        } else if (state.getBlendMode() != context.blendMode) {
            changeBlendMode(state.getBlendMode());

            switch (state.getBlendMode()) {
                case Off:
                    break;
                case Additive:
                    blendFunc(RenderState.BlendFunc.One, RenderState.BlendFunc.One);
                    break;
                case AlphaAdditive:
                    blendFunc(RenderState.BlendFunc.Src_Alpha, RenderState.BlendFunc.One);
                    break;
                case Alpha:
                    blendFunc(RenderState.BlendFunc.Src_Alpha, RenderState.BlendFunc.One_Minus_Src_Alpha);
                    break;
                case AlphaSumA:
                    blendFuncSeparate(
                        RenderState.BlendFunc.Src_Alpha,
                        RenderState.BlendFunc.One_Minus_Src_Alpha,
                        RenderState.BlendFunc.One,
                        RenderState.BlendFunc.One
                    );
                    break;
                case PremultAlpha:
                    blendFunc(RenderState.BlendFunc.One, RenderState.BlendFunc.One_Minus_Src_Alpha);
                    break;
                case Modulate:
                    blendFunc(RenderState.BlendFunc.Dst_Color, RenderState.BlendFunc.Zero);
                    break;
                case ModulateX2:
                    blendFunc(RenderState.BlendFunc.Dst_Color, RenderState.BlendFunc.Src_Color);
                    break;
                case Color:
                case Screen:
                    blendFunc(RenderState.BlendFunc.One, RenderState.BlendFunc.One_Minus_Src_Color);
                    break;
                case Exclusion:
                    blendFunc(RenderState.BlendFunc.One_Minus_Dst_Color, RenderState.BlendFunc.One_Minus_Src_Color);
                    break;
                default:
                    throw new UnsupportedOperationException("Unrecognized blend mode: "
                            + state.getBlendMode());
            }

            // All of the common modes require the ADD equation.
            // (This might change in the future?)
            blendEquationSeparate(RenderState.BlendEquation.Add, RenderState.BlendEquationAlpha.InheritColor);
        }

        if (context.stencilTest != state.isStencilTest()
                || context.frontStencilStencilFailOperation != state.getFrontStencilStencilFailOperation()
                || context.frontStencilDepthFailOperation != state.getFrontStencilDepthFailOperation()
                || context.frontStencilDepthPassOperation != state.getFrontStencilDepthPassOperation()
                || context.backStencilStencilFailOperation != state.getBackStencilStencilFailOperation()
                || context.backStencilDepthFailOperation != state.getBackStencilDepthFailOperation()
                || context.backStencilDepthPassOperation != state.getBackStencilDepthPassOperation()
                || context.frontStencilFunction != state.getFrontStencilFunction()
                || context.backStencilFunction != state.getBackStencilFunction()
                || context.frontStencilReference != state.getFrontStencilReference()
                || context.backStencilReference != state.getBackStencilReference()
                || context.frontStencilMask != state.getFrontStencilMask()
                || context.backStencilMask != state.getBackStencilMask()) {

            context.stencilTest = state.isStencilTest();
            context.frontStencilStencilFailOperation = state.getFrontStencilStencilFailOperation();
            context.frontStencilDepthFailOperation = state.getFrontStencilDepthFailOperation();
            context.frontStencilDepthPassOperation = state.getFrontStencilDepthPassOperation();
            context.backStencilStencilFailOperation = state.getBackStencilStencilFailOperation();
            context.backStencilDepthFailOperation = state.getBackStencilDepthFailOperation();
            context.backStencilDepthPassOperation = state.getBackStencilDepthPassOperation();
            context.frontStencilFunction = state.getFrontStencilFunction();
            context.backStencilFunction = state.getBackStencilFunction();
            context.frontStencilReference = state.getFrontStencilReference();
            context.backStencilReference = state.getBackStencilReference();
            context.frontStencilMask = state.getFrontStencilMask();
            context.backStencilMask = state.getBackStencilMask();

            if (state.isStencilTest()) {
                gl.glEnable(GL.GL_STENCIL_TEST);
                gl.glStencilOpSeparate(GL.GL_FRONT,
                        convertStencilOperation(state.getFrontStencilStencilFailOperation()),
                        convertStencilOperation(state.getFrontStencilDepthFailOperation()),
                        convertStencilOperation(state.getFrontStencilDepthPassOperation()));
                gl.glStencilOpSeparate(GL.GL_BACK,
                        convertStencilOperation(state.getBackStencilStencilFailOperation()),
                        convertStencilOperation(state.getBackStencilDepthFailOperation()),
                        convertStencilOperation(state.getBackStencilDepthPassOperation()));
                gl.glStencilFuncSeparate(GL.GL_FRONT,
                        convertTestFunction(state.getFrontStencilFunction()),
                        state.getFrontStencilReference(), state.getFrontStencilMask());
                gl.glStencilFuncSeparate(GL.GL_BACK,
                        convertTestFunction(state.getBackStencilFunction()),
                        state.getBackStencilReference(), state.getBackStencilMask());
            } else {
                gl.glDisable(GL.GL_STENCIL_TEST);
            }
        }
        applyLineWidth(state.getLineWidth());
    }

    private void changeBlendMode(RenderState.BlendMode blendMode) {
        if (blendMode != context.blendMode) {
            if (blendMode == RenderState.BlendMode.Off) {
                gl.glDisable(GL.GL_BLEND);
            } else if (context.blendMode == RenderState.BlendMode.Off) {
                gl.glEnable(GL.GL_BLEND);
            }

            context.blendMode = blendMode;
        }
    }

    private void blendEquationSeparate(RenderState.BlendEquation blendEquation, RenderState.BlendEquationAlpha blendEquationAlpha) {
        if (blendEquation != context.blendEquation || blendEquationAlpha != context.blendEquationAlpha) {
            int glBlendEquation = convertBlendEquation(blendEquation);
            int glBlendEquationAlpha = blendEquationAlpha == RenderState.BlendEquationAlpha.InheritColor
                    ? glBlendEquation
                    : convertBlendEquationAlpha(blendEquationAlpha);
            gl.glBlendEquationSeparate(glBlendEquation, glBlendEquationAlpha);
            context.blendEquation = blendEquation;
            context.blendEquationAlpha = blendEquationAlpha;
        }
    }

    private void blendFunc(RenderState.BlendFunc sfactor, RenderState.BlendFunc dfactor) {
        if (sfactor != context.sfactorRGB
                || dfactor != context.dfactorRGB
                || sfactor != context.sfactorAlpha
                || dfactor != context.dfactorAlpha) {

            gl.glBlendFunc(
                    convertBlendFunc(sfactor),
                    convertBlendFunc(dfactor));
            context.sfactorRGB = sfactor;
            context.dfactorRGB = dfactor;
            context.sfactorAlpha = sfactor;
            context.dfactorAlpha = dfactor;
        }
    }

    private void blendFuncSeparate(RenderState.BlendFunc sfactorRGB, RenderState.BlendFunc dfactorRGB,
            RenderState.BlendFunc sfactorAlpha, RenderState.BlendFunc dfactorAlpha) {
        if (sfactorRGB != context.sfactorRGB
                || dfactorRGB != context.dfactorRGB
                || sfactorAlpha != context.sfactorAlpha
                || dfactorAlpha != context.dfactorAlpha) {

            gl.glBlendFuncSeparate(
                    convertBlendFunc(sfactorRGB),
                    convertBlendFunc(dfactorRGB),
                    convertBlendFunc(sfactorAlpha),
                    convertBlendFunc(dfactorAlpha));
            context.sfactorRGB = sfactorRGB;
            context.dfactorRGB = dfactorRGB;
            context.sfactorAlpha = sfactorAlpha;
            context.dfactorAlpha = dfactorAlpha;
        }
    }

    private int convertBlendEquation(RenderState.BlendEquation blendEquation) {
        switch (blendEquation) {
            case Add:
                return GL2.GL_FUNC_ADD;
            case Subtract:
                return GL2.GL_FUNC_SUBTRACT;
            case ReverseSubtract:
                return GL2.GL_FUNC_REVERSE_SUBTRACT;
            case Min:
                return GL2.GL_MIN;
            case Max:
                return GL2.GL_MAX;
            default:
                throw new UnsupportedOperationException("Unrecognized blend operation: " + blendEquation);
        }
    }

    private int convertBlendEquationAlpha(RenderState.BlendEquationAlpha blendEquationAlpha) {
        //Note: InheritColor mode should already be handled, that is why it does not belong the switch case.
        switch (blendEquationAlpha) {
            case Add:
                return GL2.GL_FUNC_ADD;
            case Subtract:
                return GL2.GL_FUNC_SUBTRACT;
            case ReverseSubtract:
                return GL2.GL_FUNC_REVERSE_SUBTRACT;
            case Min:
                return GL2.GL_MIN;
            case Max:
                return GL2.GL_MAX;
            default:
                throw new UnsupportedOperationException("Unrecognized alpha blend operation: " + blendEquationAlpha);
        }
    }

    private int convertBlendFunc(BlendFunc blendFunc) {
        switch (blendFunc) {
            case Zero:
                return GL.GL_ZERO;
            case One:
                return GL.GL_ONE;
            case Src_Color:
                return GL.GL_SRC_COLOR;
            case One_Minus_Src_Color:
                return GL.GL_ONE_MINUS_SRC_COLOR;
            case Dst_Color:
                return GL.GL_DST_COLOR;
            case One_Minus_Dst_Color:
                return GL.GL_ONE_MINUS_DST_COLOR;
            case Src_Alpha:
                return GL.GL_SRC_ALPHA;
            case One_Minus_Src_Alpha:
                return GL.GL_ONE_MINUS_SRC_ALPHA;
            case Dst_Alpha:
                return GL.GL_DST_ALPHA;
            case One_Minus_Dst_Alpha:
                return GL.GL_ONE_MINUS_DST_ALPHA;
            case Src_Alpha_Saturate:
                return GL.GL_SRC_ALPHA_SATURATE;
            default:
                throw new UnsupportedOperationException("Unrecognized blend function operation: " + blendFunc);
         }
    }

    private int convertStencilOperation(StencilOperation stencilOp) {
        switch (stencilOp) {
            case Keep:
                return GL.GL_KEEP;
            case Zero:
                return GL.GL_ZERO;
            case Replace:
                return GL.GL_REPLACE;
            case Increment:
                return GL.GL_INCR;
            case IncrementWrap:
                return GL.GL_INCR_WRAP;
            case Decrement:
                return GL.GL_DECR;
            case DecrementWrap:
                return GL.GL_DECR_WRAP;
            case Invert:
                return GL.GL_INVERT;
            default:
                throw new UnsupportedOperationException("Unrecognized stencil operation: " + stencilOp);
        }
    }

    private int convertTestFunction(TestFunction testFunc) {
        switch (testFunc) {
            case Never:
                return GL.GL_NEVER;
            case Less:
                return GL.GL_LESS;
            case LessOrEqual:
                return GL.GL_LEQUAL;
            case Greater:
                return GL.GL_GREATER;
            case GreaterOrEqual:
                return GL.GL_GEQUAL;
            case Equal:
                return GL.GL_EQUAL;
            case NotEqual:
                return GL.GL_NOTEQUAL;
            case Always:
                return GL.GL_ALWAYS;
            default:
                throw new UnsupportedOperationException("Unrecognized test function: " + testFunc);
        }
    }

    /*********************************************************************\
     |* Camera and World transforms                                       *|
     \*********************************************************************/
    @Override
    public void RGISetViewPort(int x, int y, int w, int h) {
        if (x != vpX || vpY != y || vpW != w || vpH != h) {
            gl.glViewport(x, y, w, h);
            vpX = x;
            vpY = y;
            vpW = w;
            vpH = h;
        }
    }

    @Override
    public void RGISetClipRect(int x, int y, int width, int height) {
        if (!context.clipRectEnabled) {
            gl.glEnable(GL.GL_SCISSOR_TEST);
            context.clipRectEnabled = true;
        }
        if (clipX != x || clipY != y || clipW != width || clipH != height) {
            gl.glScissor(x, y, width, height);
            clipX = x;
            clipY = y;
            clipW = width;
            clipH = height;
        }
    }

    @Override
    public void RGIClearClipRect() {
        if (context.clipRectEnabled) {
            gl.glDisable(GL.GL_SCISSOR_TEST);
            context.clipRectEnabled = false;

            clipX = 0;
            clipY = 0;
            clipW = 0;
            clipH = 0;
        }
    }

    @Override
    public void RGIPostFrame() {
        drainRetiredResources();
        bindlessCache.endFrame();
        if (indirectStatistics != null) {
            indirectStatistics.endFrame();
            if (!statistics.isEnabled()) {
                indirectStatistics.close(false);
                indirectStatistics = null;
            }
        }
        objManager.deleteUnused(resourceOwner);
        gl.resetStats();
    }

    protected void bindProgram(Shader shader) {
        int shaderId = shader.getId();
        if (context.boundShaderProgram != shaderId) {
            gl.glUseProgram(shaderId);
            statistics.onShaderUse(shader, true);
            context.boundShader = shader;
            context.boundShaderProgram = shaderId;
        } else {
            statistics.onShaderUse(shader, false);
        }
    }

    /*=========*\
    |* Shaders *|
    \*=========*/

    /**
     * Update the location of the specified Uniform in the specified Shader.
     *
     * @param shader the Shader containing the Uniform (not null)
     * @param uniform the Uniform to update (not null)
     */
    protected void updateUniformLocation(Shader shader, Uniform uniform) {
        int loc = gl.glGetUniformLocation(shader.getId(), uniform.getName());
        if (loc < 0) {
            uniform.setLocation(-1);
            // uniform is not declared in shader
            if (logger.isLoggable(Level.FINE)) {
                logger.log(Level.FINE, "Uniform {0} is not declared in shader {1}.",
                        new Object[]{uniform.getName(), shader.getSources()});
            }
        } else {
            uniform.setLocation(loc);
        }
    }

    private boolean isValidNumber(float v) {
        return !Float.isNaN(v);
    }

    private boolean isValidNumber(FloatBuffer fb) {
        for(int i = 0; i < fb.limit(); i++) {
            if (!isValidNumber(fb.get(i))) return false;
        }
        return true;
    }
    
    private boolean isValidNumber(Vector2f v) {
        return isValidNumber(v.x) && isValidNumber(v.y);
    }

    private boolean isValidNumber(Vector3f v) {
        return isValidNumber(v.x) && isValidNumber(v.y) && isValidNumber(v.z);
    }

    private boolean isValidNumber(Quaternion q) {
        return isValidNumber(q.getX()) && isValidNumber(q.getY()) && isValidNumber(q.getZ()) && isValidNumber(q.getW());
    }

    private boolean isValidNumber(ColorRGBA c) {
        return isValidNumber(c.r) && isValidNumber(c.g) && isValidNumber(c.b) && isValidNumber(c.a);
    }

    private boolean isValidNumber(Vector4f c) {
        return isValidNumber(c.x) && isValidNumber(c.y) && isValidNumber(c.z) && isValidNumber(c.w);
    }

    protected void updateUniform(Shader shader, Uniform uniform) {
        int shaderId = shader.getId();

        assert uniform.getName() != null;
        assert shader.getId() > 0;

        bindProgram(shader);

        int loc = uniform.getLocation();
        if (loc == -1) {
            return;
        }

        if (loc == -2) {
            // get uniform location
            updateUniformLocation(shader, uniform);
            if (uniform.getLocation() == -1) {
                // not declared, ignore
                uniform.clearUpdateNeeded();
                return;
            }
            loc = uniform.getLocation();
        }

        if (uniform.getVarType() == null) {
            return; // value not set yet
        }
        statistics.onUniformSet();

        uniform.clearUpdateNeeded();
        if (uniform.hasTextureHandle()) {
            gl4.glUniformTextureHandle(loc, uniform.getTextureHandle());
            return;
        }
        FloatBuffer fb;
        IntBuffer ib;
        switch (uniform.getVarType()) {
            case Float:
                Float f = (Float) uniform.getValue();
                assert isValidNumber(f) : "Invalid float value " + f + " for " + uniform.getBinding();
                gl.glUniform1f(loc, f.floatValue());
                break;
            case Vector2:
                Vector2f v2 = (Vector2f) uniform.getValue();
                assert isValidNumber(v2) : "Invalid Vector2f value " + v2 + " for " + uniform.getBinding();
                gl.glUniform2f(loc, v2.getX(), v2.getY());
                break;
            case Vector3:
                Vector3f v3 = (Vector3f) uniform.getValue();
                assert isValidNumber(v3) : "Invalid Vector3f value " + v3 + " for " + uniform.getBinding();
                gl.glUniform3f(loc, v3.getX(), v3.getY(), v3.getZ());
                break;
            case Vector4:
                Object val = uniform.getValue();
                if (val instanceof ColorRGBA) {
                    ColorRGBA c = (ColorRGBA) val;
                    assert isValidNumber(c) : "Invalid ColorRGBA value " + c + " for " + uniform.getBinding();
                    gl.glUniform4f(loc, c.r, c.g, c.b, c.a);
                } else if (val instanceof Vector4f) {
                    Vector4f c = (Vector4f) val;
                    assert isValidNumber(c) : "Invalid Vector4f value " + c + " for " + uniform.getBinding();
                    gl.glUniform4f(loc, c.x, c.y, c.z, c.w);
                } else {
                    Quaternion c = (Quaternion) uniform.getValue();
                    assert isValidNumber(c) : "Invalid Quaternion value " + c + " for "
                            + uniform.getBinding();
                    gl.glUniform4f(loc, c.getX(), c.getY(), c.getZ(), c.getW());
                }
                break;
            case Boolean:
                Boolean b = (Boolean) uniform.getValue();
                gl.glUniform1i(loc, b.booleanValue() ? GL.GL_TRUE : GL.GL_FALSE);
                break;
            case Matrix3:
                fb = uniform.getMultiData();
                assert isValidNumber(fb) : "Invalid Matrix3f value " + uniform.getValue() + " for "
                        + uniform.getBinding();
                assert fb.remaining() == 9;
                gl.glUniformMatrix3(loc, false, fb);
                break;
            case Matrix4:
                fb = uniform.getMultiData();
                assert isValidNumber(fb) : "Invalid Matrix4f value " + uniform.getValue() + " for "
                        + uniform.getBinding();
                assert fb.remaining() == 16;
                gl.glUniformMatrix4(loc, false, fb);
                break;
            case IntArray:
                ib = (IntBuffer) uniform.getValue();
                gl.glUniform1(loc, ib);
                break;
            case FloatArray:
                fb = uniform.getMultiData();
                assert isValidNumber(fb) : "Invalid float array value "
                        + Arrays.asList((float[]) uniform.getValue()) + " for " + uniform.getBinding();
                gl.glUniform1(loc, fb);
                break;
            case Vector2Array:
                fb = uniform.getMultiData();
                assert isValidNumber(fb) : "Invalid Vector2f array value "
                        + Arrays.deepToString((Vector2f[]) uniform.getValue()) + " for "
                        + uniform.getBinding();
                gl.glUniform2(loc, fb);
                break;
            case Vector3Array:
                fb = uniform.getMultiData();
                assert isValidNumber(fb) : "Invalid Vector3f array value "
                        + Arrays.deepToString((Vector3f[]) uniform.getValue()) + " for "
                        + uniform.getBinding();
                gl.glUniform3(loc, fb);
                break;
            case Vector4Array:
                fb = uniform.getMultiData();
                assert isValidNumber(fb) : "Invalid Vector4f array value "
                        + Arrays.deepToString((Vector4f[]) uniform.getValue()) + " for "
                        + uniform.getBinding();
                gl.glUniform4(loc, fb);
                break;
            case Matrix4Array:
                fb = uniform.getMultiData();
                assert isValidNumber(fb) : "Invalid Matrix4f array value "
                        + Arrays.deepToString((Matrix4f[]) uniform.getValue()) + " for "
                        + uniform.getBinding();
                gl.glUniformMatrix4(loc, false, fb);
                break;
            case Matrix3Array:
                fb = uniform.getMultiData();
                assert isValidNumber(fb) : "Invalid packed Matrix3f array for " + uniform.getBinding();
                gl.glUniformMatrix3(loc, false, fb);
                break;
            case Int:
                Integer i = (Integer) uniform.getValue();
                gl.glUniform1i(loc, i.intValue());
                break;
            default:
                throw new UnsupportedOperationException(
                        "Unsupported uniform type: " + uniform.getVarType() + " for " + uniform.getBinding());
        }
    }

    /**
     * Updates the buffer block for the shader.
     *
     * @param shader the shader.
     * @param bufferBlock the storage block.
     */
    protected void updateShaderBufferBlock(final Shader shader, final ShaderBufferBlock bufferBlock) {

        assert bufferBlock.getName() != null;
        assert shader.getId() > 0;

        final BufferObject bufferObject = bufferBlock.getBufferObject();
        final BufferType bufferType = bufferBlock.getType();
        

        if (bufferObject.isUpdateNeeded()) {
            if (bufferType == BufferType.ShaderStorageBufferObject) {
                RGIUpdateShaderStorageBufferObjectData(bufferObject);
            } else {
                RGIUpdateUniformBufferObjectData(bufferObject);
            }
        }

        int usage = resolveUsageHint(bufferObject.getAccessHint(), bufferObject.getNatureHint());
        if (usage == -1) return; // cpu only

        bindProgram(shader);

        final int shaderId = shader.getId();

        int bindingPoint = bufferObject.getBinding();

        switch (bufferType) {
            case UniformBufferObject: {
                RGISetUniformBufferObject(bindingPoint, bufferObject); // rebind buffer if needed
                if (bufferBlock.isUpdateNeeded()) {
                    int blockIndex = bufferBlock.getLocation();
                    if (blockIndex < 0) {
                        blockIndex = getUniformBlockIndex(shaderId, bufferBlock.getName());
                        bufferBlock.setLocation(blockIndex);
                    }
                    if (bufferBlock.getLocation() != NativeObject.INVALID_ID) {
                        bindUniformBlock(shaderId, bufferBlock.getLocation(), bindingPoint);
                    } 
                }
                break;
            }
            case ShaderStorageBufferObject: {
                RGISetShaderStorageBufferObject(bindingPoint, bufferObject); // rebind buffer if needed
                if (bufferBlock.isUpdateNeeded() ) {
                    int blockIndex = bufferBlock.getLocation();
                    if (blockIndex < 0) {
                        blockIndex = getProgramResourceIndex(shaderId, GL4.GL_SHADER_STORAGE_BLOCK, bufferBlock.getName());
                        bufferBlock.setLocation(blockIndex);
                    }
                    if (bufferBlock.getLocation() != NativeObject.INVALID_ID) {
                        bindShaderStorageBlock(shaderId, bufferBlock.getLocation(), bindingPoint);
                    }
                }
                break;
            }
            default: {
                throw new IllegalArgumentException("Doesn't support binding of " + bufferType);
            }
        }

        bufferBlock.clearUpdateNeeded();
    }

    protected void updateShaderUniforms(Shader shader) {
        ListMap<String, Uniform> uniforms = shader.getUniformMap();
        for (int i = 0; i < uniforms.size(); i++) {
            Uniform uniform = uniforms.getValue(i);
            if (uniform.isUpdateNeeded()) {
                updateUniform(shader, uniform);
            }
        }
    }

    /**
     * Updates all shader's buffer blocks.
     *
     * @param shader the shader.
     */
    protected void updateShaderBufferBlocks(final Shader shader) {
        final ListMap<String, ShaderBufferBlock> bufferBlocks = shader.getBufferBlockMap();
        for (int i = 0; i < bufferBlocks.size(); i++) {
            updateShaderBufferBlock(shader, bufferBlocks.getValue(i));
        }
    }

    protected void resetUniformLocations(Shader shader) {
        ListMap<String, Uniform> uniforms = shader.getUniformMap();
        for (int i = 0; i < uniforms.size(); i++) {
            Uniform uniform = uniforms.getValue(i);
            uniform.reset(); // e.g check location again
        }
    }

    public int RGIConvertShaderType(ShaderType type) {
        switch (type) {
            case Compute:
                if (!caps.contains(Caps.OpenGL43)) {
                    throw new UnsupportedOperationException("Compute requires OpenGL 4.3");
                }
                return GL4.GL_COMPUTE_SHADER;
            case Fragment:
                return GL.GL_FRAGMENT_SHADER;
            case Vertex:
                return GL.GL_VERTEX_SHADER;
            case Geometry:
                return GL3.GL_GEOMETRY_SHADER;
            case TessellationControl:
                return GL4.GL_TESS_CONTROL_SHADER;
            case TessellationEvaluation:
                return GL4.GL_TESS_EVALUATION_SHADER;
            default:
                throw new UnsupportedOperationException("Unrecognized shader type.");
        }
    }

    public void RGIUpdateShaderSourceData(ShaderSource source) {
        int id = source.getId();
        if (id == -1) {
            // Create id
            id = gl.glCreateShader(RGIConvertShaderType(source.getType()));
            if (id <= 0) {
                throw new RendererException("Invalid ID received when trying to create shader.");
            }

            source.setId(id);
            if (debug && caps.contains(Caps.GLDebug)) {
                if(source.getName()!=null) glext.glObjectLabel(GLExt.GL_SHADER, id, source.getName());
            }
        } else {
            throw new RendererException("Cannot recompile shader source");
        }

        boolean gles3 = caps.contains(Caps.OpenGLES30);
        boolean gles2 = caps.contains(Caps.OpenGLES20);
        String language = source.getLanguage();

        if (!gles3 && gles2 && !language.equals("GLSL100")) { //avoid this check for gles3
            throw new RendererException("This shader cannot run in OpenGL ES 2. "
                    + "Only GLSL 1.00 shaders are supported.");
        }

        // Upload shader source.
        // Merge the defines and source code.
        stringBuf.setLength(0);
        int version = Integer.parseInt(language.substring(4));
        if (language.startsWith("GLSL")) {
            if (version > 100) {
                stringBuf.append("#version ");

                if (version >= 150 && version < 300 && gles3) {
                    // upgrade to 300, since it's the minimum version for GLES3.
                    version = 300;
                }

                stringBuf.append(version);
                
                if (version >= 150) {
                    if(gles3) {
                        stringBuf.append(" es");
                    }
                    else {
                        stringBuf.append(" core");
                    }
                }

                stringBuf.append("\n");
            } else {
                if (gles3) {
                    // request GLSL ES (3.00) when compiling under GLES3.
                    stringBuf.append("#version 300 es\n");
                } else if (gles2) {
                    // request GLSL ES (1.00) when compiling under GLES2.
                    stringBuf.append("#version 100\n");
                } else {
                    // version 100 does not exist in desktop GLSL.
                    // put version 110 in that case to enable strict checking
                    // (Only enabled for desktop GL)
                    stringBuf.append("#version 110\n");
                }
            }

        }
        
        if (linearizeSrgbImages) {
            stringBuf.append("#define SRGB 1\n");
        }
        stringBuf.append("#define ").append(source.getType().name().toUpperCase()).append("_SHADER 1\n");

        stringBuf.append(source.getDefines());
        stringBuf.append(source.getSource());


        intBuf1.clear();
        intBuf1.put(0, stringBuf.length());
        gl.glShaderSource(id, new String[]{ stringBuf.toString() }, intBuf1);
        gl.glCompileShader(id);

        gl.glGetShader(id, GL.GL_COMPILE_STATUS, intBuf1);

        boolean compiledOK = intBuf1.get(0) == GL.GL_TRUE;
        String infoLog = null;

        if (VALIDATE_SHADER || !compiledOK) {
            // even if compile succeeded, check
            // log for warnings
            gl.glGetShader(id, GL.GL_INFO_LOG_LENGTH, intBuf1);
            int length = intBuf1.get(0);
            if (length > 3) {
                // get infos
                infoLog = gl.glGetShaderInfoLog(id, length);
            }
        }

        if (compiledOK) {
            if (infoLog != null) {
                logger.log(Level.WARNING, "{0} compiled successfully, compiler warnings: \n{1}",
                        new Object[]{source.getName(), infoLog});
            } else if (logger.isLoggable(Level.FINE)) {
                logger.log(Level.FINE, "{0} compiled successfully.", source.getName());
            }
            source.clearUpdateNeeded();
        } else {
            logger.log(Level.WARNING, "Bad compile of:\n{0}",
                    new Object[]{ShaderDebug.formatShaderSource(stringBuf.toString())});
            if (infoLog != null) {
                throw new RendererException("compile error in: " + source + "\n" + infoLog);
            } else {
                throw new RendererException("compile error in: " + source + "\nerror: <not provided>");
            }
        }
    }

    public void RGIUpdateShaderData(Shader shader) {
        int id = shader.getId();
        boolean needRegister = false;
        if (id == -1) {
            // create program
            id = gl.glCreateProgram();
            if (id == 0) {
                throw new RendererException("Invalid ID (" + id + ") received when trying to create shader program.");
            }

            shader.setId(id);
            needRegister = true;
        }

        // If using GLSL 1.5, we bind the outputs for the user
        // For versions 3.3 and up, user should use layout qualifiers instead.
        boolean bindFragDataRequired = false;

        for (ShaderSource source : shader.getSources()) {
            if (source.isUpdateNeeded()) {
                RGIUpdateShaderSourceData(source);
            }
            if (source.getType() == ShaderType.Fragment
                    && source.getLanguage().equals("GLSL150")) {
                bindFragDataRequired = true;
            }
            gl.glAttachShader(id, source.getId());
        }

        if (bindFragDataRequired) {
            // Check if GLSL version is 1.5 for shader
            gl3.glBindFragDataLocation(id, 0, "outFragColor");
            // For MRT
            for (int i = 0; i < limits.get(Limits.FrameBufferMrtAttachments); i++) {
                gl3.glBindFragDataLocation(id, i, "outFragData[" + i + "]");
            }
        }

        // Link shaders to program
        gl.glLinkProgram(id);

        // Check link status
        gl.glGetProgram(id, GL.GL_LINK_STATUS, intBuf1);
        boolean linkOK = intBuf1.get(0) == GL.GL_TRUE;
        String infoLog = null;

        if (VALIDATE_SHADER || !linkOK) {
            gl.glGetProgram(id, GL.GL_INFO_LOG_LENGTH, intBuf1);
            int length = intBuf1.get(0);
            if (length > 3) {
                // get infos
                infoLog = gl.glGetProgramInfoLog(id, length);
            }
        }

        if (linkOK) {
            if (infoLog != null) {
                logger.log(Level.WARNING, "Shader linked successfully. Linker warnings: \n{0}", infoLog);
            } else {
                logger.fine("Shader linked successfully.");
            }
            shader.clearUpdateNeeded();
            if (needRegister) {
                // Register shader for clean up if it was created in this method.
                objManager.registerObject(shader);
                statistics.onNewShader();
            } else {
                // OpenGL spec: uniform locations may change after re-link
                resetUniformLocations(shader);
            }
        } else {
            if (infoLog != null) {
                throw new RendererException("Shader failed to link, shader:" + shader + "\n" + infoLog);
            } else {
                throw new RendererException("Shader failed to link, shader:" + shader + "\ninfo: <not provided>");
            }
        }
    }

    /** @deprecated Bind {@link RGIShaderBindings} with {@link #RGISetShaderBindings(RGIShaderBindings)} instead. */
    @Deprecated
    @Override
    public void RGISetShader(Shader shader) {
        if (shader == null) {
            throw new IllegalArgumentException("Shader cannot be null");
        } else {            
            if (shader.isUpdateNeeded()) {
                RGIUpdateShaderData(shader);
            }

            // NOTE: might want to check if any of the
            // sources need an update?

            assert shader.getId() > 0;

            updateShaderUniforms(shader);
            updateShaderBufferBlocks(shader);
            bindProgram(shader);
        }
    }

    @Override
    public void RGIDispatchCompute(int x, int y, int z) {
        if (!caps.contains(Caps.OpenGL43) || gl4 == null) {
            throw new UnsupportedOperationException("Compute requires OpenGL 4.3");
        }
        if (x < 1 || y < 1 || z < 1 || x > 65535 || y > 65535 || z > 65535) {
            throw new IllegalArgumentException("Compute group counts outside portable limits");
        }
        gl4.glDispatchCompute(x, y, z);
        gl4.glMemoryBarrier(GL4.GL_SHADER_STORAGE_BARRIER_BIT);
    }

    @Override
    public void RGIMemoryBarrier(int barriers) {
        if (barriers == 0) {
            return;
        }
        if (!caps.contains(Caps.OpenGL43) || gl4 == null) {
            throw new UnsupportedOperationException("Graph storage barriers require OpenGL 4.3");
        }
        gl4.glMemoryBarrier(barriers);
    }

    @Override
    public int RGIGetCurrentFrameBufferSamples() {
        return Math.max(1, getInteger(0x80A9)); // GL_SAMPLES
    }

    @Override
    public void RGIDeleteShaderSource(ShaderSource source) {
        if (source.getId() < 0) {
            logger.warning("Shader source is not uploaded to GPU, cannot delete.");
            return;
        }
        source.clearUpdateNeeded();
        gl.glDeleteShader(source.getId());
        source.resetObject();
    }

    @Override
    public void RGIDeleteShader(Shader shader) {
        if (shader.getId() == -1) {
            logger.warning("Shader is not uploaded to GPU, cannot delete.");
            return;
        }

        for (ShaderSource source : shader.getSources()) {
            if (source.getId() != -1) {
                gl.glDetachShader(shader.getId(), source.getId());
                RGIDeleteShaderSource(source);
            }
        }

        if (context.boundShaderProgram == shader.getId()) {
            // Deleting a current program alone merely flags it for deletion.
            gl.glUseProgram(0);
            context.boundShaderProgram = 0;
            context.boundShader = null;
        }
        gl.glDeleteProgram(shader.getId());
        statistics.onDeleteShader();
        objManager.unregisterObject(shader);
        shader.resetObject();
    }

    /*==============*\
    |* Framebuffers *|
    \*==============*/

    /**
     * Copy the source buffer to the destination buffer, including both color
     * and depth.
     *
     * @param src the source buffer (unaffected)
     * @param dst the destination buffer
     */
    public void RGICopyFrameBuffer(FrameBuffer src, FrameBuffer dst) {
        RGICopyFrameBuffer(src, dst, true, true);
    }

    @Override
    @Deprecated
    public void RGICopyFrameBuffer(FrameBuffer src, FrameBuffer dst, boolean copyDepth) {
        RGICopyFrameBuffer(src, dst, true, copyDepth);
    }

    /** Device-owner snapshot of the fallback used for nullable framebuffer hints. */
    boolean defaultFramebufferMipmaps() {
        checkExplicitThread();
        return generateMipmapsForFramebuffers;
    }

    /** Producer has already resolved its override; null names the physical output. */
    void setRecordedFrameBuffer(FrameBuffer target) {
        checkExplicitThread();
        FrameBuffer savedOverride = mainFbOverride;
        mainFbOverride = null;
        try {
            RGISetFrameBuffer(target);
        } finally {
            mainFbOverride = savedOverride;
        }
    }

    /**
     * Recorded legacy blit with frozen rectangles and resolved endpoints. Null
     * means the physical default FBO, not the current mainFbOverride. This does
     * not perform a logical target switch, generate mips, or alter the viewport.
     * The caller has already restored the recorded scissor and retained both
     * target/storage versions. Native bindings and sRGB state are restored even
     * after a failed copy; a failed batch must not be replayed.
     */
    void copyFrameBufferRegions(FrameBuffer src, FrameBuffer dst,
            int sx0, int sy0, int sx1, int sy1, int dx0, int dy0, int dx1, int dy1, int mask) {
        checkExplicitThread();
        if (!caps.contains(Caps.FrameBufferBlit)) {
            throw new UnsupportedOperationException("Framebuffer blitting is unavailable");
        }
        if ((mask & ~(COLOR_ATTACHMENT | DEPTH_ATTACHMENT)) != 0) {
            throw new IllegalArgumentException("Copy supports color and depth attachments");
        }
        final int previousFramebuffer = context.boundFBO;
        final FrameBuffer previousTarget = context.boundFB;
        if (previousFramebuffer < 0) {
            throw new IllegalStateException("Bind a known target before recorded framebuffer copying");
        }
        Throwable failure = null;
        try {
            if (src != null && isFrameBufferUpdateNeeded(src)) {
                RGIUpdateFrameBuffer(src);
            }
            if (dst != null && isFrameBufferUpdateNeeded(dst)) {
                RGIUpdateFrameBuffer(dst);
            }
            glfbo.glBindFramebufferEXT(GLFbo.GL_READ_FRAMEBUFFER_EXT, src == null ? defaultFBO : src.getId());
            glfbo.glBindFramebufferEXT(GLFbo.GL_DRAW_FRAMEBUFFER_EXT, dst == null ? defaultFBO : dst.getId());
            toggleFramebufferSrgb(dst);
            int nativeMask = 0;
            if ((mask & COLOR_ATTACHMENT) != 0) {
                nativeMask |= GL.GL_COLOR_BUFFER_BIT;
            }
            if ((mask & DEPTH_ATTACHMENT) != 0) {
                nativeMask |= GL.GL_DEPTH_BUFFER_BIT;
            }
            glfbo.glBlitFramebufferEXT(sx0, sy0, sx1, sy1, dx0, dy0, dx1, dy1, nativeMask, GL.GL_NEAREST);
        } catch (RuntimeException | Error problem) {
            failure = problem;
            throw problem;
        } finally {
            try {
                glfbo.glBindFramebufferEXT(GLFbo.GL_FRAMEBUFFER_EXT, previousFramebuffer);
                context.boundFBO = previousFramebuffer;
                context.boundFB = previousTarget;
                toggleFramebufferSrgb(previousTarget);
            } catch (RuntimeException | Error cleanup) {
                if (failure == null) {
                    throw cleanup;
                } else if (failure != cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
        }
    }

    @Override
    public void RGICopyFrameBuffer(FrameBuffer src, FrameBuffer dst, boolean copyColor,boolean copyDepth) {
        if (caps.contains(Caps.FrameBufferBlit)) {
            int srcX0 = 0;
            int srcY0 = 0;
            int srcX1;
            int srcY1;

            int dstX0 = 0;
            int dstY0 = 0;
            int dstX1;
            int dstY1;

            final int previousFramebuffer = context.boundFBO;
            FrameBuffer prevFB = context.boundFB;

            if (mainFbOverride != null) {
                if (src == null) {
                    src = mainFbOverride;
                }
                if (dst == null) {
                    dst = mainFbOverride;
                }
            }

            if (src != null && isFrameBufferUpdateNeeded(src)) {
                RGIUpdateFrameBuffer(src);
            }

            if (dst != null && isFrameBufferUpdateNeeded(dst)) {
                RGIUpdateFrameBuffer(dst);
            }

            if (src == null) {
                glfbo.glBindFramebufferEXT(GLFbo.GL_READ_FRAMEBUFFER_EXT, defaultFBO);
                srcX0 = vpX;
                srcY0 = vpY;
                srcX1 = vpX + vpW;
                srcY1 = vpY + vpH;
            } else {
                glfbo.glBindFramebufferEXT(GLFbo.GL_READ_FRAMEBUFFER_EXT, src.getId());
                srcX1 = src.getWidth();
                srcY1 = src.getHeight();
            }
            if (dst == null) {
                glfbo.glBindFramebufferEXT(GLFbo.GL_DRAW_FRAMEBUFFER_EXT, defaultFBO);
                dstX0 = vpX;
                dstY0 = vpY;
                dstX1 = vpX + vpW;
                dstY1 = vpY + vpH;
            } else {
                glfbo.glBindFramebufferEXT(GLFbo.GL_DRAW_FRAMEBUFFER_EXT, dst.getId());
                dstX1 = dst.getWidth();
                dstY1 = dst.getHeight();
            }

            toggleFramebufferSrgb(dst);

            int mask = 0;

            if(copyColor){
                mask|=GL.GL_COLOR_BUFFER_BIT;
            }

            if (copyDepth) {
                mask |= GL.GL_DEPTH_BUFFER_BIT;
            }

            glfbo.glBlitFramebufferEXT(srcX0, srcY0, srcX1, srcY1,
                    dstX0, dstY0, dstX1, dstY1, mask,
                    GL.GL_NEAREST);


            glfbo.glBindFramebufferEXT(GLFbo.GL_FRAMEBUFFER_EXT, previousFramebuffer);
            context.boundFBO = previousFramebuffer;
            context.boundFB = prevFB;
            toggleFramebufferSrgb(prevFB);
        } else {
            throw new RendererException("Framebuffer blitting not supported by the video hardware");
        }
    }

    private void checkFrameBufferError() {
        int status = glfbo.glCheckFramebufferStatusEXT(GLFbo.GL_FRAMEBUFFER_EXT);
        switch (status) {
            case GLFbo.GL_FRAMEBUFFER_COMPLETE_EXT:
                break;
            case GLFbo.GL_FRAMEBUFFER_UNSUPPORTED_EXT:
                //Choose different formats
                throw new IllegalStateException("Framebuffer object format is "
                        + "unsupported by the video hardware.");
            case GLFbo.GL_FRAMEBUFFER_INCOMPLETE_ATTACHMENT_EXT:
                throw new IllegalStateException("Framebuffer has erroneous attachment.");
            case GLFbo.GL_FRAMEBUFFER_INCOMPLETE_MISSING_ATTACHMENT_EXT:
                throw new IllegalStateException("Framebuffer doesn't have any renderbuffers attached.");
            case GLFbo.GL_FRAMEBUFFER_INCOMPLETE_DIMENSIONS_EXT:
                throw new IllegalStateException("Framebuffer attachments must have same dimensions.");
            case GLFbo.GL_FRAMEBUFFER_INCOMPLETE_FORMATS_EXT:
                throw new IllegalStateException("Framebuffer attachments must have same formats.");
            case GLFbo.GL_FRAMEBUFFER_INCOMPLETE_DRAW_BUFFER_EXT:
                throw new IllegalStateException("Incomplete draw buffer.");
            case GLFbo.GL_FRAMEBUFFER_INCOMPLETE_READ_BUFFER_EXT:
                throw new IllegalStateException("Incomplete read buffer.");
            case GLFbo.GL_FRAMEBUFFER_INCOMPLETE_MULTISAMPLE_EXT:
                throw new IllegalStateException("Incomplete multisample buffer.");
            default:
                //Programming error; will fail on all hardware
                throw new IllegalStateException("Some video driver error "
                        + "or programming error occurred. "
                        + "Framebuffer object status is invalid. ");
        }
    }

    private void updateRenderBuffer(FrameBuffer fb, RenderBuffer rb, FrameBufferState state) {
        int id = rb.getId();
        // Track before allocating so failures still leave a cleanup path.
        RenderBufferState buffer = state.getRenderBuffer(rb);
        if (id == -1) {
            glfbo.glGenRenderbuffersEXT(intBuf1);
            id = intBuf1.get(0);
            rb.setId(id);
            buffer.internalFormat = 0;
        }

        if (context.boundRB != id) {
            glfbo.glBindRenderbufferEXT(GLFbo.GL_RENDERBUFFER_EXT, id);
            context.boundRB = id;
        }

        int rbSize = limits.get(Limits.RenderBufferSize);
        if (fb.getWidth() > rbSize || fb.getHeight() > rbSize) {
            throw new RendererException("Resolution " + fb.getWidth()
                    + ":" + fb.getHeight() + " is not supported.");
        }

        GLImageFormat glFmt = texUtil.getImageFormatWithError(rb.getFormat(), fb.isSrgb());
        if (buffer.internalFormat == glFmt.internalFormat) {
            // Reattaching an unchanged buffer must not discard its contents.
            return;
        }

        if (fb.getSamples() > 1 && caps.contains(Caps.FrameBufferMultisample)) {
            int samples = fb.getSamples();
            int maxSamples = limits.get(Limits.FrameBufferSamples);
            if (maxSamples < samples) {
                samples = maxSamples;
            }
            glfbo.glRenderbufferStorageMultisampleEXT(GLFbo.GL_RENDERBUFFER_EXT,
                    samples,
                    glFmt.internalFormat,
                    fb.getWidth(),
                    fb.getHeight());
        } else {
            glfbo.glRenderbufferStorageEXT(GLFbo.GL_RENDERBUFFER_EXT,
                    glFmt.internalFormat,
                    fb.getWidth(),
                    fb.getHeight());
        }
        buffer.internalFormat = glFmt.internalFormat;
    }

    private int convertAttachmentSlot(int attachmentSlot) {
        // can also add support for stencil here
        if (attachmentSlot == FrameBuffer.SLOT_DEPTH) {
            return GLFbo.GL_DEPTH_ATTACHMENT_EXT;
        } else if (attachmentSlot == FrameBuffer.SLOT_DEPTH_STENCIL) {
            // NOTE: Using depth stencil format requires GL3, this is already
            // checked via render caps.
            return GL3.GL_DEPTH_STENCIL_ATTACHMENT;
        } else if (attachmentSlot < 0 || attachmentSlot >= 16) {
            throw new UnsupportedOperationException("Invalid FBO attachment slot: " + attachmentSlot);
        }

        return GLFbo.GL_COLOR_ATTACHMENT0_EXT + attachmentSlot;
    }

    /**
     * Updates this texture attachment without changing the viewport, sRGB write
     * state or read/draw selection, or generating framebuffer mipmaps. See
     * {@link #RGIUpdateFrameBufferAttachment(FrameBuffer, RenderBuffer)}.
     *
     * @param fb the framebuffer (not null)
     * @param rb one of its current texture targets (not null)
     * @throws IllegalArgumentException if the target is not a texture target of {@code fb}
     */
    public void RGIUpdateRenderTexture(FrameBuffer fb, RenderBuffer rb) {
        if (rb == null || rb.getTexture() == null) {
            throw new IllegalArgumentException("A texture target is required.");
        }
        RGIUpdateFrameBufferAttachment(fb, rb);
    }

    private void updateRenderTextureInternal(FrameBuffer fb, RenderBuffer rb) {
        Texture tex = rb.getTexture();
        bindlessCache.renderTarget(tex.getImage());
        Image image = tex.getImage();
        if (image.isUpdateNeeded()) {
            // Check NPOT requirements
            checkNonPowerOfTwo(tex);

            RGIUpdateTexImageData(image, tex.getType(), 0, false, false);

            // NOTE: For depth textures, sets nearest/no-mips mode
            // Required to fix "framebuffer unsupported"
            // for old NVIDIA drivers!
            setupTextureParams(0, tex);
        }

        if (rb.getLayer() < 0){
            glfbo.glFramebufferTexture2DEXT(GLFbo.GL_FRAMEBUFFER_EXT,
                    convertAttachmentSlot(rb.getSlot()),
                    convertTextureType(tex.getType(), image.getMultiSamples(), rb.getFace()),
                    image.getId(),
                    rb.getLevel());
        } else {
            glfbo.glFramebufferTextureLayerEXT(GLFbo.GL_FRAMEBUFFER_EXT,
                    convertAttachmentSlot(rb.getSlot()),
                    image.getId(),
                    rb.getLevel(),
                    rb.getLayer());
        }
    }

    /**
     * Updates one attachment and its native-resource/mipmap bookkeeping. Creates
     * and temporarily binds {@code fb} if necessary, restoring the previous
     * framebuffer binding on return (also on failure). Does not change the
     * viewport, sRGB write state or read/draw selection, or generate framebuffer mipmaps.
     * <p>
     * This low-level operation permits temporarily incomplete framebuffers while
     * attachments are updated in stages. Removed targets are detached and their
     * owned renderbuffers released, but other target changes remain pending.
     * Use {@link #RGIUpdateFrameBuffer(FrameBuffer)} or {@link #RGISetFrameBuffer(FrameBuffer)}
     * to apply all pending changes and check framebuffer completeness.
     * <p>
     * Unlike {@code setFrameBuffer}, this method does not start a new rendering
     * pass; custom viewport and mip level rendering can continue unchanged.
     * Select {@code fb} explicitly with {@code setFrameBuffer} before rendering
     * into it if it was not already current.
     *
     * @param fb the framebuffer (not null)
     * @param rb one of its current targets (not null)
     * @throws IllegalArgumentException if the target is not attached to {@code fb}
     */
    public void RGIUpdateFrameBufferAttachment(FrameBuffer fb, RenderBuffer rb) {
        if (fb == null || rb == null || !isFrameBufferTarget(fb, rb)) {
            throw new IllegalArgumentException("The target must belong to this framebuffer.");
        }
        if (!caps.contains(Caps.FrameBuffer)) {
            throw new RendererException("Framebuffer objects are not supported by the video hardware");
        }
        int previousFbo = context.boundFBO;
        FrameBuffer previousFb = context.boundFB;
        try {
            FrameBufferState state = prepareFrameBuffer(fb);
            final boolean wasDirty = state.attachmentsDirty;
            // Failures must leave recovery pending. Success must not clear other
            // invalid attachments or make a clean FBO restart its rendering pass.
            state.attachmentsDirty = true;
            if (fb.isUpdateNeeded()) {
                removeUnusedFrameBufferAttachments(fb, state);
            }
            RGIUpdateFrameBufferAttachment(fb, rb, state);
            state.attachmentsDirty = wasDirty;
        } finally {
            if (context.boundFBO != previousFbo) {
                glfbo.glBindFramebufferEXT(GLFbo.GL_FRAMEBUFFER_EXT, previousFbo);
                context.boundFBO = previousFbo;
                context.boundFB = previousFb;
            }
        }
    }

    private void RGIUpdateFrameBufferAttachment(FrameBuffer fb, RenderBuffer rb, FrameBufferState state) {
        Image.Format format = rb.getFormat();
        boolean depthTarget = rb.getSlot() == FrameBuffer.SLOT_DEPTH
                || rb.getSlot() == FrameBuffer.SLOT_DEPTH_STENCIL;
        boolean srgb = !depthTarget && fb.isSrgb();
        GLImageFormat glFormat = texUtil.getImageFormatWithError(format, srgb);
        if (!depthTarget && !glFormat.colorRenderable) {
            throw new RendererException("Framebuffer format " + format
                    + " is not color-renderable and cannot be used as a color attachment.");
        } else if (depthTarget && !glFormat.depthRenderable) {
            throw new RendererException("Framebuffer format " + format
                    + " is not depth-renderable and cannot be used as a depth attachment.");
        }

        if (rb.getTexture() == null) {
            updateRenderBuffer(fb, rb, state);
            // A surviving renderbuffer may have moved to a different color slot.
            glfbo.glFramebufferRenderbufferEXT(GLFbo.GL_FRAMEBUFFER_EXT,
                    convertAttachmentSlot(rb.getSlot()),
                    GLFbo.GL_RENDERBUFFER_EXT,
                    rb.getId());
        } else {
            updateRenderTextureInternal(fb, rb);
        }
        state.attachmentSlots |= attachmentSlotMask(rb.getSlot());
        state.setTextureAttachment(rb.getSlot(), rb.getTexture());
    }

    private void bindFrameBuffer(FrameBuffer fb) {
        if (fb == null) {
            if (context.boundFBO != defaultFBO) {
                glfbo.glBindFramebufferEXT(GLFbo.GL_FRAMEBUFFER_EXT, defaultFBO);
                statistics.onFrameBufferUse(null, true);
                context.boundFBO = defaultFBO;
                context.boundFB = null;
            }
        } else {
            assert fb.getId() != -1 && fb.getId() != 0;
            if (context.boundFBO != fb.getId()) {
                glfbo.glBindFramebufferEXT(GLFbo.GL_FRAMEBUFFER_EXT, fb.getId());
                context.boundFBO = fb.getId();
                context.boundFB = fb;
                statistics.onFrameBufferUse(fb, true);
            } else {
                statistics.onFrameBufferUse(fb, false);
            }
        }
    }

    private void toggleFramebufferSrgb(FrameBuffer fb) {
        boolean isSrgb = fb == null ? mainFrameBufferSrgb : fb.isSrgb();

        if (isSrgb != context.srgbWriteEnabled) {
            if (caps.contains(Caps.SrgbWriteControl) && caps.contains(Caps.Srgb)) {
                if (isSrgb) {
                    gl.glEnable(GLExt.GL_FRAMEBUFFER_SRGB_EXT);
                } else {
                    gl.glDisable(GLExt.GL_FRAMEBUFFER_SRGB_EXT);
                }
            }
            context.srgbWriteEnabled = isSrgb;
        }
    }

    private FrameBufferState prepareFrameBuffer(FrameBuffer fb) {
        if (!caps.contains(Caps.FrameBuffer)) {
            throw new RendererException("Framebuffer objects are not supported by the video hardware");
        }
        if (fb.getNumColorTargets() == 0 && fb.getDepthTarget() == null) {
            throw new IllegalArgumentException("The framebuffer: " + fb
                    + "\nDoesn't have any color/depth buffers");
        }

        int id = fb.getId();
        if (id == -1) {
            glfbo.glGenFramebuffersEXT(intBuf1);
            id = intBuf1.get(0);
            fb.setId(id);
            frameBufferStates.put(id, new FrameBufferState());
            objManager.registerObject(fb);
            statistics.onNewFrameBuffer();
        }

        bindFrameBuffer(fb);
        return frameBufferStates.get(id);
    }

    private void removeUnusedFrameBufferAttachments(FrameBuffer fb, FrameBufferState state) {
        int slots = 0;
        if (fb.getDepthTarget() != null) {
            slots |= attachmentSlotMask(fb.getDepthTarget().getSlot());
        }
        for (int i = 0; i < fb.getNumColorTargets(); i++) {
            slots |= attachmentSlotMask(fb.getColorTarget(i).getSlot());
        }
        int removedSlots = state.attachmentSlots & ~slots;
        while (removedSlots != 0) {
            int index = Integer.numberOfTrailingZeros(removedSlots);
            int slot = index == 16 ? FrameBuffer.SLOT_DEPTH
                    : index == 17 ? FrameBuffer.SLOT_DEPTH_STENCIL : index;
            glfbo.glFramebufferRenderbufferEXT(GLFbo.GL_FRAMEBUFFER_EXT,
                    convertAttachmentSlot(slot), GLFbo.GL_RENDERBUFFER_EXT, 0);
            state.attachmentSlots &= ~(1 << index);
            state.setTextureAttachment(slot, null);
            removedSlots &= removedSlots - 1;
        }
        for (int i = state.renderBuffers.size() - 1; i >= 0; i--) {
            RenderBuffer rb = state.renderBuffers.get(i).target;
            if (!isFrameBufferTarget(fb, rb)) {
                deleteRenderBuffer(rb);
                state.renderBuffers.remove(i);
            }
        }
    }

    public void RGIUpdateFrameBuffer(FrameBuffer fb) {
        FrameBufferState state = prepareFrameBuffer(fb);
        state.attachmentsDirty = true;
        removeUnusedFrameBufferAttachments(fb, state);
        // Successful attachments update their own snapshot. Preserve untouched
        // slots if a later upload/attachment fails part-way through this update.
        FrameBuffer.RenderBuffer depthBuf = fb.getDepthTarget();
        if (depthBuf != null) {
            RGIUpdateFrameBufferAttachment(fb, depthBuf, state);
        }

        for (int i = 0; i < fb.getNumColorTargets(); i++) {
            FrameBuffer.RenderBuffer colorBuf = fb.getColorTarget(i);
            RGIUpdateFrameBufferAttachment(fb, colorBuf, state);
        }

        RGISetReadDrawBuffers(fb);
        checkFrameBufferError();

        // Keep renderer-side invalidation pending through upload/attachment or
        // completeness failures. The Java target list may never have changed.
        state.attachmentsDirty = false;
        fb.clearUpdateNeeded();
    }

    private boolean isFrameBufferUpdateNeeded(FrameBuffer fb) {
        if (fb.isUpdateNeeded()) {
            return true;
        }
        FrameBufferState state = frameBufferStates.get(fb.getId());
        return state != null && state.attachmentsDirty;
    }

    private static int attachmentSlotMask(int slot) {
        if (slot == FrameBuffer.SLOT_DEPTH) {
            return 1 << 16;
        } else if (slot == FrameBuffer.SLOT_DEPTH_STENCIL) {
            return 1 << 17;
        } else if (slot < 0 || slot >= 16) {
            throw new UnsupportedOperationException("Invalid FBO attachment slot: " + slot);
        }
        return 1 << slot;
    }

    private static boolean isFrameBufferTarget(FrameBuffer fb, RenderBuffer rb) {
        if (fb.getDepthTarget() == rb) {
            return true;
        }
        int slot = rb.getSlot();
        return slot >= 0 && slot < fb.getNumColorTargets() && fb.getColorTarget(slot) == rb;
    }

    public Vector2f[] RGIGetFrameBufferSamplePositions(FrameBuffer fb) {
        if (fb.getSamples() <= 1) {
            throw new IllegalArgumentException("Framebuffer must be multisampled");
        }
        if (!caps.contains(Caps.TextureMultisample)) {
            throw new RendererException("Multisampled textures are not supported");
        }

        RGISetFrameBuffer(fb);

        Vector2f[] samplePositions = new Vector2f[fb.getSamples()];
        FloatBuffer samplePos = BufferUtils.createFloatBuffer(2);
        for (int i = 0; i < samplePositions.length; i++) {
            glext.glGetMultisample(GLExt.GL_SAMPLE_POSITION, i, samplePos);
            samplePos.clear();
            samplePositions[i] = new Vector2f(samplePos.get(0) - 0.5f,
                    samplePos.get(1) - 0.5f);
        }
        return samplePositions;
    }

    @Override
    public void RGISetMainFrameBufferOverride(FrameBuffer fb) {
        if (fb != null && !caps.contains(Caps.FrameBuffer)) {
            throw new RendererException("Framebuffer objects are not supported by the video hardware");
        }
        mainFbOverride = null;
        if (context.boundFB == null && context.boundFBO == defaultFBO) {
            // Main FB is now set to fb, make sure its bound
            RGISetFrameBuffer(fb);
        }
        mainFbOverride = fb;
    }


    @Override
    public FrameBuffer RGIGetCurrentFrameBuffer() {
        // The presentation override is applied by setFrameBuffer(null).
        // Offscreen captures may currently bind a different target; returning
        // the override here sends nested shadow-pass restoration to the SDK
        // display instead of back to the probe capture framebuffer.
        return context.boundFB;
    }

    public void RGISetReadDrawBuffers(FrameBuffer fb) {
        if (gl2 == null) {
            return;
        }

        final int NONE    = -2;
        final int INITIAL = -1;
        final int MRT_OFF = 100;

        if (fb != null) {
          
            if (fb.getNumColorTargets() == 0) {
                // make sure to select NONE as draw buf
                // no color buffer attached.                
                gl2.glDrawBuffer(GL.GL_NONE);             
                gl2.glReadBuffer(GL.GL_NONE);                 
            } else {
                if (fb.getNumColorTargets() > limits.get(Limits.FrameBufferAttachments)) {
                    throw new RendererException("Framebuffer has more color "
                            + "attachments than are supported"
                            + " by the video hardware!");
                }
                if (fb.isMultiTarget()) {
                    if (!caps.contains(Caps.FrameBufferMRT)) {
                        throw new RendererException("Multiple render targets "
                                + " are not supported by the video hardware");
                    }
                    if (fb.getNumColorTargets() > limits.get(Limits.FrameBufferMrtAttachments)) {
                        throw new RendererException("Framebuffer has more"
                                + " multi targets than are supported"
                                + " by the video hardware!");
                    }

                    intBuf16.clear();
                    for (int i = 0; i < fb.getNumColorTargets(); i++) {
                        intBuf16.put(GLFbo.GL_COLOR_ATTACHMENT0_EXT + i);
                    }

                    intBuf16.flip();
                    glext.glDrawBuffers(intBuf16);
                } else {
                    RenderBuffer rb = fb.getColorTarget(fb.getTargetIndex());
                    // select this draw buffer
                    gl2.glDrawBuffer(GLFbo.GL_COLOR_ATTACHMENT0_EXT + rb.getSlot());
                    // select this read buffer
                    gl2.glReadBuffer(GLFbo.GL_COLOR_ATTACHMENT0_EXT + rb.getSlot());
                }
            }
        }

    }

    @Override
    public void RGISetFrameBuffer(FrameBuffer fb) {
        if (fb == null && mainFbOverride != null) {
            fb = mainFbOverride;
        }

        boolean updateNeeded = fb != null && isFrameBufferUpdateNeeded(fb);
        if (context.boundFB == fb
                && context.boundFBO == (fb == null ? defaultFBO : fb.getId())) {
            if (!updateNeeded) {
                toggleFramebufferSrgb(fb);
                return;
            }
        }

        if (!caps.contains(Caps.FrameBuffer)) {
            if (fb != null) {
                throw new RendererException("Framebuffer objects are not supported"
                        + " by the video hardware");
            }
            // The window-system framebuffer is the only possible destination.
            // Restore the cache after invalidation without an unsupported GL call.
            context.boundFBO = 0;
            context.boundFB = null;
            toggleFramebufferSrgb(null);
            return;
        }

        // generate mipmaps for last FB if needed
        FrameBuffer boundFB = context.boundFB;
        if (boundFB != null && (boundFB.getMipMapsGenerationHint() != null
                ? boundFB.getMipMapsGenerationHint()
                : generateMipmapsForFramebuffers)) {
            // Use the native attachment snapshot: the Java targets may already
            // have been replaced with textures that have not been allocated yet.
            FrameBufferState state = frameBufferStates.get(boundFB.getId());
            int textureSlots = state == null ? 0 : state.colorTextureSlots;
            while (textureSlots != 0) {
                int slot = Integer.numberOfTrailingZeros(textureSlots);
                textureSlots &= textureSlots - 1;
                ColorAttachmentState attachment = state.colorTextures[slot];
                Texture tex = attachment.texture;
                Image image = attachment.image;
                if (image.getId() <= 0 || image.getId() != attachment.imageId) {
                    state.setTextureAttachment(slot, null);
                    continue;
                }
                if (tex.getMinFilter().usesMipMapLevels()
                        && isMipmapGenerationSupported(image.getFormat(),
                                linearizeSrgbImages && boundFB.isSrgb()
                                        ? ColorSpace.sRGB : ColorSpace.Linear)) {
                    if (image.getMultiSamples() > 1) {
                        throw new RendererException("Multisample textures do not support mipmaps");
                    }
                    // The attachment already contains the rendered image. Going through
                    // setTexture here could upload its CPU data or redefine null-data storage.
                    int textureType = convertTextureType(tex.getType(), image.getMultiSamples(), -1);
                    bindTextureAndUnit(textureType, image, 0);
                    if (!image.hasMipmaps()
                            && (caps.contains(Caps.OpenGL20) || caps.contains(Caps.OpenGLES30))) {
                        // A base-level-only upload may have clamped GL_TEXTURE_MAX_LEVEL to 0.
                        // If a mipmapped filter was selected later, reopen the full range before
                        // generation; otherwise glGenerateMipmap would generate no lower levels.
                        gl.glTexParameteri(textureType, GL2.GL_TEXTURE_MAX_LEVEL,
                                generatedMipMaxLevel(image.getWidth(), image.getHeight(), image.getDepth()));
                    }
                    glfbo.glGenerateMipmapEXT(textureType);
                    image.setMipmapsGenerated(true);
                } else if (tex != null && tex.getMinFilter().usesMipMapLevels()) {
                    logger.warning("Cannot generate mipmaps for framebuffer texture: " + tex
                            + " with image format: " + image.getFormat());
                }
            }
        }

        if (fb == null) {
            bindFrameBuffer(null);
        } else {
            if (updateNeeded) {
                RGIUpdateFrameBuffer(fb);
            } else {
                bindFrameBuffer(fb);
            }

            // update viewport to reflect framebuffer's resolution
            RGISetViewPort(0, 0, fb.getWidth(), fb.getHeight());

            assert fb.getId() > 0;
            assert context.boundFBO == fb.getId();

            context.boundFB = fb;
            if (debug && caps.contains(Caps.GLDebug)) {
                if (fb.getName() != null) glext.glObjectLabel(GL3.GL_FRAMEBUFFER, fb.getId(), fb.getName());
            }
        }
        toggleFramebufferSrgb(fb);
    }

    @Override
    public void RGIReadFrameBuffer(FrameBuffer fb, ByteBuffer byteBuf) {
        readFrameBufferWithGLFormat(fb, byteBuf, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE);
    }

    private void readFrameBufferWithGLFormat(FrameBuffer fb, ByteBuffer byteBuf, int glFormat, int dataType) {
        if (fb != null) {
            RenderBuffer rb = fb.getColorTarget();
            if (rb == null) {
                throw new IllegalArgumentException("Specified framebuffer"
                        + " does not have a colorbuffer");
            }

            RGISetFrameBuffer(fb);
         

        } else {
            RGISetFrameBuffer(null);
        }

        gl.glReadPixels(vpX, vpY, vpW, vpH, glFormat, dataType, byteBuf);
    }

    @Override
    public void RGIReadFrameBufferWithFormat(FrameBuffer fb, ByteBuffer byteBuf, Image.Format format) {
        GLImageFormat glFormat = texUtil.getImageFormatWithError(format, false);
        readFrameBufferWithGLFormat(fb, byteBuf, glFormat.format, glFormat.dataType);
    }

    /** Frozen target/viewport read; null is physical output, never the main override. */
    void readRecordedFrameBuffer(FrameBuffer target, ByteBuffer destination, Image.Format format,
            int x, int y, int width, int height) {
        checkExplicitThread();
        if (target != null && target.getColorTarget() == null) {
            throw new IllegalArgumentException("Specified framebuffer does not have a colorbuffer");
        }
        GLImageFormat nativeFormat = texUtil.getImageFormatWithError(format, false);
        setRecordedFrameBuffer(target);
        RGISetViewPort(x, y, width, height);
        gl.glReadPixels(x, y, width, height, nativeFormat.format, nativeFormat.dataType, destination);
    }

    private void deleteRenderBuffer(RenderBuffer rb) {
        int id = rb.getId();
        if (id == -1 || rb.getTexture() != null) {
            return;
        }
        intBuf1.put(0, id);
        glfbo.glDeleteRenderbuffersEXT(intBuf1);
        if (context.boundRB == id) {
            context.boundRB = 0;
        }
        rb.resetObject();
    }

    @Override
    public void RGIDeleteFrameBuffer(FrameBuffer fb) {
        if (fb.getId() != -1) {
            if (context.boundFBO == fb.getId()) {
                bindFrameBuffer(null);
                toggleFramebufferSrgb(null);
            }

            FrameBufferState state = frameBufferStates.remove(fb.getId());
            if (state != null) {
                for (int i = 0; i < state.renderBuffers.size(); i++) {
                    deleteRenderBuffer(state.renderBuffers.get(i).target);
                }
            }

            intBuf1.put(0, fb.getId());
            glfbo.glDeleteFramebuffersEXT(intBuf1);
            objManager.unregisterObject(fb);
            fb.resetObject();

            statistics.onDeleteFrameBuffer();
        }
    }

    /*********************************************************************\
     |* Textures                                                          *|
     \*********************************************************************/
    private int convertTextureType(Texture.Type type, int samples, int face) {
        if (samples > 1 && !caps.contains(Caps.TextureMultisample)) {
            throw new RendererException("Multisample textures are not supported" +
                    " by the video hardware.");
        }

        switch (type) {
            case TwoDimensional:
                if (samples > 1) {
                    return GLExt.GL_TEXTURE_2D_MULTISAMPLE;
                } else {
                    return GL.GL_TEXTURE_2D;
                }
            case TwoDimensionalArray:
                if (!caps.contains(Caps.TextureArray)) {
                    throw new RendererException("Array textures are not supported"
                            + " by the video hardware.");
                }
                if (samples > 1) {
                    return GLExt.GL_TEXTURE_2D_MULTISAMPLE_ARRAY;
                } else {
                    return GLExt.GL_TEXTURE_2D_ARRAY_EXT;
                }
            case ThreeDimensional:
                if (!caps.contains(Caps.OpenGL20) && !caps.contains(Caps.OpenGLES30)) {
                    throw new RendererException("3D textures are not supported" +
                            " by the video hardware.");
                }
                return GL2.GL_TEXTURE_3D;
            case CubeMap:
                if (face < 0) {
                    return GL.GL_TEXTURE_CUBE_MAP;
                } else if (face < 6) {
                    return GL.GL_TEXTURE_CUBE_MAP_POSITIVE_X + face;
                } else {
                    throw new UnsupportedOperationException("Invalid cube map face index: " + face);
                }
            default:
                throw new UnsupportedOperationException("Unknown texture type: " + type);
        }
    }

    private int convertMagFilter(Texture.MagFilter filter) {
        switch (filter) {
            case Bilinear:
                return GL.GL_LINEAR;
            case Nearest:
                return GL.GL_NEAREST;
            default:
                throw new UnsupportedOperationException("Unknown mag filter: " + filter);
        }
    }

    private int convertMinFilter(Texture.MinFilter filter, boolean haveMips) {
        if (haveMips){
            switch (filter) {
                case Trilinear:
                    return GL.GL_LINEAR_MIPMAP_LINEAR;
                case BilinearNearestMipMap:
                    return GL.GL_LINEAR_MIPMAP_NEAREST;
                case NearestLinearMipMap:
                    return GL.GL_NEAREST_MIPMAP_LINEAR;
                case NearestNearestMipMap:
                    return GL.GL_NEAREST_MIPMAP_NEAREST;
                case BilinearNoMipMaps:
                    return GL.GL_LINEAR;
                case NearestNoMipMaps:
                    return GL.GL_NEAREST;
                default:
                    throw new UnsupportedOperationException("Unknown min filter: " + filter);
            }
        } else {
            switch (filter) {
                case Trilinear:
                case BilinearNearestMipMap:
                case BilinearNoMipMaps:
                    return GL.GL_LINEAR;
                case NearestLinearMipMap:
                case NearestNearestMipMap:
                case NearestNoMipMaps:
                    return GL.GL_NEAREST;
                default:
                    throw new UnsupportedOperationException("Unknown min filter: " + filter);
            }
        }
    }

    private int convertWrapMode(Texture.WrapMode mode) {
        switch (mode) {
            case BorderClamp:
            case Clamp:
                // fall through
            case EdgeClamp:
                return GL.GL_CLAMP_TO_EDGE;
            case Repeat:
                return GL.GL_REPEAT;
            case MirroredRepeat:
                return GL.GL_MIRRORED_REPEAT;
            default:
                throw new UnsupportedOperationException("Unknown wrap mode: " + mode);
        }
    }

    @SuppressWarnings("fallthrough")
    private void setupTextureParams(int unit, Texture tex) {
        Image image = tex.getImage();
        int samples = image != null ? image.getMultiSamples() : 1;
        int target = convertTextureType(tex.getType(), samples, -1);

        if (samples > 1) {
            bindTextureOnly(target, image, unit);
            return;
        }

        boolean haveMips = true;
        if (image != null) {
            haveMips = image.hasMipmaps()
                    || image.isMipmapsGenerated()
                    || (image.isGeneratedMipmapsRequired()
                    && isMipmapGenerationSupported(image.getFormat(),
                            linearizeSrgbImages ? image.getColorSpace() : ColorSpace.Linear));
        }

        LastTextureState curState = image.getLastTextureState();

        if (curState.magFilter != tex.getMagFilter()) {
            bindTextureAndUnit(target, image, unit);
            gl.glTexParameteri(target, GL.GL_TEXTURE_MAG_FILTER, convertMagFilter(tex.getMagFilter()));
            curState.magFilter = tex.getMagFilter();
        }
        if (curState.minFilter != tex.getMinFilter()
                || curState.minFilterMipmapsAvailable != haveMips) {
            bindTextureAndUnit(target, image, unit);
            gl.glTexParameteri(target, GL.GL_TEXTURE_MIN_FILTER, convertMinFilter(tex.getMinFilter(), haveMips));
            curState.minFilter = tex.getMinFilter();
            curState.minFilterMipmapsAvailable = haveMips;
        }

        int desiredAnisoFilter = tex.getAnisotropicFilter() == 0
                ? defaultAnisotropicFilter
                : tex.getAnisotropicFilter();

        if (caps.contains(Caps.TextureFilterAnisotropic)
                && curState.anisoFilter != desiredAnisoFilter) {
            bindTextureAndUnit(target, image, unit);
            gl.glTexParameterf(target,
                    GLExt.GL_TEXTURE_MAX_ANISOTROPY_EXT,
                    desiredAnisoFilter);
            curState.anisoFilter = desiredAnisoFilter;
        }

        switch (tex.getType()) {
            case ThreeDimensional:
            case CubeMap: // cubemaps use 3D coords
                if (gl2 != null && (caps.contains(Caps.OpenGL20) || caps.contains(Caps.OpenGLES30)) && curState.rWrap != tex.getWrap(WrapAxis.R)) {
                    bindTextureAndUnit(target, image, unit);
                    gl.glTexParameteri(target, GL2.GL_TEXTURE_WRAP_R, convertWrapMode(tex.getWrap(WrapAxis.R)));
                    curState.rWrap = tex.getWrap(WrapAxis.R);
                }
                //There is no break statement on purpose here
            case TwoDimensional:
            case TwoDimensionalArray:
                if (curState.tWrap != tex.getWrap(WrapAxis.T)) {
                    bindTextureAndUnit(target, image, unit);
                    gl.glTexParameteri(target, GL.GL_TEXTURE_WRAP_T, convertWrapMode(tex.getWrap(WrapAxis.T)));
                    image.getLastTextureState().tWrap = tex.getWrap(WrapAxis.T);
                }
                if (curState.sWrap != tex.getWrap(WrapAxis.S)) {
                    bindTextureAndUnit(target, image, unit);
                    gl.glTexParameteri(target, GL.GL_TEXTURE_WRAP_S, convertWrapMode(tex.getWrap(WrapAxis.S)));
                    curState.sWrap = tex.getWrap(WrapAxis.S);
                }
                break;
            default:
                throw new UnsupportedOperationException("Unknown texture type: " + tex.getType());
        }

        ShadowCompareMode texCompareMode = tex.getShadowCompareMode();
        if (caps.contains(Caps.TextureShadowCompare) && curState.shadowCompareMode != texCompareMode) {
            bindTextureAndUnit(target, image, unit);
            if (texCompareMode != ShadowCompareMode.Off) {
                gl.glTexParameteri(target, GL2.GL_TEXTURE_COMPARE_MODE, GL2.GL_COMPARE_REF_TO_TEXTURE);
                if (texCompareMode == ShadowCompareMode.GreaterOrEqual) {
                    gl.glTexParameteri(target, GL2.GL_TEXTURE_COMPARE_FUNC, GL.GL_GEQUAL);
                } else {
                    gl.glTexParameteri(target, GL2.GL_TEXTURE_COMPARE_FUNC, GL.GL_LEQUAL);
                }
            } else {
                gl.glTexParameteri(target, GL2.GL_TEXTURE_COMPARE_MODE, GL.GL_NONE);
            }
            curState.shadowCompareMode = texCompareMode;
        }

        // If at this point we didn't bind the texture, bind it now
        bindTextureOnly(target, image, unit);
    }

    /**
     * Validates if a potentially NPOT texture is supported by the hardware.
     * <p>
     * Textures with power-of-2 dimensions are supported on all hardware, however
     * non-power-of-2 textures may or may not be supported depending on which
     * texturing features are used.
     *
     * @param tex The texture to validate.
     * @throws RendererException If the texture is not supported by the hardware
     */
    private void checkNonPowerOfTwo(Texture tex) {
        if (!tex.getImage().isNPOT()) {
            // Texture is power-of-2, safe to use.
            return;
        }

        if (caps.contains(Caps.NonPowerOfTwoTextures)) {
            // Texture is NPOT, but it is supported by video hardware.
            return;
        }

        // Maybe we have some / partial support for NPOT?
        if (!caps.contains(Caps.PartialNonPowerOfTwoTextures)) {
            // Cannot use any type of NPOT texture (uncommon)
            throw new RendererException("non-power-of-2 textures are not "
                    + "supported by the video hardware");
        }

        // Partial NPOT supported..
        if (tex.getMinFilter().usesMipMapLevels()) {
            throw new RendererException("non-power-of-2 textures with mip-maps "
                    + "are not supported by the video hardware");
        }

        switch (tex.getType()) {
            case CubeMap:
            case ThreeDimensional:
                if (tex.getWrap(WrapAxis.R) != Texture.WrapMode.EdgeClamp) {
                    throw new RendererException("repeating non-power-of-2 textures "
                            + "are not supported by the video hardware");
                }
                // fallthrough intentional!!!
            case TwoDimensionalArray:
            case TwoDimensional:
                if (tex.getWrap(WrapAxis.S) != Texture.WrapMode.EdgeClamp
                        || tex.getWrap(WrapAxis.T) != Texture.WrapMode.EdgeClamp) {
                    throw new RendererException("repeating non-power-of-2 textures "
                            + "are not supported by the video hardware");
                }
                break;
            default:
                throw new UnsupportedOperationException("unrecognized texture type");
        }
    }

    /**
     * Ensures that the texture is bound to the given unit
     * and that the unit is currently active (for modification).
     *
     * @param target The texture target, one of GL_TEXTURE_***
     * @param img The image texture to bind
     * @param unit At what unit to bind the texture.
     */
    private void bindTextureAndUnit(int target, Image img, int unit) {
        if (context.boundTextureUnit != unit) {
            gl.glActiveTexture(GL.GL_TEXTURE0 + unit);
            context.boundTextureUnit = unit;
        }
        if (context.boundTextures[unit]==null||context.boundTextures[unit].get() != img.getWeakRef().get()) {
            gl.glBindTexture(target, img.getId());
            context.boundTextures[unit] = img.getWeakRef();
            statistics.onTextureUse(img, true);
        } else {
            statistics.onTextureUse(img, false);
        }
    }

    /**
     * Ensures that the texture is bound to the given unit,
     * but does not care if the unit is active (for rendering).
     *
     * @param target The texture target, one of GL_TEXTURE_***
     * @param img The image texture to bind
     * @param unit At what unit to bind the texture.
     */
    private void bindTextureOnly(int target, Image img, int unit) {
        if (context.boundTextures[unit] == null || context.boundTextures[unit].get() != img.getWeakRef().get()) {
            if (context.boundTextureUnit != unit) {
                gl.glActiveTexture(GL.GL_TEXTURE0 + unit);
                context.boundTextureUnit = unit;
            }
            gl.glBindTexture(target, img.getId());
            context.boundTextures[unit] = img.getWeakRef();
            statistics.onTextureUse(img, true);
        } else {
            statistics.onTextureUse(img, false);
        }
    }

    /**
     * Uploads the given image to the GL driver.
     *
     * @param img The image to upload
     * @param type How the data in the image argument should be interpreted.
     * @param unit The texture slot to be used to upload the image, not important
     * @param scaleToPot If true, the image will be scaled to power-of-2 dimensions
     * before being uploaded.
     */
    public void RGIUpdateTexImageData(Image img, Texture.Type type, int unit, boolean scaleToPot) {
        RGIUpdateTexImageData(img, type, unit, scaleToPot, true);
    }

    private void RGIUpdateTexImageData(Image img, Texture.Type type, int unit, boolean scaleToPot,
                                    boolean allowCpuMipmapFallback) {
        int texId = img.getId();
        boolean textureWasUnuploaded = texId == -1;
        if (texId == -1) {
            // create texture
            gl.glGenTextures(intBuf1);
            texId = intBuf1.get(0);
            img.setId(texId);
            objManager.registerObject(img);

            statistics.onNewTexture();
        }

        // bind texture
        int target = convertTextureType(type, img.getMultiSamples(), -1);
        bindTextureAndUnit(target, img, unit);

        int imageSamples = img.getMultiSamples();
        boolean sourceMipmapsUsable = img.hasMipmaps() && !scaleToPot;
        boolean needsMipmaps = !sourceMipmapsUsable && img.isGeneratedMipmapsRequired();
        boolean hwMipmapSupported = needsMipmaps && isMipmapGenerationSupported(img.getFormat(),
                linearizeSrgbImages ? img.getColorSpace() : ColorSpace.Linear);
        Image imageForUpload = img;
        boolean cpuMipmapsGenerated = false;
        if (imageSamples <= 1) {
            boolean cpuMipmapFallbackFailed = false;
            if (needsMipmaps) {
                /*
                 * Some formats cannot use glGenerateMipmap because they are not both
                 * renderable and filterable. On a first upload, fall back to a CPU-built
                 * mip chain when the image data is suitable. If NPOT scaling is also
                 * required, build the CPU mips from the resized upload image.
                 */
                boolean needsCpuMipmapFallback = !hwMipmapSupported
                        && allowCpuMipmapFallback
                        && textureWasUnuploaded
                        && MipMapGenerator.canGenerateMipmaps(img);
                if (needsCpuMipmapFallback) {
                    try {
                        Image cpuMipmapUploadImage = cloneImageForUpload(img, scaleToPot);
                        if (cpuMipmapUploadImage != null) {
                            MipMapGenerator.generateMipMaps(cpuMipmapUploadImage, linearizeSrgbImages,
                                    img.getColorSpace() == ColorSpace.sRGB);
                            imageForUpload = cpuMipmapUploadImage;
                            cpuMipmapsGenerated = true;
                            scaleToPot = false;
                            img.setMipmapsGenerated(true);
                            logger.log(Level.WARNING,
                                    "Texture " + img + " requires mipmaps, but the format " + img.getFormat()
                                            + " does not support hardware mipmap generation."
                                            + " Falling back to CPU mipmap generation.");
                        }
                    } catch (RuntimeException exception) {
                        cpuMipmapFallbackFailed = true;
                        logger.log(Level.WARNING,
                                "Texture " + img + " requires mipmaps, but hardware mipmap generation is not supported"
                                        + " and CPU mipmap generation failed. Mipmaps will not be generated.",
                                exception);
                    }
                }

                /*
                 * Old desktop GL without FBO support can auto-generate mipmaps during
                 * texture upload. Newer paths generate explicitly after upload below.
                 */
                if (hwMipmapSupported && !caps.contains(Caps.FrameBuffer) && gl2 != null) {
                    gl2.glTexParameteri(target, GL2.GL_GENERATE_MIPMAP, GL.GL_TRUE);
                    img.setMipmapsGenerated(true);
                }

                if (!hwMipmapSupported
                        && !sourceMipmapsUsable
                        && !cpuMipmapsGenerated
                        && !cpuMipmapFallbackFailed) {
                    logger.log(Level.WARNING, "Texture " + img + " requires mipmaps, but hardware mipmaps generation is not supported. Mipmaps will not be generated.");
                }
            }

            /*
             * Clamp the mip range to the levels actually uploaded. This is still
             * needed when mipmaps are not requested, otherwise GL may sample
             * missing levels left from a previous texture state. When hardware
             * mipmap generation is pending, reopen the full generated range in
             * case an earlier upload clamped this texture to the base level.
             */
            boolean canSetTextureMaxLevel = caps.contains(Caps.OpenGL20) || caps.contains(Caps.OpenGLES30);
            boolean hasUploadMipmaps = sourceMipmapsUsable || cpuMipmapsGenerated;
            int uploadWidth = scaleToPot ? FastMath.nearestPowerOfTwo(img.getWidth()) : imageForUpload.getWidth();
            int uploadHeight = scaleToPot ? FastMath.nearestPowerOfTwo(img.getHeight()) : imageForUpload.getHeight();
            int maxLevel = textureMaxLevelForUpload(canSetTextureMaxLevel, needsMipmaps, hwMipmapSupported,
                    hasUploadMipmaps, cpuMipmapsGenerated ? imageForUpload.getMipMapSizes() : img.getMipMapSizes(),
                    generatedMipMaxLevel(uploadWidth, uploadHeight, imageForUpload.getDepth()));
            if (maxLevel >= 0) {
                gl.glTexParameteri(target, GL2.GL_TEXTURE_MAX_LEVEL, maxLevel);
            }
        } else {
            // Check if graphics card doesn't support multisample textures
            if (!caps.contains(Caps.TextureMultisample)) {
                throw new RendererException("Multisample textures are not supported by the video hardware");
            }

            if (img.isGeneratedMipmapsRequired() || img.hasMipmaps()) {
                throw new RendererException("Multisample textures do not support mipmaps");
            }

            if (img.getFormat().isDepthFormat()) {
                img.setMultiSamples(Math.min(limits.get(Limits.DepthTextureSamples), imageSamples));
            } else {
                img.setMultiSamples(Math.min(limits.get(Limits.ColorTextureSamples), imageSamples));
            }

            scaleToPot = false;
        }

        // Check if graphics card doesn't support depth textures
        if (img.getFormat().isDepthFormat() && !caps.contains(Caps.DepthTexture)) {
            throw new RendererException("Depth textures are not supported by the video hardware");
        }

        if (target == GL.GL_TEXTURE_CUBE_MAP) {
            // Check max texture size before upload
            int cubeSize = limits.get(Limits.CubemapSize);
            if (img.getWidth() > cubeSize || img.getHeight() > cubeSize) {
                throw new RendererException("Cannot upload cubemap " + img + ". The maximum supported cubemap resolution is " + cubeSize);
            }
            if (img.getWidth() != img.getHeight()) {
                throw new RendererException("Cubemaps must have square dimensions");
            }
        } else {
            int texSize = limits.get(Limits.TextureSize);
            if (img.getWidth() > texSize || img.getHeight() > texSize) {
                throw new RendererException("Cannot upload texture " + img + ". The maximum supported texture resolution is " + texSize);
            }
        }

        if (scaleToPot) {
            imageForUpload = MipMapGenerator.resizeToPowerOf2(img);
        }
        if (target == GL.GL_TEXTURE_CUBE_MAP) {
            List<ByteBuffer> data = imageForUpload.getData();
            if (data.size() != 6) {
                logger.log(Level.WARNING, "Invalid texture: {0}\n"
                        + "Cubemap textures must contain 6 data units.", img);
                return;
            }
            for (int i = 0; i < 6; i++) {
                texUtil.uploadTexture(imageForUpload, GL.GL_TEXTURE_CUBE_MAP_POSITIVE_X + i, i, linearizeSrgbImages);
            }
        } else if (target == GLExt.GL_TEXTURE_2D_ARRAY_EXT) {
            if (!caps.contains(Caps.TextureArray)) {
                throw new RendererException("Texture arrays not supported by graphics hardware");
            }

            List<ByteBuffer> data = imageForUpload.getData();

            // -1 index specifies prepare data for 2D Array
            texUtil.uploadTexture(imageForUpload, target, -1, linearizeSrgbImages);

            for (int i = 0; i < data.size(); i++) {
                // upload each slice of 2D array in turn
                // this time with the appropriate index
                texUtil.uploadTexture(imageForUpload, target, i, linearizeSrgbImages);
            }
        } else {
            texUtil.uploadTexture(imageForUpload, target, 0, linearizeSrgbImages);
        }

        if (img.getMultiSamples() != imageSamples) {
            img.setMultiSamples(imageSamples);
        }

        if (needsMipmaps && hwMipmapSupported
                && (caps.contains(Caps.FrameBuffer) || gl2 == null)
                && img.getData(0) != null
                && !img.isMipmapsGenerated()) {
            glfbo.glGenerateMipmapEXT(target);
            img.setMipmapsGenerated(true);
        }

        img.clearUpdateNeeded();
    }

    private boolean isMipmapGenerationSupported(Image.Format format, ColorSpace colorSpace) {
        GLImageFormat gf = texUtil.getImageFormat(format, colorSpace == ColorSpace.sRGB);
        return gf != null && gf.colorRenderable && gf.filterable;
    }

    static int textureMaxLevelForUpload(boolean canSetTextureMaxLevel,
                                        boolean needsMipmaps,
                                        boolean hwMipmapSupported,
                                        boolean hasUploadMipmaps,
                                        int[] uploadMipMapSizes,
                                        int generatedMipMaxLevel) {
        if (!canSetTextureMaxLevel) {
            return -1;
        }
        if (needsMipmaps && hwMipmapSupported) {
            return generatedMipMaxLevel;
        }
        if (!hasUploadMipmaps) {
            return 0;
        }
        return uploadMipMapSizes.length - 1;
    }

    static int generatedMipMaxLevel(int width, int height, int depth) {
        int maxDimension = Math.max(Math.max(width, height), Math.max(1, depth));
        int maxLevel = 0;
        while (maxDimension > 1) {
            maxDimension >>= 1;
            maxLevel++;
        }
        return maxLevel;
    }

    private Image cloneImageForUpload(Image image, boolean scaleToPot) {
        if (scaleToPot) {
            return MipMapGenerator.resizeToPowerOf2(image);
        }

        ArrayList<ByteBuffer> data = new ArrayList<>(image.getData().size());
        for (ByteBuffer buffer : image.getData()) {
            if (buffer == null) {
                return null;
            }
            data.add(ByteBufferUtils.duplicate(buffer));
        }
        return new Image(image.getFormat(), image.getWidth(), image.getHeight(), image.getDepth(),
                data, null, image.getColorSpace());
    }

    private boolean needsGeneratedMipmaps(Image image) {
        if (!image.isGeneratedMipmapsRequired() || image.isMipmapsGenerated()) {
            return false;
        }

        // GPU-only images are generated when leaving their framebuffer, not by
        // re-uploading empty image data when the texture is sampled. Keep the
        // upload path's validation for invalid mipmapped multisample textures.
        if (image.getMultiSamples() <= 1 && image.getData(0) == null) {
            return false;
        }

        if (isMipmapGenerationSupported(image.getFormat(),
                linearizeSrgbImages ? image.getColorSpace() : ColorSpace.Linear)) {
            return true;
        }

        return image.getId() == -1
                && MipMapGenerator.canGenerateMipmaps(image);
    }

    @Override
    public void RGISetTexture(int unit, Texture tex) throws TextureUnitException {
        if (unit < 0 || unit >= context.boundTextures.length) {
            throw new TextureUnitException();
        }
        
        Image image = tex.getImage();
        if (image.isUpdateNeeded() || needsGeneratedMipmaps(image)) {
            // Check NPOT requirements
            boolean scaleToPot = false;

            try {
                checkNonPowerOfTwo(tex);
            } catch (RendererException ex) {
                if (logger.isLoggable(Level.WARNING)) {
                    int nextWidth = FastMath.nearestPowerOfTwo(tex.getImage().getWidth());
                    int nextHeight = FastMath.nearestPowerOfTwo(tex.getImage().getHeight());
                    logger.log(Level.WARNING,
                            "Non-power-of-2 textures are not supported! Scaling texture '" + tex.getName() +
                                    "' of size " + tex.getImage().getWidth() + "x" + tex.getImage().getHeight() +
                                    " to " + nextWidth + "x" + nextHeight);
                }
                scaleToPot = true;
            }

            RGIUpdateTexImageData(image, tex.getType(), unit, scaleToPot);
        }

        int texId = image.getId();
        assert texId != -1;

        setupTextureParams(unit, tex);
        if (debug && caps.contains(Caps.GLDebug)) {
            if (tex.getName() != null) glext.glObjectLabel(GL.GL_TEXTURE, tex.getImage().getId(), tex.getName());
        }
    }
    
    @Override
    public void RGISetTextureImage(int unit, TextureImage tex) throws TextureUnitException {
        if (unit < 0 || unit >= context.boundTextures.length) {
            throw new TextureUnitException();
        }
        WeakReference<Image> ref = context.boundTextures[unit];
        boolean bindRequired = tex.clearUpdateNeeded() || ref == null || ref.get() != tex.getImage().getWeakRef().get();
        RGISetTexture(unit, tex.getTexture());
        if (gl4 != null && bindRequired) {
            RGIBindTextureImage(gl4, texUtil, tex, unit);
        }
    }

    /** Maps the neutral image access hint for legacy OpenGL extensions. */
    public static int RGIGetImageAccess(TextureImage.Access access) {
        switch (access) {
            case ReadOnly:
                return GL2.GL_READ_ONLY;
            case WriteOnly:
                return GL2.GL_WRITE_ONLY;
            case ReadWrite:
                return GL2.GL_READ_WRITE;
            default:
                throw new IllegalArgumentException("Unsupported image access: " + access);
        }
    }

    /** Backend implementation retained by the legacy TextureImage binding API. */
    public static void RGIBindTextureImage(GL4 gl4, TextureUtil textureUtil,
            TextureImage textureImage, int unit) {
        Image image = textureImage.getImage();
        gl4.glBindImageTexture(unit, image.getId(), textureImage.getLevel(),
                textureImage.isLayered(), Math.max(textureImage.getLayer(), 0),
                RGIGetImageAccess(textureImage.getAccess()),
                textureUtil.getImageFormat(image.getFormat(), false).internalFormat);
    }

    @Override
    public void RGIShareVertexBufferStorage(VertexBuffer view, BufferObject source) {
        if (view.getId() != source.getId()) {
            view.resetObject();
            view.setId(source.getId());
        }
        view.clearUpdateNeeded();
    }
    
    @Override
    public void RGISetUniformBufferObject(int bindingPoint, BufferObject bufferObject) {
        if (bufferObject.isUpdateNeeded()) {
            RGIUpdateUniformBufferObjectData(bufferObject);
        }

        if (context.boundBO[bindingPoint] == null || context.boundBO[bindingPoint].get() != bufferObject) {
            bindUniformBufferBase(bindingPoint, bufferObject.getId());
            bufferObject.setBinding(bindingPoint);
            context.boundBO[bindingPoint] = bufferObject.getWeakRef();
        }

        bufferObject.setBinding(bindingPoint);

        if (debug && caps.contains(Caps.GLDebug)) {
            if (bufferObject.getName() != null) glext.glObjectLabel(GLExt.GL_BUFFER, bufferObject.getId(), bufferObject.getName());
        }

    }

    @Override
    public void RGISetShaderStorageBufferObject(int bindingPoint, BufferObject bufferObject) {
        if (bufferObject.isUpdateNeeded()) {
            RGIUpdateShaderStorageBufferObjectData(bufferObject);
        }
        if (context.boundSsbo[bindingPoint] == null
                || context.boundSsbo[bindingPoint].get() != bufferObject) {
            bindShaderStorageBufferBase(bindingPoint, bufferObject.getId());
            bufferObject.setBinding(bindingPoint);
            context.boundSsbo[bindingPoint] = bufferObject.getWeakRef();
        }
        bufferObject.setBinding(bindingPoint);

        if (debug && caps.contains(Caps.GLDebug)) {
            if (bufferObject.getName() != null) glext.glObjectLabel(GLExt.GL_BUFFER, bufferObject.getId(), bufferObject.getName());
        }
    }

    /**
     * @deprecated Use modifyTexture(Texture2D dest, Image src, int destX, int destY, int srcX, int srcY, int areaW, int areaH)
     */
    @Deprecated
    @Override
    public void RGIModifyTexture(Texture tex, Image pixels, int x, int y) {
        bindlessCache.renderTarget(tex.getImage());
        final int textureUnitIndex = 0;
        try {
            RGISetTexture(textureUnitIndex, tex);
        } catch (TextureUnitException exception) {
            throw new RuntimeException("Renderer lacks texture units?");
        }

        if(caps.contains(Caps.OpenGLES20) && pixels.getFormat()!=tex.getImage().getFormat()) {
            logger.log(Level.WARNING, "Incompatible texture subimage");
        }
        int target = convertTextureType(tex.getType(), pixels.getMultiSamples(), -1);
        bindTextureAndUnit(target, tex.getImage(), textureUnitIndex);
        texUtil.uploadSubTexture(target, pixels, 0, x, y,
                0, 0, pixels.getWidth(), pixels.getHeight(), linearizeSrgbImages, tex.getImage().getColorSpace());
    }

     /**
     * Copy a part of an image to a texture 2d.
     * @param dest The destination image, where the source will be copied
     * @param src The source image that contains the data to copy
     * @param destX First pixel of the destination image from where the src image will be drawn (x component)
     * @param destY First pixel of the destination image from where the src image will be drawn (y component)
     * @param srcX  First pixel to copy (x component)
     * @param srcY  First pixel to copy (y component)
     * @param areaW Width of the area to copy
     * @param areaH Height of the area to copy
     */
    public void RGIModifyTexture(Texture2D dest, Image src, int destX, int destY,
            int srcX, int srcY, int areaW, int areaH) {
        bindlessCache.renderTarget(dest.getImage());
        final int textureUnitIndex = 0;
        try {
            RGISetTexture(textureUnitIndex, dest);
        } catch (TextureUnitException exception) {
            throw new RuntimeException("Renderer lacks texture units?");
        }

        if(caps.contains(Caps.OpenGLES20) && src.getFormat()!=dest.getImage().getFormat()) {
            logger.log(Level.WARNING, "Incompatible texture subimage");
        }
        int target = convertTextureType(dest.getType(), src.getMultiSamples(), -1);
        bindTextureAndUnit(target, dest.getImage(), textureUnitIndex);
        texUtil.uploadSubTexture(target, src, 0, destX, destY,
                srcX, srcY, areaW, areaH, linearizeSrgbImages, dest.getImage().getColorSpace());
    }

    @Override
    public boolean RGICopyCompressedBlocks(BufferObject source, Texture2D atlas,
            int x, int y, int width, int height, int bytes) {
        if (source.getId() <= 0 || gl4 == null) {
            return false;
        }
        Image image = atlas.getImage();
        bindlessCache.renderTarget(image);
        try {
            RGISetTexture(0, atlas);
        } catch (TextureUnitException failure) {
            throw new IllegalStateException(failure);
        }
        bindTextureAndUnit(GL.GL_TEXTURE_2D, image, 0);
        boolean srgb = image.getColorSpace() == com.jme3.texture.image.ColorSpace.sRGB && linearizeSrgbImages;
        int format = texUtil.getImageFormatWithError(image.getFormat(), srgb).internalFormat;
        int previous = getInteger(0x88EF); // GL_PIXEL_UNPACK_BUFFER_BINDING
        RGIMemoryBarrier(0x80); // GL_PIXEL_BUFFER_BARRIER_BIT
        gl.glBindBuffer(GLExt.GL_PIXEL_UNPACK_BUFFER_ARB, source.getId());
        try {
            return gl.glCompressedTexSubImage2DFromBuffer(GL.GL_TEXTURE_2D, x, y, width, height, format, bytes);
        } finally {
            gl.glBindBuffer(GLExt.GL_PIXEL_UNPACK_BUFFER_ARB, previous);
            RGIMemoryBarrier(0x2000); // Allow the next dispatch to reuse the buffer.
        }
    }

    @Override
    public void RGIUpdateTexture3DRegion(com.jme3.texture.Texture3D texture,
            int x, int y, int z, int width, int height, int depth, ByteBuffer pixels) {
        if (gl2 == null) {
            throw new UnsupportedOperationException("3D region uploads unavailable");
        }
        Image image = texture.getImage();
        bindlessCache.renderTarget(image);
        if (image.getFormat() != Image.Format.R32F || image.hasMipmaps()
                || texture.getMinFilter().usesMipMapLevels()) {
            throw new UnsupportedOperationException("Requires non-mipmapped R32F texture");
        }
        if (x < 0 || y < 0 || z < 0 || width <= 0 || height <= 0 || depth <= 0
                || (long) x + width > image.getWidth() || (long) y + height > image.getHeight()
                || (long) z + depth > image.getDepth() || !pixels.isDirect()
                || pixels.remaining() != (long) width * height * depth * 4) {
            throw new IllegalArgumentException("Invalid volume region or packed buffer");
        }
        try {
            RGISetTexture(0, texture);
        } catch (TextureUnitException exception) {
            throw new RendererException(exception);
        }
        gl.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 4);
        gl2.glTexSubImage3D(GL2.GL_TEXTURE_3D, 0, x, y, z, width, height, depth,
                GL.GL_RED, GL.GL_FLOAT, pixels);
    }

    @Override
    public void RGIDeleteImage(Image image) {
        int texId = image.getId();
        if (texId != -1) {
            intBuf1.put(0, texId);
            intBuf1.position(0).limit(1);
            gl.glDeleteTextures(intBuf1);
            // Clear native-name snapshots before the driver can reuse this name,
            // even if the same Image is uploaded again before the next FBO bind.
            for (IntMap.Entry<FrameBufferState> entry : frameBufferStates) {
                entry.getValue().invalidateImage(texId);
            }
            for (int unit = 0; unit < context.boundTextures.length; unit++) {
                WeakReference<Image> reference = context.boundTextures[unit];
                Image boundImage = reference == null ? null : reference.get();
                if (boundImage != null && boundImage.getId() == texId) {
                    context.boundTextures[unit] = null;
                }
            }
            objManager.unregisterObject(image);
            image.resetObject();

            statistics.onDeleteTexture();
        }
    }

    /*********************************************************************\
     |* Vertex Buffers and Attributes                                     *|
     \*********************************************************************/
    private int convertUsage(Usage usage) {
        switch (usage) {
            case Static:
                return GL.GL_STATIC_DRAW;
            case Dynamic:
                return GL.GL_DYNAMIC_DRAW;
            case Stream:
                return GL.GL_STREAM_DRAW;
            default:
                throw new UnsupportedOperationException("Unknown usage type.");
        }
    }

    private int convertFormat(Format format) {
        switch (format) {
            case Byte:
                return GL.GL_BYTE;
            case UnsignedByte:
                return GL.GL_UNSIGNED_BYTE;
            case Short:
                return GL.GL_SHORT;
            case UnsignedShort:
                return GL.GL_UNSIGNED_SHORT;
            case Int:
                return GL.GL_INT;
            case UnsignedInt:
                return GL.GL_UNSIGNED_INT;
            case Float:
                return GL.GL_FLOAT;
            case Double:
                return GL.GL_DOUBLE;
            default:
                throw new UnsupportedOperationException("Unknown buffer format.");

        }
    }

    @Override
    public void RGIUpdateBufferData(VertexBuffer vb) {
        int bufId = vb.getId();
        boolean created = false;
        if (bufId == -1) {
            // create buffer
            gl.glGenBuffers(intBuf1);
            bufId = intBuf1.get(0);
            vb.setId(bufId);
            objManager.registerObject(vb);

            //statistics.onNewVertexBuffer();

            created = true;
        }

        // bind buffer
        int target;
        if (vb.getBufferType() == VertexBuffer.Type.Index) {
            target = GL.GL_ELEMENT_ARRAY_BUFFER;
            if (context.boundElementArrayVBO != bufId) {
                gl.glBindBuffer(target, bufId);
                context.boundElementArrayVBO = bufId;
                //statistics.onVertexBufferUse(vb, true);
            } else {
                //statistics.onVertexBufferUse(vb, false);
            }
        } else {
            target = GL.GL_ARRAY_BUFFER;
            if (context.boundArrayVBO != bufId) {
                gl.glBindBuffer(target, bufId);
                context.boundArrayVBO = bufId;
                //statistics.onVertexBufferUse(vb, true);
            } else {
                //statistics.onVertexBufferUse(vb, false);
            }
        }

        int usage = convertUsage(vb.getUsage());
        vb.getData().rewind();

        switch (vb.getFormat()) {
            case Byte:
            case UnsignedByte:
                gl.glBufferData(target, (ByteBuffer) vb.getData(), usage);
                break;
            case Short:
            case UnsignedShort:
                gl.glBufferData(target, (ShortBuffer) vb.getData(), usage);
                break;
            case Int:
            case UnsignedInt:
                glext.glBufferData(target, (IntBuffer) vb.getData(), usage);
                break;
            case Float:
                gl.glBufferData(target, (FloatBuffer) vb.getData(), usage);
                break;
            default:
                throw new UnsupportedOperationException("Unknown buffer format.");
        }

        vb.clearUpdateNeeded();
    }

    private int resolveUsageHint(BufferObject.AccessHint ah, BufferObject.NatureHint nh) {
        switch (ah) {
            case Dynamic: {
                switch (nh) {
                    case Draw:
                        return GL.GL_DYNAMIC_DRAW;
                    case Read:
                        return GL4.GL_DYNAMIC_READ;
                    case Copy:
                        return GL.GL_DYNAMIC_COPY;
                }
            }
            case Stream: {
                switch (nh) {
                    case Draw:
                        return GL.GL_STREAM_DRAW;
                    case Read:
                        return GL.GL_STREAM_READ;
                    case Copy:
                        return GL.GL_STREAM_COPY;
                }
            }
            case Static: {
                switch (nh) {
                    case Draw:
                        return GL.GL_STATIC_DRAW;
                    case Read:
                        return GL.GL_STATIC_READ;
                    case Copy:
                        return GL.GL_STATIC_COPY;
                }
            }
            default:
        }
        return -1;
    }

    @Override
    public void RGIUpdateShaderStorageBufferObjectData(BufferObject bo) {
        if (!caps.contains(Caps.ShaderStorageBufferObject)) throw new IllegalArgumentException("The current video hardware doesn't support shader storage buffer objects ");
        RGIUpdateBufferData(GL4.GL_SHADER_STORAGE_BUFFER, bo);
    }

    @Override
    public void RGIUpdateUniformBufferObjectData(BufferObject bo) {
        if (!caps.contains(Caps.UniformBufferObject)) throw new IllegalArgumentException("The current video hardware doesn't support uniform buffer objects");
        RGIUpdateBufferData(GL4.GL_UNIFORM_BUFFER, bo);
    }

    private void RGIUpdateBufferData(int type, BufferObject bo) {
        int bufferId = bo.getId();
        int usage = resolveUsageHint(bo.getAccessHint(), bo.getNatureHint());
        if (usage == -1) {
            RGIDeleteBuffer(bo);
            return; // CpuOnly
        }

        if (bufferId == -1) {

            // create buffer
            intBuf1.clear();
            gl.glGenBuffers(intBuf1);
            bufferId = intBuf1.get(0);

            bo.setId(bufferId);

            objManager.registerObject(bo);
        }

        DirtyRegionsIterator it = bo.getDirtyRegions();
        BufferRegion reg;

        while ((reg = it.next()) != null) {
            gl.glBindBuffer(type, bufferId);
            if (reg.isFullBufferRegion()) {
                ByteBuffer bbf = bo.getData();
                if (logger.isLoggable(java.util.logging.Level.FINER)) {
                    logger.log(java.util.logging.Level.FINER, "Update full buffer {0} with {1} bytes", new Object[] { bo, bbf.remaining() });
                }
                gl.glBufferData(type, bbf, usage);
                gl.glBindBuffer(type, 0);
                reg.clearDirty();
                break;
            } else {
                if (logger.isLoggable(java.util.logging.Level.FINER)) {
                    logger.log(java.util.logging.Level.FINER, "Update region {0} of {1}", new Object[] { reg, bo });
                }
                gl.glBufferSubData(type, reg.getStart(), reg.getData());
                gl.glBindBuffer(type, 0);
                reg.clearDirty();
            }
        }
        bo.clearUpdateNeeded();
    }

    @Override
    public void RGIReadBufferData(BufferObject buffer, long byteOffset, ByteBuffer destination) {
        if (buffer == null || destination == null || byteOffset < 0
                || !destination.isDirect() || destination.isReadOnly()) {
            throw new IllegalArgumentException("Readback requires a direct writable buffer and non-negative offset");
        }
        if (gl3 == null || !caps.contains(Caps.OpenGL31)
               ) {
            throw new UnsupportedOperationException("GPU buffer readback is unavailable");
        }
        if (buffer.getId() < 0) {
            throw new IllegalArgumentException("Cannot read an unallocated GPU buffer");
        }
        // COPY_READ_BUFFER has independent binding state; indexed SSBO/UBO bindings are untouched.
        final int copyReadBuffer = 0x8F36;
        final int bufferSize = 0x8764;
        int previous = getInteger(copyReadBuffer);
        try {
            gl.glBindBuffer(copyReadBuffer, buffer.getId());
            long size = gl3.glGetBufferParameter(copyReadBuffer, bufferSize);
            if (byteOffset > size || destination.remaining() > size - byteOffset) {
                throw new IllegalArgumentException("Readback range exceeds GPU buffer storage");
            }
            if (destination.hasRemaining()) {
                if (caps.contains(Caps.OpenGL43)) {
                    RGIMemoryBarrier(0x200); // BUFFER_UPDATE: also safe outside a FrameGraph.
                }
                gl.glGetBufferSubData(copyReadBuffer, byteOffset, destination.duplicate());
            }
        } finally {
            gl.glBindBuffer(copyReadBuffer, previous);
        }
    }

    @Override
    public void RGIDeleteBuffer(VertexBuffer vb) {
        int bufId = vb.getId();
        if (bufId != -1) {
            // delete buffer
            intBuf1.put(0, bufId);
            intBuf1.position(0).limit(1);
            gl.glDeleteBuffers(intBuf1);
            invalidateBufferBindings(bufId, true);
            objManager.unregisterObject(vb);
            vb.resetObject();

            //statistics.onDeleteVertexBuffer();
        }
    }

    @Override
    public void RGIDeleteBuffer(final BufferObject bo) {

        int bufferId = bo.getId();
        if (bufferId == -1) {
            return;
        }

        intBuf1.clear();
        intBuf1.put(bufferId);
        intBuf1.flip();

        gl.glDeleteBuffers(intBuf1);
        invalidateBufferBindings(bufferId, false);
        objManager.unregisterObject(bo);
        bo.resetObject();
    }

    private void invalidateBufferBindings(int bufferId, boolean clearAttributes) {
        if (context.boundArrayVBO == bufferId) {
            context.boundArrayVBO = 0;
        }
        if (context.boundElementArrayVBO == bufferId) {
            context.boundElementArrayVBO = 0;
        }
        if (context.boundPixelPackPBO == bufferId) {
            context.boundPixelPackPBO = 0;
        }
        for (int i = 0; i < context.boundBO.length; i++) {
            WeakReference<BufferObject> uniform = context.boundBO[i];
            BufferObject uniformBuffer = uniform == null ? null : uniform.get();
            if (uniform != null && (uniformBuffer == null || uniformBuffer.getId() == bufferId)) {
                context.boundBO[i] = null;
            }
            WeakReference<BufferObject> storage = context.boundSsbo[i];
            BufferObject storageBuffer = storage == null ? null : storage.get();
            if (storage != null && (storageBuffer == null || storageBuffer.getId() == bufferId)) {
                context.boundSsbo[i] = null;
            }
        }
        if (clearAttributes) {
            // Interleaved attributes retain their logical VB, not the backing
            // buffer ID. Invalidate the finite attribute cache conservatively.
            // Enabled arrays stay enabled; the next draw refreshes pointers.
            for (int i = 0; i < context.boundAttribs.length; i++) {
                WeakReference<VertexBuffer> ref = context.boundAttribs[i];
                // A GC cleanup clone need not retain instance metadata, and
                // the cached weak referent may already have been collected.
                if (ref != null && caps.contains(Caps.MeshInstancing)) {
                    glext.glVertexAttribDivisorARB(i, 0);
                    context.boundAttribDivisors[i] = 0;
                    vertexAttribDivisorsInvalid[i] = false;
                }
                context.boundAttribs[i] = null;
            }
        }
    }

    public void RGIClearVertexAttribs() {
        IDList attribList = context.attribIndexList;
        for (int i = 0; i < attribList.oldLen; i++) {
            int idx = attribList.oldList[i];
            gl.glDisableVertexAttribArray(idx);
            if (context.boundAttribDivisors[idx] != 0) {
                glext.glVertexAttribDivisorARB(idx, 0);
                context.boundAttribDivisors[idx] = 0;
            }
            context.boundAttribs[idx] = null;
        }
        attribList.copyNewToOld();
    }

    public void RGISetVertexAttrib(VertexBuffer vb, VertexBuffer idb) {
        if (vb.getBufferType() == VertexBuffer.Type.Index) {
            throw new IllegalArgumentException("Index buffers not allowed to be set to vertex attrib");
        }

        if (context.boundShaderProgram <= 0) {
            throw new IllegalStateException("Cannot render mesh without shader bound");
        }

        Attribute attrib = context.boundShader.getAttribute(vb.getBufferType());
        int loc = attrib.getLocation();
        if (loc == -1) {
            return; // not defined
        }
        if (loc == -2) {
            loc = gl.glGetAttribLocation(context.boundShaderProgram, "in" + vb.getBufferType().name());

            // not really the name of it in the shader (inPosition) but
            // the internal name of the enum (Position).
            if (loc < 0) {
                attrib.setLocation(-1);
                return; // not available in shader.
            } else {
                attrib.setLocation(loc);
            }
        }

        if (vb.isInstanced()) {
            if (!caps.contains(Caps.MeshInstancing)) {
                throw new RendererException("Instancing is required, "
                        + "but not supported by the "
                        + "graphics hardware");
            }
        }
        int slotsRequired = 1;
        if (vb.getNumComponents() > 4) {
            if (vb.getNumComponents() % 4 != 0) {
                throw new RendererException("Number of components in multi-slot "
                        + "buffers must be divisible by 4");
            }
            slotsRequired = vb.getNumComponents() / 4;
        }

        // External GL code may have changed even a previously unused slot.
        // Reestablish zero lazily; positive spans are reapplied below after reset.
        for (int i = 0; i < slotsRequired; i++) {
            int slot = loc + i;
            if (vertexAttribDivisorsInvalid[slot]) {
                if (!vb.isInstanced() && caps.contains(Caps.MeshInstancing)) {
                    glext.glVertexAttribDivisorARB(slot, 0);
                }
                vertexAttribDivisorsInvalid[slot] = false;
            }
        }

        if (vb.isUpdateNeeded() && idb == null) {
            RGIUpdateBufferData(vb);
        }

        WeakReference<VertexBuffer>[] attribs = context.boundAttribs;
        int instanceSpan = vb.isInstanced() ? vb.getInstanceSpan() : 0;
        for (int i = 0; i < slotsRequired; i++) {
            int slot = loc + i;
            if (!context.attribIndexList.moveToNew(slot)) {
                gl.glEnableVertexAttribArray(slot);
            }
            // The span can change even when the same buffer remains bound.
            if (context.boundAttribDivisors[slot] != instanceSpan) {
                glext.glVertexAttribDivisorARB(slot, instanceSpan);
                context.boundAttribDivisors[slot] = instanceSpan;
            }
        }
        if (attribs[loc]==null||attribs[loc].get() != vb) {
            // NOTE: Use id from interleaved buffer if specified
            int bufId = idb != null ? idb.getId() : vb.getId();
            assert bufId != -1;
            if (context.boundArrayVBO != bufId) {
                gl.glBindBuffer(GL.GL_ARRAY_BUFFER, bufId);
                context.boundArrayVBO = bufId;
                //statistics.onVertexBufferUse(vb, true);
            } else {
                //statistics.onVertexBufferUse(vb, false);
            }

            if (slotsRequired == 1) {
                gl.glVertexAttribPointer(loc,
                        vb.getNumComponents(),
                        convertFormat(vb.getFormat()),
                        vb.isNormalized(),
                        vb.getStride(),
                        vb.getOffset());
            } else {
                for (int i = 0; i < slotsRequired; i++) {
                    // The pointer maps the next 4 floats in the slot.
                    // E.g.
                    // P1: XXXX____________XXXX____________
                    // P2: ____XXXX____________XXXX________
                    // P3: ________XXXX____________XXXX____
                    // P4: ____________XXXX____________XXXX
                    // stride = 4 bytes in float * 4 floats in slot * num slots
                    // offset = 4 bytes in float * 4 floats in slot * slot index
                    gl.glVertexAttribPointer(loc + i,
                            4,
                            convertFormat(vb.getFormat()),
                            vb.isNormalized(),
                            4 * 4 * slotsRequired,
                            4 * 4 * i);
                }
            }

            for (int i = 0; i < slotsRequired; i++) {
                int slot = loc + i;
                attribs[slot] = vb.getWeakRef();
            }
        }
        if (debug && caps.contains(Caps.GLDebug)) {
            if (vb.getName() != null) glext.glObjectLabel(GLExt.GL_BUFFER, vb.getId(), vb.getName());
        }
    }

    public void RGISetVertexAttrib(VertexBuffer vb) {
        RGISetVertexAttrib(vb, null);
    }

    public void RGIDrawTriangleArray(Mesh.Mode mode, int count, int vertCount) {
        boolean useInstancing = count > 1 && caps.contains(Caps.MeshInstancing);
        if (useInstancing) {
            glext.glDrawArraysInstancedARB(RGIConvertElementMode(mode), 0,
                    vertCount, count);
        } else {
            gl.glDrawArrays(RGIConvertElementMode(mode), 0, vertCount);
        }
    }

    public void RGIDrawTriangleList(VertexBuffer indexBuf, Mesh mesh, int count) {
        if (indexBuf.getBufferType() != VertexBuffer.Type.Index) {
            throw new IllegalArgumentException("Only index buffers are allowed as triangle lists.");
        }

        switch (indexBuf.getFormat()) {
            case UnsignedByte:
            case UnsignedShort:
                // OK: Works on all platforms.
                break;
            case UnsignedInt:
                // Requires extension on OpenGL ES 2.
                if (!caps.contains(Caps.IntegerIndexBuffer)) {
                    throw new RendererException("32-bit index buffers are not supported by the video hardware");
                }
                break;
            default:
                // What is this?
                throw new RendererException("Unexpected format for index buffer: " + indexBuf.getFormat());
        }

        if (indexBuf.isUpdateNeeded()) {
            RGIUpdateBufferData(indexBuf);
        }

        int bufId = indexBuf.getId();
        assert bufId != -1;

        if (context.boundElementArrayVBO != bufId) {
            gl.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, bufId);
            context.boundElementArrayVBO = bufId;
            //statistics.onVertexBufferUse(indexBuf, true);
        } else {
            //statistics.onVertexBufferUse(indexBuf, true);
        }

        if (indirectCommands != null) {
            if (indirectCountBuffer != null) {
                gl4.glMultiDrawElementsIndirectCount(RGIConvertElementMode(mesh.getMode()),
                        convertFormat(indexBuf.getFormat()), indirectOffset, 0, indirectDrawCount, 20);
            } else if (indirectDrawCount > 1) {
                gl4.glMultiDrawElementsIndirect(RGIConvertElementMode(mesh.getMode()),
                        convertFormat(indexBuf.getFormat()), indirectOffset, indirectDrawCount, 20);
            } else {
                gl4.glDrawElementsIndirect(RGIConvertElementMode(mesh.getMode()),
                        convertFormat(indexBuf.getFormat()), indirectOffset);
            }
            return;
        }
        int vertCount = mesh.getVertexCount();
        boolean useInstancing = count > 1 && caps.contains(Caps.MeshInstancing);

        if (mesh.getMode() == Mode.Hybrid) {
            int[] modeStart = mesh.getModeStart();
            int[] elementLengths = mesh.getElementLengths();

            int elMode = RGIConvertElementMode(Mode.Triangles);
            int fmt = convertFormat(indexBuf.getFormat());
            int elSize = indexBuf.getFormat().getComponentSize();
            int listStart = modeStart[0];
            int stripStart = modeStart[1];
            int fanStart = modeStart[2];
            int curOffset = 0;
            for (int i = 0; i < elementLengths.length; i++) {
                if (i == stripStart) {
                    elMode = RGIConvertElementMode(Mode.TriangleStrip);
                } else if (i == fanStart) {
                    elMode = RGIConvertElementMode(Mode.TriangleFan);
                }
                int elementLength = elementLengths[i];

                if (useInstancing) {
                    glext.glDrawElementsInstancedARB(elMode,
                            elementLength,
                            fmt,
                            curOffset,
                            count);
                } else {
                    gl.glDrawRangeElements(elMode,
                            0,
                            vertCount,
                            elementLength,
                            fmt,
                            curOffset);
                }

                curOffset += elementLength * elSize;
            }
        } else {
            if (useInstancing) {
                glext.glDrawElementsInstancedARB(RGIConvertElementMode(mesh.getMode()),
                        indexBuf.getData().limit(),
                        convertFormat(indexBuf.getFormat()),
                        0,
                        count);
            } else {
                gl.glDrawRangeElements(RGIConvertElementMode(mesh.getMode()),
                        0,
                        vertCount,
                        indexBuf.getData().limit(),
                        convertFormat(indexBuf.getFormat()),
                        0);
            }
        }
    }

    /*==============*\
    |* Render Calls *|
    \*==============*/

    /**
     * Convert a mesh mode to the corresponding GL value.
     *
     * @param mode input enum value (not null)
     * @return the corresponding GL value
     */
    public int RGIConvertElementMode(Mesh.Mode mode) {
        switch (mode) {
            case Points:
                return GL.GL_POINTS;
            case Lines:
                return GL.GL_LINES;
            case LineLoop:
                return GL.GL_LINE_LOOP;
            case LineStrip:
                return GL.GL_LINE_STRIP;
            case Triangles:
                return GL.GL_TRIANGLES;
            case TriangleFan:
                return GL.GL_TRIANGLE_FAN;
            case TriangleStrip:
                return GL.GL_TRIANGLE_STRIP;
            case Patch:
                return GL4.GL_PATCHES;
            default:
                throw new UnsupportedOperationException("Unrecognized mesh mode: " + mode);
        }
    }

    public void RGIUpdateVertexArray(Mesh mesh, VertexBuffer instanceData) {
        int id = mesh.getId();
        if (id == -1) {
            IntBuffer temp = intBuf1;
            gl3.glGenVertexArrays(temp);
            id = temp.get(0);
            mesh.setId(id);
        }

        if (context.boundVertexArray != id) {
            gl3.glBindVertexArray(id);
            context.boundVertexArray = id;
        }

        VertexBuffer interleavedData = mesh.getBuffer(Type.InterleavedData);
        if (interleavedData != null && interleavedData.isUpdateNeeded()) {
            RGIUpdateBufferData(interleavedData);
        }

        if (instanceData != null) {
            RGISetVertexAttrib(instanceData, null);
        }

        for (VertexBuffer vb : mesh.getBufferList().getArray()) {
            if (vb.getBufferType() == Type.InterleavedData
                    || vb.getUsage() == Usage.CpuOnly // ignore cpu-only buffers
                    || vb.getBufferType() == Type.Index) {
                continue;
            }

            if (vb.getStride() == 0) {
                // not interleaved
                RGISetVertexAttrib(vb);
            } else {
                // interleaved
                RGISetVertexAttrib(vb, interleavedData);
            }
        }
    }

    private void renderMeshDefault(Mesh mesh, int lod, int count, VertexBuffer[] instanceData) {

        VertexBuffer interleavedData = mesh.getBuffer(Type.InterleavedData);
        if (interleavedData != null && interleavedData.isUpdateNeeded()) {
            RGIUpdateBufferData(interleavedData);
        }

        VertexBuffer indices;
        if (mesh.getNumLodLevels() > 0) {
            indices = mesh.getLodLevel(lod);
        } else {
            indices = mesh.getBuffer(Type.Index);
        }

        if (instanceData != null) {
            for (VertexBuffer vb : instanceData) {
                RGISetVertexAttrib(vb, null);
            }
        }

        for (VertexBuffer vb : mesh.getBufferList().getArray()) {
            if (vb.getBufferType() == Type.InterleavedData
                    || vb.getUsage() == Usage.CpuOnly // ignore cpu-only buffers
                    || vb.getBufferType() == Type.Index) {
                continue;
            }

            if (vb.getStride() == 0) {
                // not interleaved
                RGISetVertexAttrib(vb);
            } else {
                // interleaved
                RGISetVertexAttrib(vb, interleavedData);
            }
        }

        RGIClearVertexAttribs();

        if (indices != null) {
            RGIDrawTriangleList(indices, mesh, count);
        } else {
            RGIDrawTriangleArray(mesh.getMode(), count, mesh.getVertexCount());
        }
    }

    @Override
    public long RGIGetTextureHandle(Texture texture) {
        if (!caps.contains(Caps.BindlessTextures)) {
            throw new UnsupportedOperationException("Bindless textures unavailable");
        }
        int target = convertTextureType(texture.getType(), texture.getImage().getMultiSamples(), -1);
        int binding;
        switch (target) {
            case GL.GL_TEXTURE_2D:
                binding = 0x8069; // GL_TEXTURE_BINDING_2D
                break;
            case GL2.GL_TEXTURE_3D:
                binding = 0x806A; // GL_TEXTURE_BINDING_3D
                break;
            case GL.GL_TEXTURE_CUBE_MAP:
                binding = 0x8514; // GL_TEXTURE_BINDING_CUBE_MAP
                break;
            case GLExt.GL_TEXTURE_2D_ARRAY_EXT:
                binding = 0x8C1D; // GL_TEXTURE_BINDING_2D_ARRAY
                break;
            case GLExt.GL_TEXTURE_2D_MULTISAMPLE:
                binding = 0x9104; // GL_TEXTURE_BINDING_2D_MULTISAMPLE
                break;
            case GLExt.GL_TEXTURE_2D_MULTISAMPLE_ARRAY:
                binding = 0x9105; // GL_TEXTURE_BINDING_2D_MULTISAMPLE_ARRAY
                break;
            default:
                throw new RendererException("Unsupported texture target for a bindless handle: " + target);
        }
        // Creating a handle uploads and configures the texture. Unit zero may
        // already hold an ordinary sampler from this same draw due to budget fallback.
        int active = context.boundTextureUnit;
        if (active < 0) {
            active = getInteger(0x84E0) - GL.GL_TEXTURE0; // GL_ACTIVE_TEXTURE
        }
        if (active != 0) {
            gl.glActiveTexture(GL.GL_TEXTURE0);
        }
        context.boundTextureUnit = 0;
        int previous = getInteger(binding);
        WeakReference<Image> previousCache = context.boundTextures[0];
        try {
            RGISetTexture(0, texture);
            return gl4.glGetTextureHandle(texture.getImage().getId());
        } catch (TextureUnitException exception) {
            throw new RendererException(exception);
        } finally {
            gl.glBindTexture(target, previous);
            context.boundTextures[0] = previousCache;
            if (active != 0) {
                gl.glActiveTexture(GL.GL_TEXTURE0 + active);
                context.boundTextureUnit = active;
            }
        }
    }

    @Override
    public void RGISetTextureHandleResident(long handle, boolean resident) {
        if (!caps.contains(Caps.BindlessTextures)) {
            throw new UnsupportedOperationException("Bindless textures unavailable");
        }
        gl4.glTextureHandleResident(handle, resident);
    }


    @Override
    public void RGIRenderMeshIndirect(Mesh mesh, int lod, BufferObject commands, long byteOffset) {
        RGIRenderMeshIndirect(mesh, lod, commands, byteOffset, null);
    }

    @Override
    public void RGIRenderMeshIndirect(Mesh mesh, int lod, BufferObject commands, long byteOffset, VertexBuffer[] instanceData) {
        if (!caps.contains(Caps.OpenGL43) || gl4 == null) {
            throw new UnsupportedOperationException("Indirect rendering requires OpenGL 4.3");
        }
        if (commands == null || byteOffset < 0 || (byteOffset & 3) != 0
                || mesh.getMode() != Mode.Triangles || indirectCommands != null) {
            throw new IllegalArgumentException("Invalid indexed indirect draw");
        }
        VertexBuffer indices = mesh.getNumLodLevels() > 0 ? mesh.getLodLevel(lod) : mesh.getBuffer(Type.Index);
        if (indices == null) {
            throw new IllegalArgumentException("Indirect draw requires indices");
        }
        if (commands.isUpdateNeeded() || commands.getId() < 0) {
            RGIUpdateShaderStorageBufferObjectData(commands);
        }
        indirectCommands = commands;
        indirectOffset = byteOffset;
        gl.glBindBuffer(0x8F3F, commands.getId()); // GL_DRAW_INDIRECT_BUFFER
        try {
            RGIRenderMesh(mesh, lod, 1, instanceData);
        } finally {
            indirectCommands = null;
            gl.glBindBuffer(0x8F3F, 0);
        }
    }

    @Override
    public void RGIRenderMeshCompactedIndirect(Mesh mesh, BufferObject compacted,
            BufferObject count, BufferObject original, int maxDraws,
            VertexBuffer[] attributes, int[] sourceVertexCounts) {
        if (!caps.contains(Caps.IndirectDrawCount)) {
            RGIRenderMeshMultiDrawIndirect(mesh, original, 0, maxDraws, attributes, sourceVertexCounts);
            return;
        }
        if (indirectCommands != null) {
            throw new IllegalArgumentException("Nested indirect submission");
        }
        if (count.isUpdateNeeded()) {
            RGIUpdateShaderStorageBufferObjectData(count);
        }
        indirectCountBuffer = count;
        statisticsCommands = original;
        gl.glBindBuffer(0x80EE, count.getId()); // PARAMETER_BUFFER_ARB
        try {
            RGIRenderMeshMultiDrawIndirect(mesh, compacted, 0, maxDraws, attributes, sourceVertexCounts);
        } finally {
            indirectCountBuffer = null;
            statisticsCommands = null;
            gl.glBindBuffer(0x80EE, 0);
        }
    }

    @Override
    public void RGIRenderMeshMultiDrawIndirect(Mesh mesh, BufferObject commands, long byteOffset,
            int drawCount, VertexBuffer[] instanceData) {
        if (drawCount < 0 || indirectCommands != null) {
            throw new IllegalArgumentException("Invalid multi-draw count or nested submission");
        }
        if (drawCount == 0) {
            return;
        }
        indirectDrawCount = drawCount;
        try {
            RGIRenderMeshIndirect(mesh, 0, commands, byteOffset, instanceData);
        } finally {
            indirectDrawCount = 1;
        }
    }

    @Override
    public void RGIRenderMeshMultiDrawIndirect(Mesh mesh, BufferObject commands, long byteOffset,
            int drawCount, VertexBuffer[] instanceData, int[] sourceVertexCounts) {
        if (sourceVertexCounts != null && sourceVertexCounts.length != drawCount) {
            throw new IllegalArgumentException("One vertex count per command required");
        }
        if (indirectCommands != null) {
            throw new IllegalArgumentException("Nested indirect draw");
        }
        indirectVertexCounts = sourceVertexCounts;
        try {
            RGIRenderMeshMultiDrawIndirect(mesh, commands, byteOffset, drawCount, instanceData);
        } finally {
            indirectVertexCounts = null;
        }
    }

    @Override
    public void RGIRenderMesh(Mesh mesh, int lod, int count, VertexBuffer[] instanceData) {
        if (mesh.getVertexCount() == 0 || mesh.getTriangleCount() == 0 || count == 0) {
            return;
        }

        int instanceCount = Math.max(mesh.getInstanceCount(), count);
        if (instanceCount > 1 && !caps.contains(Caps.MeshInstancing)) {
            throw new RendererException("Mesh instancing is not supported by the video hardware");
        }

        if (mesh.getLineWidth() != 1f) {
            applyLineWidth(mesh.getLineWidth());
        }

        if (gl4 != null && mesh.getMode().equals(Mode.Patch)) {
            gl4.glPatchParameter(mesh.getPatchVertexCount());
        }
        if (indirectCommands == null) {
            statistics.onMeshDrawn(mesh, lod, instanceCount);
        } else {
            statistics.onIndirectMeshDrawn();
            if (statistics.isEnabled()) {
                if (indirectStatistics == null) {
                    indirectStatistics = new IndirectDrawStatistics(gl, gl3, glext, statistics);
                }
                RGIMemoryBarrier(0x200); // BUFFER_UPDATE: command writes must be visible to the GPU copy.
                indirectStatistics.recordRange(statisticsCommands == null ? indirectCommands.getId() : statisticsCommands.getId(), indirectOffset,
                        indirectDrawCount, mesh.getVertexCount(), indirectVertexCounts);
            }
        }
//        if (ctxCaps.GL_ARB_vertex_array_object){
//            renderMeshVertexArray(mesh, lod, count);
//        }else{
        renderMeshDefault(mesh, lod, instanceCount, instanceData);
//        }
    }

    @Override
    public void RGISetMainFrameBufferSrgb(boolean enableSrgb) {
        // Gamma correction
        if ((!caps.contains(Caps.SrgbWriteControl) || !caps.contains(Caps.Srgb)) && enableSrgb) {
            // Not supported, sorry.
            logger.warning("sRGB framebuffer is not supported " +
                    "by video hardware, but was requested.");

            mainFrameBufferSrgb = false;
            return;
        }

        mainFrameBufferSrgb = enableSrgb;
        if (context.boundFB == null && context.boundFBO == defaultFBO) {
            toggleFramebufferSrgb(null);
        }
    }

    @Override
    public void RGISetLinearizeSrgbImages(boolean linearize) {
        if (caps.contains(Caps.Srgb)) {
            linearizeSrgbImages = linearize;
        }
    }

    @Override
    public int[] RGIGenerateProfilingTasks(int numTasks) {
        if (!caps.contains(Caps.GpuTimerQuery)) {
            throw new RendererException("GPU timer queries are not supported by the current renderer");
        }
        IntBuffer ids = BufferUtils.createIntBuffer(numTasks);
        gl.glGenQueries(numTasks, ids);
        int[] tasks = BufferUtils.getIntArray(ids);
        for (int task : tasks) {
            profilingQueries.add(task);
        }
        return tasks;
    }

    @Override
    public void RGIDeleteProfilingTasks(int... taskIds) {
        for (int id : taskIds) {
            // Delete these during renderer cleanup, with the GL context still current.
            // Application/pipeline cleanup may run later on the LWJGL 2 display path.
            if (profilingQueries.remove(id)) {
                intBuf1.clear();
                intBuf1.put(id).flip();
                gl3.glDeleteQueries(intBuf1);
            }
        }
    }

    @Override
    public com.jme3.renderer.BufferReadback RGIRequestBufferReadback(BufferObject source, long offset, int size) {
        if (!caps.contains(Caps.OpenGL43)) {
            throw new UnsupportedOperationException("Asynchronous snapshots require OpenGL 4.3");
        }
        if (source == null || source.getId() < 0 || offset < 0 || size <= 0) {
            throw new IllegalArgumentException("Invalid GPU snapshot source/range");
        }
        RGIMemoryBarrier(0x200);
        GLBufferReadback request = new GLBufferReadback(gl, gl3, glext, source, offset, size,
                bufferReadbacks, () -> RGIMemoryBarrier(0x200));
        bufferReadbacks.add(request);
        return request;
    }

    @Override
    public void RGIStartProfiling(int taskId) {
        if (!caps.contains(Caps.GpuTimerQuery)) {
            throw new RendererException("GPU timer queries are not supported by the current renderer");
        }
        if (profilingActive) {
            throw new IllegalStateException("Elapsed-time queries cannot be nested");
        }
        gl.glBeginQuery(GL.GL_TIME_ELAPSED, taskId);
        profilingActive = true;
    }

    @Override
    public void RGIStopProfiling() {
        if (!caps.contains(Caps.GpuTimerQuery)) {
            throw new RendererException("GPU timer queries are not supported by the current renderer");
        }
        if (profilingActive) {
        gl.glEndQuery(GL.GL_TIME_ELAPSED);
            profilingActive = false;
        }
    }

    @Override
    public boolean RGIIsProfilingActive() {
        return profilingActive;
    }

    @Override
    public long RGIGetProfilingTime(int taskId) {
        if (!caps.contains(Caps.GpuTimerQuery)) {
            throw new RendererException("GPU timer queries are not supported by the current renderer");
        }
        return gl.glGetQueryObjectui64(taskId, GL.GL_QUERY_RESULT);
    }

    @Override
    public boolean RGIIsTaskResultAvailable(int taskId) {
        if (!caps.contains(Caps.GpuTimerQuery)) {
            throw new RendererException("GPU timer queries are not supported by the current renderer");
        }
        return gl.glGetQueryObjectiv(taskId, GL.GL_QUERY_RESULT_AVAILABLE) == 1;
    }

    @Override
    public boolean RGIIsGpuTimingDisjoint() {
        if (!caps.contains(Caps.GpuTimerQuery)) {
            throw new RendererException("GPU timer queries are not supported by the current renderer");
        }
        return gl.isGpuTimingDisjoint();
    }

    @Override
    public boolean RGIGetAlphaToCoverage() {
        if (caps.contains(Caps.Multisample)) {
            return gl.glIsEnabled(GLExt.GL_SAMPLE_ALPHA_TO_COVERAGE_ARB);

        }
        return false;
    }

    @Override
    public int RGIGetDefaultAnisotropicFilter() {
        return this.defaultAnisotropicFilter;
    }

    /**
     * Determine the maximum allowed width for lines.
     *
     * @return the maximum width (in pixels)
     */
    private float supportedLineWidth = Float.NaN;

    private void applyLineWidth(float requested) {
        // Old serialized assets can bypass RenderState's public validation.
        float width = Float.isFinite(requested) && requested >= 1f ? requested : 1f;
        if (width > 1f) {
            width = Math.min(width, RGIGetMaxLineWidth());
        }
        if (context.lineWidth != width) {
            gl.glLineWidth(width);
            context.lineWidth = width;
        }
    }

    @Override
    public float RGIGetMaxLineWidth() {
        if (!Float.isNaN(supportedLineWidth)) {
            return supportedLineWidth;
        }
        // Since neither JMonkeyEngine nor LWJGL ever enables GL_LINE_SMOOTH,
        // all lines are aliased, but just in case...
        assert !gl.glIsEnabled(GL.GL_LINE_SMOOTH);

        // When running with OpenGL 3.2+ core profile,
        // compatibility features such as multipixel lines aren't available.
        if (caps.contains(Caps.CoreProfile)) {
            supportedLineWidth = 1f;
            return supportedLineWidth;
        }

        floatBuf16.clear();
        gl.glGetFloat(GL.GL_ALIASED_LINE_WIDTH_RANGE, floatBuf16);
        float result = floatBuf16.get(1);

        supportedLineWidth = Float.isFinite(result) ? Math.max(1f, result) : 1f;
        return supportedLineWidth;
    }

    /**
     * Test whether images with the sRGB flag will be linearized when read by a
     * shader.
     *
     * @return true for linearization, false for no linearization
     */
    @Override
    public boolean RGIIsLinearizeSrgbImages() {
        return linearizeSrgbImages;
    }

    /**
     * Test whether colors rendered to the main framebuffer undergo
     * linear-to-sRGB conversion.
     *
     * @return true for conversion, false for no conversion
     */
    @Override
    public boolean RGIIsMainFrameBufferSrgb() {
        if (!caps.contains(Caps.Srgb) || !caps.contains(Caps.SrgbWriteControl)) {
            return false;
        } else {
            return mainFrameBufferSrgb;
        }
    }

    //TODO: How should the GL4 specific functionalities here be exposed? Via the renderer?
    public GL4 RGIGetGl4(){
        return gl4;
    }

    @Override
    public void RGIDeleteFence(RGIFence resource) {
        if (!(resource instanceof GLFence)) {
            throw new IllegalArgumentException("Fence does not belong to the OpenGL backend");
        }
        GLFence fence = (GLFence) resource;
        if(gl4 != null && fence.getId() != NativeObject.INVALID_ID){
            gl4.glDeleteSync(fence);
            objManager.unregisterObject(fence);
            fence.resetObject();
        }
    }

    @Override
    public void RGIRegisterNativeObject(NativeObject nativeObject) {
        objManager.registerObject(nativeObject);
    }

    /** Low-level wrappers must unregister their original name before resetting it. */
    static void unregisterDeletedNativeObject(Object renderer, NativeObject object) {
        if (renderer instanceof com.jme3.renderer.rgi.RGIRenderer) {
            com.jme3.renderer.rgi.RGIInterface backend =
                    ((com.jme3.renderer.rgi.RGIRenderer) renderer).getRGI();
            if (backend instanceof OpenGLDrv) {
                ((OpenGLDrv) backend).objManager.unregisterObject(object);
            }
        }
    }

    private OpenGLResourceCommands resourceCommands() {
        checkExplicitThread();
        if (resourceCommands == null) {
            if (!RGISupportsResourceCommands()) {
                throw RGICommands.RGIUnsupported();
            }
            resourceCommands = new OpenGLResourceCommands(this);
        }
        return resourceCommands;
    }

    Object resourceCommandGeneration() {
        checkExplicitThread();
        return explicitGeneration;
    }

    boolean ownsResourceCommandGeneration(Object generation) {
        return !explicitContextLost && explicitGeneration == generation;
    }

    @Override
    public RGIResourceRetention RGIGetResourceRetention() {
        checkExplicitThread();
        if (resourceCleanupPending) {
            throw new IllegalStateException("Finish resource cleanup before creating or registering new resources");
        }
        if (resourceRetention == null) {
            resourceRetention = new OpenGLResourceRetention(resourceThread, this::destroyResourceNow, this);
            resourceRetention.configureGpuTracking(this::gpuCompletionTracker, 256, 65_536);
        }
        return resourceRetention;
    }

    /** Registers at most 16 legacy owners; all share this device's finite completion tracker. */
    OpenGLResourceRetention createLegacyResourceRetention(OpenGLContextResourceOwner owner,
            Thread producer, int maximumVersions) {
        checkExplicitThread();
        checkResourceLifecycleIdle();
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(producer, "producer");
        if (resourceCleanupPending || legacyResourceOwners.containsKey(owner)
                || legacyResourceOwners.size() >= MAX_LEGACY_RESOURCE_OWNERS) {
            throw new IllegalStateException("Legacy resource owner is duplicate, unavailable, or exceeds its budget");
        }
        if (gpuCompletions != null) {
            gpuCompletions.checkCanAbandon();
        }
        OpenGLResourceRetention retention = new OpenGLResourceRetention(resourceThread,
                owner::destroyResource, this, producer, maximumVersions);
        retention.configureGpuTracking(this::gpuCompletionTracker, 256, 65_536);
        legacyResourceOwners.put(owner, new LegacyResourceOwner(owner, retention));
        return retention;
    }

    /** Closes one stopped producer's owner without closing other owners' completion tokens. */
    void closeLegacyResourceOwner(OpenGLContextResourceOwner owner) {
        checkExplicitThread();
        checkResourceLifecycleIdle();
        LegacyResourceOwner entry = legacyResourceOwners.get(Objects.requireNonNull(owner, "owner"));
        if (entry == null) {
            return;
        }
        resourceLifecycleOperation = true;
        try {
            entry.owner.checkCanClose();
            entry.retention.checkCanCloseGpuUses();
            if (gpuCompletions != null) {
                gpuCompletions.checkCanAbandon();
            }
            closeLegacyResourceOwner(entry);
        } finally {
            resourceLifecycleOperation = false;
        }
    }

    private void closeLegacyResourceOwner(LegacyResourceOwner entry) {
        entry.retention.sealForClose();
        entry.retention.retireCompletedGpuUses();
        entry.retention.requestClose();
        entry.retention.drain();
        entry.owner.closeResources();
        legacyResourceOwners.remove(entry.owner);
    }

    private void checkResourceLifecycleIdle() {
        if (resourceLifecycleOperation) {
            throw new IllegalStateException("Recursive device resource lifecycle operations are not allowed");
        }
    }

    private static Throwable appendResourceFailure(Throwable previous, Throwable next) {
        if (previous == null) {
            return next;
        }
        if (previous != next) {
            previous.addSuppressed(next);
        }
        return previous;
    }

    private static void throwResourceFailure(Throwable failure) {
        if (failure instanceof RuntimeException) {
            throw (RuntimeException) failure;
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
    }

    void registerRetainedResource(RGIResource resource, RGIResource... dependencies) {
        OpenGLResourceRetention retention = (OpenGLResourceRetention) RGIGetResourceRetention();
        for (RGIResource dependency : dependencies) {
            if (!retention.contains(dependency)) {
                // Direct compatibility use may refer to a legacy import. It cannot
                // acquire recorded ownership through this public-resource provider.
                return;
            }
        }
        retention.register(resource, dependencies);
    }

    private void drainRetiredResources() {
        if (resourceCommands == null || !resourceCommands.hasOpenPass()) {
            if (resourceRetention != null || !legacyResourceOwners.isEmpty()) {
                boolean previous = resourceLifecycleOperation;
                resourceLifecycleOperation = true;
                try {
                    if (resourceRetention != null) {
                        resourceRetention.drain();
                    }
                    for (LegacyResourceOwner entry : legacyResourceOwners.values()) {
                        entry.retention.drain();
                    }
                } finally {
                    resourceLifecycleOperation = previous;
                }
            }
        }
    }

    void updateRetainedResource(RGIResource resource, Runnable mutation) {
        ((OpenGLResourceRetention) RGIGetResourceRetention()).update(resource, mutation);
    }

    @Override
    public boolean RGISupportsResourceCommands() {
        return gl4 != null && caps.contains(Caps.OpenGL43);
    }

    @Override
    public void RGICloseResourceCommands() {
        // Empty pre-initialization cleanup has no explicit device ownership yet.
        if (resourceThread != null) {
            checkExplicitThread();
        }
        checkResourceLifecycleIdle();
        resourceLifecycleOperation = true;
        try {
            if (resourceRetention != null) {
                resourceRetention.checkCanCloseGpuUses();
            }
            for (LegacyResourceOwner entry : legacyResourceOwners.values()) {
                entry.owner.checkCanClose();
                entry.retention.checkCanCloseGpuUses();
            }
            if (gpuCompletions != null) {
                gpuCompletions.checkCanClose();
            }
            resourceCleanupPending = true;
            if (resourceRetention != null) {
                resourceRetention.sealForClose();
            }
            for (LegacyResourceOwner entry : legacyResourceOwners.values()) {
                entry.retention.sealForClose();
            }
            if (resourceRetention != null) {
                resourceRetention.retireCompletedGpuUses();
            }
            for (LegacyResourceOwner entry : legacyResourceOwners.values()) {
                entry.retention.retireCompletedGpuUses();
            }
            if (resourceRetention != null) {
                resourceRetention.requestClose();
            }
            for (LegacyResourceOwner entry : legacyResourceOwners.values()) {
                entry.retention.requestClose();
            }
            if (resourceCommands != null && resourceCommands.hasOpenPass()) {
                resourceCommands.RGIEndResourcePass();
            }
            for (LegacyResourceOwner entry : legacyResourceOwners.values().toArray(new LegacyResourceOwner[0])) {
                entry.retention.drain();
                entry.owner.closeResources();
                legacyResourceOwners.remove(entry.owner);
            }
            drainRetiredResources();
            // Public neutral handles own their allocations; compatibility imports do not.
            for (ExplicitHandle handle : ownedExplicitResources.toArray(new ExplicitHandle[0])) {
                destroyResourceNow(handle);
            }
            legacyProgramMirrors.clear();
            if (resourceCommands != null) {
                resourceCommands.closeNow();
                resourceCommands = null;
            }
            if (gpuCompletions != null) {
                gpuCompletions.close();
                gpuCompletions = null;
            }
            explicitSamplers = null;
            explicitSamplerCleanupPending = false;
            resourceRetention = null;
            resourceCleanupPending = false;
        } finally {
            resourceLifecycleOperation = false;
        }
    }

    @Override
    public RGIGpuCompletion RGISubmitGpuCompletion() {
        return gpuCompletionTracker().submit();
    }

    private OpenGLGpuCompletionTracker gpuCompletionTracker() {
        checkExplicitThread();
        checkResourceLifecycleIdle();
        if (resourceCleanupPending) {
            throw new IllegalStateException("Finish resource cleanup before submitting new GPU uses");
        }
        if (resourceCommands != null && resourceCommands.hasOpenPass()) {
            throw new IllegalStateException("End the resource pass before reserving or submitting GPU completion");
        }
        if (gl4 == null || !caps.contains(Caps.OpenGL43)) {
            throw new UnsupportedOperationException("GPU completion tokens require OpenGL 4.3");
        }
        if (gpuCompletions == null) {
            gpuCompletions = new OpenGLGpuCompletionTracker(resourceThread, gl4);
        }
        return gpuCompletions;
    }

    private OpenGLGpuCompletionTracker activeGpuCompletions() {
        checkExplicitThread();
        checkResourceLifecycleIdle();
        if (gpuCompletions == null) {
            throw new IllegalStateException("No GPU completion tokens belong to the current context generation");
        }
        return gpuCompletions;
    }

    @Override
    public RGIGpuCompletion.Status RGIPollGpuCompletion(RGIGpuCompletion completion) {
        return activeGpuCompletions().poll(completion);
    }

    @Override
    public RGIGpuCompletion.Status RGIWaitGpuCompletion(RGIGpuCompletion completion, long timeoutNanos) {
        return activeGpuCompletions().await(completion, timeoutNanos);
    }

    @Override
    public void RGIRetireGpuCompletion(RGIGpuCompletion completion) {
        checkResourceLifecycleIdle();
        OpenGLGpuCompletionTracker tracker = activeGpuCompletions();
        resourceLifecycleOperation = true;
        try {
            tracker.retire(completion);
            if (resourceRetention != null) {
                resourceRetention.completionRetired(completion);
            }
            for (LegacyResourceOwner entry : legacyResourceOwners.values()) {
                entry.retention.completionRetired(completion);
            }
        } finally {
            resourceLifecycleOperation = false;
        }
    }

    private OpenGLSamplerBindings explicitSamplers() {
        checkExplicitThread();
        if (gl4 == null || !caps.contains(Caps.OpenGL43)) {
            throw new UnsupportedOperationException("Explicit samplers require OpenGL 4.3");
        }
        if (explicitSamplers == null) {
            explicitSamplers = new OpenGLSamplerBindings(gl, context.boundTextures.length);
        }
        return explicitSamplers;
    }

    @Override
    public RGISampler RGICreateSamplerResource(RGISampler.Descriptor descriptor) {
        OpenGLSamplerBindings samplers = explicitSamplers();
        int id = samplers.create(descriptor);
        try {
            return ownExplicit(new ExplicitSampler(id, samplers));
        } catch (RuntimeException | Error failure) {
            try {
                samplers.delete(id);
            } catch (RuntimeException | Error cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    @Override
    public RGIBuffer RGICreateBufferResource(RGIBuffer.Descriptor descriptor, ByteBuffer data) {
        return resourceCommands().RGICreateBufferResource(descriptor, data);
    }

    @Override
    public long RGIGetBufferOffsetAlignment(RGIBuffer.Descriptor.Usage usage) {
        checkExplicitThread();
        if (gl4 == null || !caps.contains(Caps.OpenGL43)) {
            throw new UnsupportedOperationException("Explicit buffer ranges require OpenGL 4.3");
        }
        int property;
        if (usage == RGIBuffer.Descriptor.Usage.UNIFORM) {
            property = GL3.GL_UNIFORM_BUFFER_OFFSET_ALIGNMENT;
        } else if (usage == RGIBuffer.Descriptor.Usage.STORAGE) {
            property = GL4.GL_SHADER_STORAGE_BUFFER_OFFSET_ALIGNMENT;
        } else {
            throw new IllegalArgumentException("Expected UNIFORM or STORAGE buffer usage");
        }
        int value = getInteger(property);
        if (value <= 0) {
            throw new IllegalStateException("Invalid buffer offset alignment");
        }
        return value;
    }

    @Override
    public void RGIUpdateBufferResource(RGIBuffer buffer, long offset, ByteBuffer data) {
        resourceCommands().RGIUpdateBufferResource(buffer, offset, data);
    }

    @Override
    public RGITexture RGICreateTextureResource(RGITexture.Descriptor descriptor, ByteBuffer data) {
        return resourceCommands().RGICreateTextureResource(descriptor, data);
    }

    @Override
    public RGIRenderTarget RGICreateRenderTargetResource(RGIRenderTarget.Descriptor descriptor) {
        return resourceCommands().RGICreateRenderTargetResource(descriptor);
    }

    @Override
    public RGIPipeline RGICreatePipelineResource(RGIPipeline.Descriptor descriptor) {
        return resourceCommands().RGICreatePipelineResource(descriptor);
    }

    @Override
    public void RGIBeginResourcePass(RGIRenderTarget target, float red, float green, float blue, float alpha) {
        resourceCommands().RGIBeginResourcePass(target, red, green, blue, alpha);
    }

    @Override
    public void RGIBindPipelineResource(RGIPipeline pipeline) {
        resourceCommands().RGIBindPipelineResource(pipeline);
    }

    @Override
    public void RGIBindTextureResource(RGITexture texture) {
        resourceCommands().RGIBindTextureResource(texture);
    }

    @Override
    public void RGIBindVertexBufferResource(RGIBuffer buffer, long offset) {
        resourceCommands().RGIBindVertexBufferResource(buffer, offset);
    }

    @Override
    public void RGIBindIndexBufferResource(RGIBuffer buffer, long offset, RGIIndexType type) {
        resourceCommands().RGIBindIndexBufferResource(buffer, offset, type);
    }

    @Override
    public void RGIDrawIndexedResource(int indexCount, int instanceCount, int firstIndex, int baseVertex, int firstInstance) {
        resourceCommands().RGIDrawIndexedResource(indexCount, instanceCount, firstIndex, baseVertex, firstInstance);
    }

    @Override
    public void RGIEndResourcePass() {
        resourceCommands().RGIEndResourcePass();
        drainRetiredResources();
    }

    @Override
    public void RGITransitionResource(RGIRenderTarget target, RGIAccess access) {
        resourceCommands().RGITransitionResource(target, access);
    }

    @Override
    public void RGIReadRenderTargetResource(RGIRenderTarget target, ByteBuffer destination) {
        resourceCommands().RGIReadRenderTargetResource(target, destination);
    }

    @Override
    public void RGISubmitResourceCommands() {
        resourceCommands().RGISubmitResourceCommands();
        drainRetiredResources();
    }

    @Override
    public void RGIWaitResourceCommands() {
        resourceCommands().RGIWaitResourceCommands();
        drainRetiredResources();
    }

    @Override
    public void RGIDestroyResource(RGIResource resource) {
        checkExplicitThread();
        if (resourceRetention != null && resourceRetention.contains(resource)) {
            resourceRetention.requestDestroy(resource);
            drainRetiredResources();
        } else {
            destroyResourceNow(resource);
        }
    }

    private void destroyResourceNow(RGIResource resource) {
        if (resource instanceof ExplicitHandle) {
            checkExplicitThread();
            ExplicitHandle handle = explicitHandle(resource, ExplicitHandle.class);
            if (handle instanceof ExplicitProgram && ((ExplicitProgram) handle).ownedSource != null) {
                deleteOwnedShader(((ExplicitProgram) handle).ownedSource);
            } else if (handle instanceof ExplicitSampler) {
                ExplicitSampler sampler = (ExplicitSampler) handle;
                if (sampler.generation == explicitSamplers) {
                    explicitSamplers.delete(sampler.id);
                }
            } else if (handle instanceof FrozenLegacyBindings) {
                LegacyProgramMirror mirror = ((FrozenLegacyBindings) handle).mirror;
                if (mirror.bindings == 1) {
                    deleteOwnedShader(mirror.shader);
                    LegacyUniformSnapshot.releaseExecutionUniforms(mirror.uniforms);
                    for (List<LegacyProgramMirror> versions : legacyProgramMirrors.values()) {
                        versions.remove(mirror);
                    }
                }
                mirror.bindings--;
            }
            handle.destroyed = true;
            ownedExplicitResources.remove(handle);
            if (pendingState.pipeline == handle || pendingState.input == handle
                    || pendingState.bindings == handle
                    || pendingState.pipeline != null && pendingState.pipeline.program == handle
                    || pendingState.bindings instanceof ExplicitBindings
                    && ((ExplicitBindings) pendingState.bindings).program == handle) {
                pendingState.clear();
            }
            return;
        }
        resourceCommands().destroyResourceNow(resource);
    }

    private void deleteOwnedShader(Shader shader) {
        if (shader.getId() < 0) {
            return;
        }
        // invalidateState can clear the cache while leaving a native program current.
        if (getInteger(0x8B8D) == shader.getId()) { // GL_CURRENT_PROGRAM
            gl.glUseProgram(0);
            context.boundShaderProgram = 0;
            context.boundShader = null;
        }
        RGIDeleteShader(shader);
    }

    private abstract class ExplicitHandle implements RGIResource {
        final OpenGLDrv owner = OpenGLDrv.this;
        final Object generation = explicitGeneration;
        boolean destroyed;
    }

    private final class ExplicitProgram extends ExplicitHandle implements RGIShaderProgram, RGIShaderBindings {
        final WeakReference<Shader> source;
        final Shader ownedSource;
        ExplicitProgram(Shader shader, boolean owned) {
            source = new WeakReference<>(shader);
            ownedSource = owned ? shader : null;
        }
        Shader shader() {
            if (destroyed) {
                throw new IllegalStateException("Shader program was destroyed");
            }
            Shader shader = source.get();
            if (shader == null) {
                throw new IllegalStateException("The imported shader has been released");
            }
            return shader;
        }
    }

    private final class ExplicitPipeline extends ExplicitHandle implements RGIGraphicsPipeline {
        final ExplicitProgram program;
        final RenderState state;
        final Mode topology;
        final int patchVertices;
        final WeakReference<FrameBuffer> target;
        final int samples;
        RGIGraphicsPipeline.Descriptor descriptor;
        RGIVertexLayout.Attribute[] vertexLayout;
        Image.Format[] colorFormats;
        ExplicitPipeline(ExplicitProgram program, RenderState state, Mode topology,
                int patchVertices, FrameBuffer target, int samples) {
            this.program = program;
            this.state = state.clone();
            this.topology = topology;
            this.patchVertices = patchVertices;
            this.target = new WeakReference<>(target);
            this.samples = samples;
        }
    }

    private final class ExplicitSampler extends ExplicitHandle implements RGISampler {
        final int id;
        final OpenGLSamplerBindings generation;

        ExplicitSampler(int id, OpenGLSamplerBindings generation) {
            this.id = id;
            this.generation = generation;
        }
    }

    private final class ExplicitBindings extends ExplicitHandle implements RGIShaderBindings {
        final ExplicitProgram program;
        final RGIShaderBindings.Value[] values;
        final RGIShaderBindings.BufferBinding[] buffers;
        final OpenGLShaderBufferBindings ranges;
        final RGIShaderBindings.SampledTextureBinding[] sampledTextures;
        final RGIShaderBindings.StorageImageBinding[] images;
        ExplicitBindings(ExplicitProgram program, RGIShaderBindings.Value[] values,
                RGIShaderBindings.BufferBinding[] buffers, OpenGLShaderBufferBindings ranges,
                RGIShaderBindings.SampledTextureBinding[] sampledTextures, RGIShaderBindings.StorageImageBinding[] images) {
            this.program = program;
            this.values = values;
            this.buffers = buffers;
            this.ranges = ranges;
            this.sampledTextures = sampledTextures;
            this.images = images;
        }
    }

    private final class LegacyProgramMirror {
        final ExplicitProgram origin;
        final LegacyShaderSourceSnapshot source;
        final GLProgramReflection reflection;
        final Shader shader;
        final Uniform[] uniforms;
        int bindings;

        LegacyProgramMirror(ExplicitProgram origin, LegacyShaderSourceSnapshot source,
                GLProgramReflection reflection, Shader shader, Uniform[] uniforms) {
            this.origin = origin;
            this.source = source;
            this.reflection = reflection;
            this.shader = shader;
            this.uniforms = uniforms;
        }
    }

    private final class FrozenLegacyBindings extends ExplicitHandle implements RGIShaderBindings {
        final LegacyProgramMirror mirror;
        final LegacyUniformSnapshot uniforms;

        FrozenLegacyBindings(LegacyProgramMirror mirror, LegacyUniformSnapshot uniforms) {
            this.mirror = mirror;
            this.uniforms = uniforms;
        }
    }

    private final class ExplicitInput extends ExplicitHandle implements RGIVertexInput {
        final WeakReference<VertexBuffer[]> attributes;
        final WeakReference<VertexBuffer> interleaved;
        final WeakReference<VertexBuffer[]> instances;
        final WeakReference<VertexBuffer> indices;
        final RGIVertexInput.Descriptor descriptor;
        final RGIVertexInput.Attribute[] resourceAttributes;
        final VertexBuffer[] ownedAttributes;
        final VertexBuffer ownedIndices;
        ExplicitInput(VertexBuffer[] attributes, VertexBuffer interleaved,
                VertexBuffer[] instances, VertexBuffer indices) {
            this.attributes = new WeakReference<>(attributes);
            this.interleaved = new WeakReference<>(interleaved);
            this.instances = new WeakReference<>(instances);
            this.indices = new WeakReference<>(indices);
            descriptor = null;
            resourceAttributes = null;
            ownedAttributes = null;
            ownedIndices = null;
        }
        ExplicitInput(RGIVertexInput.Descriptor descriptor) {
            this.descriptor = descriptor;
            RGIVertexInput.Attribute[] layout = descriptor.RGIAttributes();
            validateInputDescription(descriptor, layout);
            resourceAttributes = layout;
            ownedAttributes = new VertexBuffer[layout.length];
            for (int i = 0; i < layout.length; i++) {
                RGIVertexInput.Attribute attribute = layout[i];
                VertexBuffer vb = new VertexBuffer(attribute.semantic);
                vb.setupData(Usage.Static, attribute.components, attribute.format, BufferUtils.createByteBuffer(0));
                vb.setStride(attribute.stride);
                vb.setOffset(attribute.offset);
                vb.setNormalized(attribute.normalized);
                vb.setInstanceSpan(attribute.instanceSpan);
                vb.setId(resourceCommands().bufferId(attribute.buffer));
                vb.clearUpdateNeeded();
                ownedAttributes[i] = vb;
            }
            ownedIndices = descriptor.indices == null ? null : new VertexBuffer(Type.Index);
            if (ownedIndices != null) {
                ownedIndices.setupData(Usage.Static, 1,
                        descriptor.indexType == RGIIndexType.UINT16 ? Format.UnsignedShort : Format.UnsignedInt,
                        BufferUtils.createByteBuffer(0));
                ownedIndices.setId(resourceCommands().bufferId(descriptor.indices));
                ownedIndices.clearUpdateNeeded();
            }
            attributes = new WeakReference<>(ownedAttributes);
            interleaved = new WeakReference<>(null);
            instances = new WeakReference<>(null);
            indices = new WeakReference<>(ownedIndices);
        }
    }

    private final class ExplicitBuffer extends ExplicitHandle implements RGIBuffer {
        final WeakReference<BufferObject> source;
        ExplicitBuffer(BufferObject source) {
            this.source = new WeakReference<>(source);
        }
        BufferObject buffer() {
            BufferObject buffer = source.get();
            if (buffer == null) {
                throw new IllegalStateException("The imported buffer has been released");
            }
            if (buffer.isUpdateNeeded() || buffer.getId() < 0) {
                RGIUpdateShaderStorageBufferObjectData(buffer);
            }
            return buffer;
        }
    }

    private final class OpenGLPendingState {
        ExplicitPipeline pipeline;
        RGIShaderBindings bindings;
        ExplicitInput input;
        float lineWidth = 1;
        void clear() {
            pipeline = null;
            bindings = null;
            input = null;
            lineWidth = 1;
        }
    }

    private <T extends ExplicitHandle> T explicitHandle(RGIResource value, Class<T> type) {
        if (!type.isInstance(value)) {
            throw new IllegalArgumentException("Resource is not an OpenGL command-context resource");
        }
        T handle = type.cast(value);
        if (handle.owner != this || handle.destroyed || handle.generation != explicitGeneration
                || explicitContextLost) {
            throw new IllegalArgumentException("Foreign or destroyed RGI resource");
        }
        return handle;
    }

    @Override
    public RGICommandContext RGIGetCommandContext() {
        return this;
    }

    private <T extends ExplicitHandle> T ownExplicit(T resource) {
        List<RGIResource> dependencies = new ArrayList<>();
        if (resource instanceof ExplicitPipeline) {
            dependencies.add(((ExplicitPipeline) resource).program);
        } else if (resource instanceof ExplicitBindings) {
            ExplicitBindings bindings = (ExplicitBindings) resource;
            dependencies.add(bindings.program);
            for (RGIShaderBindings.Value value : bindings.values) {
                if (value.value instanceof RGIResource) {
                    dependencies.add((RGIResource) value.value);
                }
            }
            for (RGIShaderBindings.BufferBinding buffer : bindings.buffers) {
                dependencies.add(buffer.buffer);
            }
            for (RGIShaderBindings.SampledTextureBinding sampled : bindings.sampledTextures) {
                dependencies.add(sampled.texture);
                dependencies.add(sampled.sampler);
            }
            for (RGIShaderBindings.StorageImageBinding image : bindings.images) {
                dependencies.add(image.texture);
            }
        } else if (resource instanceof ExplicitInput) {
            ExplicitInput input = (ExplicitInput) resource;
            for (RGIVertexInput.Attribute attribute : input.resourceAttributes) {
                dependencies.add(attribute.buffer);
            }
            if (input.descriptor.indices != null) {
                dependencies.add(input.descriptor.indices);
            }
        }
        registerRetainedResource(resource, dependencies.toArray(new RGIResource[0]));
        ownedExplicitResources.add(resource);
        return resource;
    }

    private void checkExplicitThread() {
        if (resourceThread != Thread.currentThread()) {
            throw new IllegalStateException("Explicit resources require the initialized render thread");
        }
        if (explicitContextLost) {
            throw new IllegalStateException("Cancel old CPU command lists and finish context reset first");
        }
    }

    @Override
    public RGIShaderProgram RGICreateShaderProgram(RGIShaderProgram.Descriptor descriptor) {
        checkExplicitThread();
        Shader shader = new Shader();
        try {
            for (RGIShaderProgram.Stage stage : descriptor.RGIStages()) {
                String source = RGIGlslSource.RGIForOpenGLBody(stage.source, stage.type == ShaderType.Vertex);
                shader.addSource(stage.type, "RGI/" + stage.type, source, stage.defines, stage.language);
            }
            RGIUpdateShaderData(shader);
            return ownExplicit(new ExplicitProgram(shader, true));
        } catch (RuntimeException | Error failure) {
            // Linking registers only a successfully built program. Failed stages may
            // not be attached yet, so delete the program and every allocated stage.
            if (shader.getId() > 0) {
                gl.glDeleteProgram(shader.getId());
                objManager.unregisterObject(shader);
            }
            for (ShaderSource source : shader.getSources()) {
                if (source.getId() > 0) {
                    gl.glDeleteShader(source.getId());
                    source.resetObject();
                }
            }
            shader.resetObject();
            throw failure;
        }
    }

    @Override
    public RGIGraphicsPipeline RGICreateGraphicsPipeline(RGIGraphicsPipeline.Descriptor descriptor) {
        checkExplicitThread();
        if (descriptor == null || descriptor.vertexLayout == null || descriptor.program == null) {
            throw new IllegalArgumentException("Explicit graphics pipelines require a program and vertex declaration");
        }
        ExplicitProgram program = explicitHandle(descriptor.program, ExplicitProgram.class);
        RGIVertexLayout.Attribute[] layout = descriptor.vertexLayout.RGIAttributes();
        validateVertexLayout(program.shader(), layout);
        Mode mode = mode(descriptor.topology);
        ExplicitPipeline pipeline = new ExplicitPipeline(program, descriptor.RGIRenderState(), mode,
                descriptor.patchVertices, null, descriptor.samples);
        pipeline.descriptor = descriptor;
        pipeline.vertexLayout = layout;
        pipeline.colorFormats = descriptor.RGIColorFormats();
        for (Image.Format format : pipeline.colorFormats) {
            if (format == null || format.isDepthFormat()) {
                throw new IllegalArgumentException("Invalid color attachment format");
            }
        }
        if (descriptor.depthFormat != null && !descriptor.depthFormat.isDepthFormat()) {
            throw new IllegalArgumentException("Invalid depth attachment format");
        }
        return ownExplicit(pipeline);
    }

    @Override
    public RGIVertexInput RGICreateVertexInput(RGIVertexInput.Descriptor descriptor) {
        checkExplicitThread();
        return ownExplicit(new ExplicitInput(descriptor));
    }

    /**
     * Creates numerical/2D texture bindings and, on OpenGL 4.3, explicit buffer
     * ranges. Every active block must have a range, even when the descriptor has
     * no ranges. Ranges require an owned program and participate in recorded
     * resource retention. Storage images use immutable StorageImageBinding views;
     * the public allocator currently supports level-zero RGBA8 image2D. UBO/SSBO values must use
     * {@link RGIShaderBindings.BufferBinding}, whose usage example describes
     * offsets, barriers and lifetime. Earlier GL versions keep value-only
     * bindings and reject ranges. Creation and execution require the GL thread.
     */
    @Override
    public RGIShaderBindings RGICreateShaderBindings(RGIShaderBindings.Descriptor descriptor) {
        checkExplicitThread();
        ExplicitProgram program = explicitHandle(descriptor.program, ExplicitProgram.class);
        RGIShaderBindings.Value[] values = descriptor.RGIValues();
        for (RGIShaderBindings.Value value : values) {
            if (value.type == VarType.UniformBufferObject || value.type == VarType.ShaderStorageBufferObject) {
                throw new IllegalArgumentException("Use BufferBinding for uniform/storage buffer ranges");
            }
            if (value.type.isImageType()) {
                throw new UnsupportedOperationException("Explicit image bindings are not implemented");
            }
            if (value.value instanceof RGIResource) {
                if (value.type != VarType.Texture2D || !(value.value instanceof RGITexture)) {
                    throw new UnsupportedOperationException("Only explicit 2D sampled textures are supported as values");
                }
                resourceCommands().sampledTexture((RGITexture) value.value);
            }
        }
        RGIShaderBindings.BufferBinding[] buffers = descriptor.RGIBufferBindings();
        RGIShaderBindings.SampledTextureBinding[] sampledTextures = descriptor.RGISampledTextures();
        RGIShaderBindings.StorageImageBinding[] images = descriptor.RGIImages();
        if (sampledTextures.length != 0) {
            validateSampledTextures(program, values, sampledTextures, images.length != 0);
        }
        if (images.length != 0) {
            validateImages(program, values, sampledTextures, images);
        }
        OpenGLShaderBufferBindings ranges = null;
        if (gl4 != null && caps.contains(Caps.OpenGL43)) {
            if (buffers.length != 0 && program.ownedSource == null) {
                throw new IllegalArgumentException("Buffer ranges require an owned immutable shader program");
            }
            RGIBuffer.Descriptor[] allocations = new RGIBuffer.Descriptor[buffers.length];
            int[] ids = new int[buffers.length];
            for (int i = 0; i < buffers.length; i++) {
                allocations[i] = resourceCommands().bufferDescriptor(buffers[i].buffer);
                ids[i] = resourceCommands().bufferId(buffers[i].buffer);
            }
            ranges = OpenGLShaderBufferBindings.create(gl4, program.shader().getId(), buffers, allocations, ids);
        } else if (buffers.length != 0) {
            throw new UnsupportedOperationException("Explicit buffer ranges require OpenGL 4.3");
        }
        // Earlier GL versions retain their existing value-only explicit path.
        return ownExplicit(new ExplicitBindings(program, values, buffers, ranges, sampledTextures, images));
    }

    private void validateImages(ExplicitProgram program, RGIShaderBindings.Value[] values,
            RGIShaderBindings.SampledTextureBinding[] sampled, RGIShaderBindings.StorageImageBinding[] images) {
        if (gl4 == null || !caps.contains(Caps.OpenGL43) || program.ownedSource == null) {
            throw new UnsupportedOperationException("Typed images require OpenGL 4.3 and an owned program");
        }
        Map<String, GLProgramReflection.UniformInfo> uniforms = new HashMap<>();
        for (GLProgramReflection.UniformInfo uniform : GLProgramReflection.capture(gl, program.shader().getId()).uniforms()) {
            if (uniform.type == 0x904D) { // GL_IMAGE_2D
                uniforms.put(uniform.name, uniform);
            }
        }
        if (images.length > context.boundTextures.length || images.length > getInteger(0x8F38)) { // GL_MAX_IMAGE_UNITS
            throw new IllegalArgumentException("Image bindings exceed device units");
        }
        Set<RGITexture> imageTextures = Collections.newSetFromMap(new IdentityHashMap<>());
        for (RGIShaderBindings.StorageImageBinding image : images) {
            GLProgramReflection.UniformInfo uniform = uniforms.remove(image.name);
            if (uniform == null || uniform.arraySize != 1 || uniform.location < 0
                    || image.level != 0 || image.layer > 0 || !imageTextures.add(image.texture)) {
                throw new IllegalArgumentException("Expected a level-zero scalar image2D: " + image.name);
            }
            resourceCommands().sampledTexture(image.texture);
            for (RGIShaderBindings.Value value : values) {
                if (image.name.equals(value.name) || value.value == image.texture) {
                    throw new IllegalArgumentException("Sampled/image alias in one binding is not supported");
                }
            }
            for (RGIShaderBindings.SampledTextureBinding texture : sampled) {
                if (image.name.equals(texture.name) || image.texture == texture.texture) {
                    throw new IllegalArgumentException("Sampled/image alias in one binding is not supported");
                }
            }
        }
        if (!uniforms.isEmpty()) {
            throw new IllegalArgumentException("Missing image binding: " + uniforms.keySet());
        }
    }

    private ExplicitSampler explicitSampler(RGISampler resource) {
        ExplicitSampler sampler = explicitHandle(resource, ExplicitSampler.class);
        if (sampler.generation != explicitSamplers) {
            throw new IllegalStateException("Sampler belongs to an abandoned context generation");
        }
        return sampler;
    }

    private void validateSampledTextures(ExplicitProgram program, RGIShaderBindings.Value[] values,
            RGIShaderBindings.SampledTextureBinding[] sampledTextures, boolean hasImages) {
        if (gl4 == null || !caps.contains(Caps.OpenGL43)) {
            throw new UnsupportedOperationException("Typed sampled textures require OpenGL 4.3");
        }
        if (program.ownedSource == null) {
            throw new IllegalArgumentException("Typed sampled textures require an owned immutable program");
        }
        GLProgramReflection layout = GLProgramReflection.capture(gl, program.shader().getId());
        Map<String, GLProgramReflection.UniformInfo> uniforms = new HashMap<>();
        for (GLProgramReflection.UniformInfo uniform : layout.uniforms()) {
            uniforms.put(uniform.name, uniform);
        }
        Set<Integer> locations = new HashSet<>();
        Set<String> sampledNames = new HashSet<>();
        int units = sampledTextures.length;
        for (RGIShaderBindings.Value value : values) {
            int location = gl.glGetUniformLocation(program.shader().getId(), value.name);
            if (location >= 0 && !locations.add(location)) {
                throw new IllegalArgumentException("Duplicate native uniform location: " + value.name);
            }
            if (value.value instanceof RGITexture) {
                validateSamplerUniform(uniforms.get(value.name), value.name);
                sampledNames.add(value.name);
                units++;
            }
        }
        for (RGIShaderBindings.SampledTextureBinding sampled : sampledTextures) {
            GLProgramReflection.UniformInfo uniform = uniforms.get(sampled.name);
            validateSamplerUniform(uniform, sampled.name);
            if (!locations.add(uniform.location)) {
                throw new IllegalArgumentException("Duplicate native sampler location: " + sampled.name);
            }
            resourceCommands().sampledTexture(sampled.texture);
            explicitSampler(sampled.sampler);
            sampledNames.add(sampled.name);
        }
        if (units > context.boundTextures.length) {
            throw new IllegalArgumentException("Sampled bindings exceed the texture-unit capacity");
        }
        for (GLProgramReflection.UniformInfo uniform : layout.uniforms()) {
            if (uniform.isBlockMember()) {
                continue;
            }
            switch (uniform.type) {
                case 0x8B5E: // GL_SAMPLER_2D
                    if (!sampledNames.contains(uniform.name)) {
                        throw new IllegalArgumentException("Missing sampled texture: " + uniform.name);
                    }
                    break;
                case 0x1406: // GL_FLOAT
                case 0x1404: // GL_INT
                case 0x8B56: // GL_BOOL
                case 0x8B50: // GL_FLOAT_VEC2
                case 0x8B51: // GL_FLOAT_VEC3
                case 0x8B52: // GL_FLOAT_VEC4
                case 0x8B5B: // GL_FLOAT_MAT3
                case 0x8B5C: // GL_FLOAT_MAT4
                    break;
                case 0x904D: // GL_IMAGE_2D, checked by validateImages
                    if (!hasImages) {
                        throw new IllegalArgumentException("Missing image binding: " + uniform.name);
                    }
                    break;
                default:
                    throw new UnsupportedOperationException("Unsupported active uniform in sampled bindings: "
                            + uniform.name + " (GL type " + uniform.type + ")");
            }
        }
    }

    private static void validateSamplerUniform(GLProgramReflection.UniformInfo uniform, String name) {
        if (uniform == null || uniform.type != 0x8B5E || uniform.arraySize != 1
                || uniform.location < 0 || uniform.isBlockMember() || uniform.name.indexOf('[') >= 0) {
            throw new IllegalArgumentException("An active non-array sampler2D uniform is required: " + name);
        }
    }

    private void validateVertexLayout(Shader shader, RGIVertexLayout.Attribute[] attributes) {
        Set<Integer> locations = new HashSet<>();
        EnumSet<Type> semantics = EnumSet.noneOf(Type.class);
        for (RGIVertexLayout.Attribute attribute : attributes) {
            int elementBytes = attribute.components * attribute.format.getComponentSize();
            if (attribute.components > 4 || attribute.offset % attribute.format.getComponentSize() != 0
                    || attribute.stride != 0 && (attribute.stride < attribute.offset + elementBytes
                    || attribute.stride % attribute.format.getComponentSize() != 0)
                    || !locations.add(attribute.location) || !semantics.add(attribute.semantic)) {
                throw new IllegalArgumentException("Invalid or duplicate vertex declaration");
            }
            int location = gl.glGetAttribLocation(shader.getId(), "in" + attribute.semantic.name());
            if (location != attribute.location) {
                throw new IllegalArgumentException("Vertex declaration does not match shader attribute locations");
            }
        }
    }

    private void validateInputDescription(RGIVertexInput.Descriptor descriptor, RGIVertexInput.Attribute[] attributes) {
        EnumSet<Type> semantics = EnumSet.noneOf(Type.class);
        for (RGIVertexInput.Attribute attribute : attributes) {
            RGIBuffer.Descriptor buffer = resourceCommands().bufferDescriptor(attribute.buffer);
            int bytes = attribute.components * attribute.format.getComponentSize();
            if (buffer.usage != RGIBuffer.Descriptor.Usage.VERTEX || attribute.components > 4
                    || attribute.offset % attribute.format.getComponentSize() != 0
                    || attribute.stride != 0 && (attribute.stride < bytes
                    || attribute.stride % attribute.format.getComponentSize() != 0)
                    || (long) attribute.offset + bytes > buffer.byteSize
                    || !semantics.add(attribute.semantic)) {
                throw new IllegalArgumentException("Invalid vertex buffer usage, format or range");
            }
        }
        if (descriptor.indices != null) {
            RGIBuffer.Descriptor index = resourceCommands().bufferDescriptor(descriptor.indices);
            int bytes = descriptor.indexType.byteSize;
            if (index.usage != RGIBuffer.Descriptor.Usage.INDEX || descriptor.indexOffset % bytes != 0
                    || descriptor.indexOffset > index.byteSize - bytes) {
                throw new IllegalArgumentException("Invalid index buffer usage, alignment or range");
            }
        }
    }

    private void validateExplicitDraw(ExplicitPipeline pipeline, ExplicitInput input) {
        if (input.descriptor == null) {
            throw new IllegalArgumentException("Explicit pipeline requires explicit vertex bindings");
        }
        FrameBuffer target = context.boundFB;
        if (target == null) {
            throw new UnsupportedOperationException("Explicit pipelines require an offscreen render target");
        }
        if (target.getNumColorTargets() != pipeline.colorFormats.length
                || Math.max(1, target.getSamples()) != pipeline.samples
                || (target.getDepthTarget() == null ? null : target.getDepthTarget().getFormat())
                != pipeline.descriptor.depthFormat) {
            throw new IllegalArgumentException("Graphics pipeline is incompatible with the bound render target");
        }
        for (int i = 0; i < pipeline.colorFormats.length; i++) {
            if (target.getColorTarget(i).getFormat() != pipeline.colorFormats[i]) {
                throw new IllegalArgumentException("Graphics pipeline color attachment format mismatch");
            }
        }
        RGIVertexInput.Attribute[] bound = input.resourceAttributes;
        RGIVertexLayout.Attribute[] expected = pipeline.vertexLayout;
        if (bound.length != expected.length) {
            throw new IllegalArgumentException("Vertex input does not match pipeline declaration");
        }
        for (int i = 0; i < expected.length; i++) {
            RGIVertexLayout.Attribute layout = expected[i];
            RGIVertexInput.Attribute actual = bound[i];
            if (layout.semantic != actual.semantic || layout.format != actual.format
                    || layout.components != actual.components || layout.stride != actual.stride
                    || layout.normalized != actual.normalized || layout.instanceSpan != actual.instanceSpan
                    || actual.offset < layout.offset) {
                throw new IllegalArgumentException("Vertex input does not match pipeline declaration");
            }
            for (int j = 0; j < i; j++) {
                if (expected[j].binding == layout.binding
                        && (bound[j].buffer != actual.buffer
                        || bound[j].offset - expected[j].offset != actual.offset - layout.offset)) {
                    throw new IllegalArgumentException("Attributes in one vertex stream require the same buffer and base offset");
                }
            }
        }
    }

    private void validateExplicitIndexRange(int firstIndex, int indexCount) {
        ExplicitInput input = pendingState.input;
        if (input != null && input.descriptor != null) {
            RGIVertexInput.Descriptor descriptor = input.descriptor;
            if (descriptor.indices == null) {
                throw new IllegalStateException("Indexed draw requires an index buffer");
            }
            long end = descriptor.indexOffset + ((long) firstIndex + indexCount) * descriptor.indexType.byteSize;
            if (end > resourceCommands().bufferDescriptor(descriptor.indices).byteSize) {
                throw new IllegalArgumentException("Indexed draw exceeds the index buffer capacity");
            }
        }
    }

    private static Mode mode(RGIGraphicsPipeline.Topology topology) {
        switch (topology) {
            case POINTS:
                return Mode.Points;
            case LINES:
                return Mode.Lines;
            case LINE_LOOP:
                return Mode.LineLoop;
            case LINE_STRIP:
                return Mode.LineStrip;
            case TRIANGLES:
                return Mode.Triangles;
            case TRIANGLE_FAN:
                return Mode.TriangleFan;
            case TRIANGLE_STRIP:
                return Mode.TriangleStrip;
            case PATCHES:
                return Mode.Patch;
            default:
                throw new IllegalArgumentException("Unsupported topology");
        }
    }

    @Override
    public RGIShaderProgram RGILegacyShader(Shader shader) {
        if (shader == null) {
            return null;
        }
        ExplicitProgram program = explicitPrograms.get(shader);
        if (program == null || program.destroyed) {
            program = new ExplicitProgram(shader, false);
            explicitPrograms.put(shader, program);
        }
        return program;
    }

    @Override
    public RGIShaderBindings RGILegacyShaderBindings(Shader shader) {
        return (RGIShaderBindings) RGILegacyShader(shader);
    }

    /** Current native shader, for package-local recording validation after Material rendering. */
    Shader currentLegacyShader() {
        checkExplicitThread();
        return context.boundShader;
    }

    /**
     * Captures a numerical-only legacy submission on the initialized GL thread.
     * The returned bindings own a separate program, compiled from identical
     * source text/defines/language and cached while bindings of that version live.
     * Native IDs, locations and Uniform instances are never borrowed from the
     * producer shader. Changes, deletion or relinking of that shader do not alter
     * these bindings. Destroy bindings with {@link #RGIDestroyResource(RGIResource)};
     * recorded retention defers deletion until their last submitted use ends.
     *
     * <p>This internal prototype needs OpenGL 4.3. Native reflection distinguishes
     * ordinary integer values from sampler/image bindings, and ignores optimized
     * out uniforms. Arrays must cover the linked program's complete active span;
     * short uploads cannot describe previously uploaded GPU tail values and fail.
     * Active samplers/images, bindless handles, buffer blocks, unsupported native
     * types and active uniforms without CPU values are explicitly rejected.
     * Reflection runs once per mirror version, never on ordinary drawing. It does not capture
     * textures, meshes, targets or render state, and is not the threaded legacy
     * Material path. Normal drawing continues to use RGILegacyShaderBindings.</p>
     *
     * <pre>{@code
     * // 第一步：正常绘制无纹理材质，完成几何变换和材质参数更新。
     * renderManager.renderGeometry(geometry);
     * Shader source = driver.currentLegacyShader();
     * // 第二步：仍在 GL 所在线程捕获数值；后续源材质修改不影响此快照。
     * RGIShaderBindings recorded = driver.captureLegacyUniforms(source);
     * // 第三步：绑定相同源 Shader 对应的 pipeline 和保持存活不变的 vertex input。
     * commands.RGISetGraphicsPipeline(pipeline);
     * commands.RGISetVertexInput(input);
     * commands.RGISetShaderBindings(recorded);
     * commands.RGIDrawIndexedPrimitive(0, indexCount, 0, 1, 0, vertexCount);
     * // 第四步：可直接恢复普通 Material 绘制；执行副本从未改写源参数或程序。
     * driver.RGIDestroyResource(recorded);
     * }</pre>
     */
    RGIShaderBindings captureLegacyUniforms(Shader shader) {
        checkExplicitThread();
        if (gl4 == null || !caps.contains(Caps.OpenGL43)) {
            throw new UnsupportedOperationException("Legacy uniform capture requires OpenGL 4.3");
        }
        if (shader == null) {
            throw new IllegalArgumentException("A legacy shader is required");
        }
        ExplicitProgram origin = (ExplicitProgram) RGILegacyShader(shader);
        List<LegacyProgramMirror> versions = legacyProgramMirrors.get(shader);
        if (versions != null) {
            for (LegacyProgramMirror mirror : versions) {
                if (mirror.origin == origin && mirror.source.matches(shader, linearizeSrgbImages)) {
                    LegacyUniformSnapshot captured = LegacyUniformSnapshot.captureActive(shader, mirror.reflection);
                    FrozenLegacyBindings bindings = ownExplicit(new FrozenLegacyBindings(mirror, captured));
                    mirror.bindings++;
                    return bindings;
                }
            }
        }

        LegacyShaderSourceSnapshot sources = new LegacyShaderSourceSnapshot(shader, linearizeSrgbImages);
        Shader executionShader = sources.createShader();
        boolean linked = false;
        Uniform[] executionUniforms = null;
        try {
            RGIUpdateShaderData(executionShader);
            linked = true;
            GLProgramReflection reflection = GLProgramReflection.capture(gl, executionShader.getId());
            LegacyUniformSnapshot captured = LegacyUniformSnapshot.captureActive(shader, reflection);
            executionUniforms = captured.createExecutionUniforms();
            for (int i = 0; i < executionUniforms.length; i++) {
                Uniform uniform = executionUniforms[i];
                uniform.setLocation(reflection.uniforms().get(i).location);
                executionShader.getUniformMap().put(uniform.getName(), uniform);
            }
            LegacyProgramMirror mirror = new LegacyProgramMirror(origin, sources,
                    reflection, executionShader, executionUniforms);
            FrozenLegacyBindings bindings = ownExplicit(new FrozenLegacyBindings(mirror, captured));
            mirror.bindings = 1;
            if (versions == null) {
                versions = new ArrayList<>();
                legacyProgramMirrors.put(shader, versions);
            }
            versions.add(mirror);
            return bindings;
        } catch (RuntimeException | Error failure) {
            try {
                if (linked) {
                    deleteOwnedShader(executionShader);
                } else {
                    // Failed stages can exist without having been attached or registered.
                    if (executionShader.getId() > 0) {
                        gl.glDeleteProgram(executionShader.getId());
                        objManager.unregisterObject(executionShader);
                    }
                    for (ShaderSource source : executionShader.getSources()) {
                        if (source.getId() > 0) {
                            gl.glDeleteShader(source.getId());
                        }
                    }
                }
            } catch (RuntimeException | Error cleanup) {
                if (cleanup != failure) {
                    failure.addSuppressed(cleanup);
                }
            }
            try {
                LegacyUniformSnapshot.releaseExecutionUniforms(executionUniforms);
            } catch (RuntimeException | Error cleanup) {
                if (cleanup != failure) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
    }

    @Override
    public RGIGraphicsPipeline RGILegacyPipeline(Shader shader, RenderState state,
            Mode topology, int patchVertices, FrameBuffer target) {
        RenderState requested = state == null ? RenderState.DEFAULT : state;
        int samples = target == null ? 1 : Math.max(1, target.getSamples());
        List<ExplicitPipeline> pipelines = explicitPipelines.get(shader);
        if (pipelines == null) {
            pipelines = new ArrayList<>();
            explicitPipelines.put(shader, pipelines);
        }
        for (int i = 0; i < pipelines.size(); i++) {
            ExplicitPipeline candidate = pipelines.get(i);
            if (!candidate.destroyed && (candidate.program == null || !candidate.program.destroyed)
                    && candidate.topology == topology
                    && candidate.patchVertices == patchVertices && candidate.samples == samples
                    && candidate.target.get() == target && candidate.state.contentHashCode() == requested.contentHashCode()
                    && candidate.state.equals(requested)) {
                return candidate;
            }
        }
        ExplicitPipeline result = new ExplicitPipeline((ExplicitProgram) RGILegacyShader(shader),
                requested, topology, patchVertices, target, samples);
        // The adapter may change stencil/reference state every draw. Avoid retaining unbounded variants.
        if (pipelines.size() == 128) {
            pipelines.remove(0);
        }
        pipelines.add(result);
        return result;
    }

    @Override
    public RGIVertexInput RGILegacyVertexInput(VertexBuffer[] attributes, VertexBuffer interleaved,
            VertexBuffer[] instanceData, VertexBuffer indices) {
        List<ExplicitInput> inputs = explicitInputs.get(attributes);
        if (inputs == null) {
            inputs = new ArrayList<>();
            explicitInputs.put(attributes, inputs);
        }
        for (int i = 0; i < inputs.size(); i++) {
            ExplicitInput candidate = inputs.get(i);
            if (!candidate.destroyed && candidate.interleaved.get() == interleaved
                    && candidate.instances.get() == instanceData && candidate.indices.get() == indices) {
                return candidate;
            }
        }
        ExplicitInput input = new ExplicitInput(attributes, interleaved, instanceData, indices);
        if (inputs.size() == 32) {
            inputs.remove(0);
        }
        inputs.add(input);
        return input;
    }

    @Override
    public RGIBuffer RGILegacyBuffer(BufferObject buffer) {
        if (buffer == null) {
            return null;
        }
        ExplicitBuffer result = explicitBuffers.get(buffer);
        if (result == null || result.destroyed) {
            result = new ExplicitBuffer(buffer);
            explicitBuffers.put(buffer, result);
        }
        return result;
    }

    @Override
    public void RGILegacyDrawState(float lineWidth) {
        pendingState.lineWidth = lineWidth;
    }

    @Override
    public void RGISetGraphicsPipeline(RGIGraphicsPipeline pipeline) {
        pendingState.pipeline = explicitHandle(pipeline, ExplicitPipeline.class);
    }

    @Override
    public void RGISetShaderBindings(RGIShaderBindings bindings) {
        if (bindings != null) {
            explicitHandle(bindings, ExplicitHandle.class);
        }
        pendingState.bindings = bindings;
    }

    @Override
    public void RGISetVertexInput(RGIVertexInput input) {
        pendingState.input = explicitHandle(input, ExplicitInput.class);
    }

    private Uniform explicitUniform(Shader shader, String name) {
        // Low-level GLSL is not restricted to Material's m_/g_ naming convention.
        Uniform uniform = shader.getUniformMap().get(name);
        if (uniform == null) {
            uniform = new Uniform();
            uniform.setName(name);
            shader.getUniformMap().put(name, uniform);
        }
        return uniform;
    }

    private void setupDispatch() {
        if (pendingState.bindings instanceof ExplicitBindings) {
            ExplicitBindings bindings = explicitHandle(pendingState.bindings, ExplicitBindings.class);
            Shader shader = bindings.program.shader();
            if (bindings.ranges != null && !bindings.ranges.isEmpty()) {
                for (RGIShaderBindings.BufferBinding buffer : bindings.buffers) {
                    // Recorded dependencies preserve pending-deletion allocations;
                    // direct use after an unretained destruction must still fail.
                    resourceCommands().bufferId(buffer.buffer);
                }
                try {
                    bindings.ranges.bind(gl4);
                } finally {
                    Arrays.fill(context.boundBO, null);
                    Arrays.fill(context.boundSsbo, null);
                    gl.glBindBuffer(GL3.GL_UNIFORM_BUFFER, 0);
                    gl.glBindBuffer(GL4.GL_SHADER_STORAGE_BUFFER, 0);
                }
            }
            // Image upload/binding uses ordinary texture units internally.
            // Restore sampled bindings afterwards; image and sampler unit 0 coexist.
            for (int unit = 0; unit < bindings.images.length; unit++) {
                RGIShaderBindings.StorageImageBinding image = bindings.images[unit];
                try {
                    RGISetTextureImage(unit, new TextureImage(resourceCommands().sampledTexture(image.texture),
                            image.level, image.layer, image.access));
                } catch (TextureUnitException exception) {
                    throw new RendererException(exception);
                }
                explicitUniform(shader, image.name).setValue(VarType.Int, unit);
            }
            int textureUnit = 0;
            for (RGIShaderBindings.Value value : bindings.values) {
                if (value.value instanceof RGITexture) {
                    try {
                        RGISetTexture(textureUnit, resourceCommands().sampledTexture((RGITexture) value.value));
                    } catch (TextureUnitException exception) {
                        throw new RendererException(exception);
                    }
                    explicitUniform(shader, value.name).setValue(VarType.Int, textureUnit++);
                } else {
                    explicitUniform(shader, value.name).setValue(value.type, value.value);
                }
            }
            for (RGIShaderBindings.SampledTextureBinding sampled : bindings.sampledTextures) {
                ExplicitSampler sampler = explicitSampler(sampled.sampler);
                try {
                    RGISetTexture(textureUnit, resourceCommands().sampledTexture(sampled.texture));
                } catch (TextureUnitException exception) {
                    throw new RendererException(exception);
                }
                explicitSamplers.bind(textureUnit, sampler.id);
                explicitUniform(shader, sampled.name).setValue(VarType.Int, textureUnit++);
            }
            RGISetShader(shader);
        } else if (pendingState.bindings instanceof ExplicitProgram) {
            RGISetShader(explicitHandle(pendingState.bindings, ExplicitProgram.class).shader());
        } else if (pendingState.bindings instanceof FrozenLegacyBindings) {
            FrozenLegacyBindings bindings = explicitHandle(pendingState.bindings, FrozenLegacyBindings.class);
            bindings.uniforms.restoreExecutionUniforms(bindings.mirror.uniforms);
            RGISetShader(bindings.mirror.shader);
        }
    }

    private boolean prepareExplicitSamplers() {
        if (explicitSamplerCleanupPending) {
            // A failed native clear must not silently affect a later ordinary draw.
            clearExplicitSamplers(true);
        }
        return pendingState.bindings instanceof ExplicitBindings
                && ((ExplicitBindings) pendingState.bindings).sampledTextures.length != 0;
    }

    private void clearExplicitSamplers(boolean usedSamplers) {
        if (usedSamplers && explicitSamplers != null) {
            explicitSamplerCleanupPending = true;
            explicitSamplers.clear();
            explicitSamplerCleanupPending = false;
        }
    }

    private void finishExplicitSamplers(boolean usedSamplers, Throwable failure) {
        if (!usedSamplers) {
            return;
        }
        try {
            clearExplicitSamplers(true);
        } catch (RuntimeException | Error cleanup) {
            if (failure == null) {
                throw cleanup;
            }
            if (failure != cleanup) {
                failure.addSuppressed(cleanup);
            }
        }
    }

    private void setupDraw() {
        ExplicitPipeline pipeline = pendingState.pipeline;
        ExplicitInput input = pendingState.input;
        if (pipeline == null || input == null || pipeline.destroyed || input.destroyed) {
            throw new IllegalStateException("Bind a graphics pipeline and vertex input before drawing");
        }
        if (pipeline.descriptor != null) {
            validateExplicitDraw(pipeline, input);
        }
        ExplicitProgram boundProgram = pendingState.bindings instanceof ExplicitProgram
                ? (ExplicitProgram) pendingState.bindings
                : pendingState.bindings instanceof ExplicitBindings
                ? ((ExplicitBindings) pendingState.bindings).program
                : pendingState.bindings instanceof FrozenLegacyBindings
                ? ((FrozenLegacyBindings) pendingState.bindings).mirror.origin : null;
        if (pipeline.program != null && boundProgram != null && boundProgram != pipeline.program) {
            throw new IllegalStateException("Shader bindings must match the graphics pipeline");
        }
        RGIApplyRenderState(pipeline.state);
        if (pendingState.bindings == null && pipeline.program != null) {
            RGISetShader(pipeline.program.shader());
        } else {
            setupDispatch();
        }
        if (pendingState.lineWidth != 1f) {
            applyLineWidth(pendingState.lineWidth);
        }
        if (gl4 != null && pipeline.topology == Mode.Patch) {
            gl4.glPatchParameter(pipeline.patchVertices);
        }
        VertexBuffer interleaved = input.interleaved.get();
        if (interleaved != null && interleaved.isUpdateNeeded()) {
            RGIUpdateBufferData(interleaved);
        }
        VertexBuffer[] instances = input.instances.get();
        if (instances != null) {
            for (VertexBuffer attribute : instances) {
                RGISetVertexAttrib(attribute, null);
            }
        }
        VertexBuffer[] attributes = input.attributes.get();
        if (attributes == null) {
            throw new IllegalStateException("Imported vertex attributes have been released");
        }
        if (input.descriptor != null) {
            RGIVertexInput.Attribute[] layout = input.resourceAttributes;
            for (int i = 0; i < attributes.length; i++) {
                resourceCommands().bufferId(layout[i].buffer);
            }
        }
        for (VertexBuffer attribute : attributes) {
            if (attribute.getBufferType() == Type.InterleavedData
                    || attribute.getUsage() == Usage.CpuOnly || attribute.getBufferType() == Type.Index) {
                continue;
            }
            RGISetVertexAttrib(attribute, attribute.getStride() == 0 ? null : interleaved);
        }
        RGIClearVertexAttribs();
    }

    private VertexBuffer setupIndexBuffer() {
        ExplicitInput input = pendingState.input;
        VertexBuffer indices = input.indices.get();
        if (indices == null) {
            throw new IllegalStateException("Indexed draw requires an index buffer");
        }
        if (indices.isUpdateNeeded()) {
            RGIUpdateBufferData(indices);
        }
        if (input.descriptor != null) {
            resourceCommands().bufferId(input.descriptor.indices);
        }
        if (indices.getFormat() != Format.UnsignedByte && indices.getFormat() != Format.UnsignedShort
                && indices.getFormat() != Format.UnsignedInt) {
            throw new IllegalArgumentException("Indices must use an unsigned integer format");
        }
        if (indices.getFormat() == Format.UnsignedInt && !caps.contains(Caps.IntegerIndexBuffer)) {
            throw new RendererException("32-bit index buffers are not supported by the video hardware");
        }
        if (context.boundElementArrayVBO != indices.getId()) {
            gl.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, indices.getId());
            context.boundElementArrayVBO = indices.getId();
        }
        return indices;
    }

    private void setExplicitFirstInstance(int firstInstance) {
        ExplicitPipeline pipeline = pendingState.pipeline;
        if (pipeline != null && pipeline.program != null && pipeline.program.ownedSource != null) {
            explicitUniform(pipeline.program.ownedSource, "m_RGI_FirstInstance").setValue(VarType.Int, firstInstance);
        }
    }

    @Override
    public void RGIDrawPrimitive(int firstVertex, int vertexCount, int instanceCount) {
        if (firstVertex < 0 || vertexCount < 0 || instanceCount < 0) {
            throw new IllegalArgumentException("Invalid draw range");
        }
        if (vertexCount == 0 || instanceCount == 0) {
            return;
        }
        setExplicitFirstInstance(0);
        boolean usedSamplers = prepareExplicitSamplers();
        Throwable failure = null;
        try {
            setupDraw();
            int topology = RGIConvertElementMode(pendingState.pipeline.topology);
            if (instanceCount > 1) {
                if (!caps.contains(Caps.MeshInstancing)) {
                    throw new RendererException("Instancing unavailable");
                }
                glext.glDrawArraysInstancedARB(topology, firstVertex, vertexCount, instanceCount);
            } else {
                gl.glDrawArrays(topology, firstVertex, vertexCount);
            }
        } catch (RuntimeException | Error problem) {
            failure = problem;
            throw problem;
        } finally {
            finishExplicitSamplers(usedSamplers, failure);
        }
    }

    @Override
    public void RGIDrawIndexedPrimitive(int firstIndex, int indexCount, int baseVertex,
            int instanceCount, int firstInstance, int maxVertex) {
        if (firstIndex < 0 || indexCount < 0 || instanceCount < 0 || firstInstance < 0 || maxVertex < 0) {
            throw new IllegalArgumentException("Invalid indexed range");
        }
        if (indexCount == 0 || instanceCount == 0) {
            return;
        }
        validateExplicitIndexRange(firstIndex, indexCount);
        setExplicitFirstInstance(firstInstance);
        boolean usedSamplers = prepareExplicitSamplers();
        Throwable failure = null;
        try {
            setupDraw();
            VertexBuffer indices = setupIndexBuffer();
            int format = convertFormat(indices.getFormat());
            int topology = RGIConvertElementMode(pendingState.pipeline.topology);
            long offset = (long) firstIndex * indices.getFormat().getComponentSize();
            if (pendingState.input.descriptor != null) {
                offset += pendingState.input.descriptor.indexOffset;
            }
            if (baseVertex != 0 || firstInstance != 0) {
                if (gl4 == null || !caps.contains(Caps.OpenGL43)) {
                    throw new UnsupportedOperationException("Base vertex/instance requires indirect draw support");
                }
                if (explicitIndirectBuffer == 0) {
                    intBuf1.clear();
                    gl.glGenBuffers(intBuf1);
                    explicitIndirectBuffer = intBuf1.get(0);
                }
                explicitIndirectData.clear();
                explicitIndirectData.put(indexCount).put(instanceCount)
                        .put((int) (offset / indices.getFormat().getComponentSize()))
                        .put(baseVertex).put(firstInstance).flip();
                gl.glBindBuffer(0x8F3F, explicitIndirectBuffer);
                try {
                    gl.glBufferData(0x8F3F, explicitIndirectData, GL.GL_STREAM_DRAW);
                    gl4.glDrawElementsIndirect(topology, format, 0);
                } finally {
                    gl.glBindBuffer(0x8F3F, 0);
                }
            } else if (instanceCount > 1) {
                if (!caps.contains(Caps.MeshInstancing)) {
                    throw new RendererException("Instancing unavailable");
                }
                glext.glDrawElementsInstancedARB(topology, indexCount, format, offset, instanceCount);
            } else {
                gl.glDrawRangeElements(topology, 0, maxVertex, indexCount, format, offset);
            }
        } catch (RuntimeException | Error problem) {
            failure = problem;
            throw problem;
        } finally {
            finishExplicitSamplers(usedSamplers, failure);
        }
    }

    @Override
    public void RGIDrawIndexedIndirect(RGIBuffer commands, long byteOffset, int drawCount,
            RGIBuffer countBuffer, long countOffset, RGIBuffer statisticsSource,
            int[] sourceVertexCounts, int maxVertex) {
        if (gl4 == null || !caps.contains(Caps.OpenGL43)) {
            throw new UnsupportedOperationException("Indirect rendering requires OpenGL 4.3");
        }
        if (byteOffset < 0 || (byteOffset & 3) != 0 || drawCount < 0 || countOffset < 0
                || (countOffset & 3) != 0 || (sourceVertexCounts != null && sourceVertexCounts.length != drawCount)) {
            throw new IllegalArgumentException("Invalid indexed indirect range");
        }
        if (drawCount == 0) {
            return;
        }
        int source = indirectBufferId(commands, byteOffset, (long) drawCount * 20);
        int count = countBuffer == null ? 0 : indirectBufferId(countBuffer, countOffset, 4);
        if (count != 0 && !caps.contains(Caps.IndirectDrawCount)) {
            throw new UnsupportedOperationException("Indirect count unavailable");
        }
        // Recover sampler state before changing any indirect-buffer binding.
        boolean usedSamplers = prepareExplicitSamplers();
        statistics.onIndirectMeshDrawn();
        if (statistics.isEnabled()) {
            if (indirectStatistics == null) {
                indirectStatistics = new IndirectDrawStatistics(gl, gl3, glext, statistics);
            }
            int measured = statisticsSource == null ? source
                    : indirectBufferId(statisticsSource, byteOffset, (long) drawCount * 20);
            RGIMemoryBarrier(0x200);
            indirectStatistics.recordRange(measured, byteOffset, drawCount, maxVertex, sourceVertexCounts);
        }
        gl.glBindBuffer(0x8F3F, source);
        if (count != 0) {
            gl.glBindBuffer(0x80EE, count);
        }
        Throwable failure = null;
        try {
            setupDraw();
            VertexBuffer indices = setupIndexBuffer();
            int topology = RGIConvertElementMode(pendingState.pipeline.topology);
            int format = convertFormat(indices.getFormat());
            if (count != 0) {
                gl4.glMultiDrawElementsIndirectCount(topology, format, byteOffset, countOffset, drawCount, 20);
            } else if (drawCount > 1) {
                gl4.glMultiDrawElementsIndirect(topology, format, byteOffset, drawCount, 20);
            } else {
                gl4.glDrawElementsIndirect(topology, format, byteOffset);
            }
        } catch (RuntimeException | Error problem) {
            failure = problem;
            throw problem;
        } finally {
            try {
                finishExplicitSamplers(usedSamplers, failure);
            } finally {
                gl.glBindBuffer(0x8F3F, 0);
                if (count != 0) {
                    gl.glBindBuffer(0x80EE, 0);
                }
            }
        }
    }

    private int indirectBufferId(RGIBuffer handle, long offset, long bytes) {
        if (handle instanceof ExplicitBuffer) {
            // Legacy imports may wrap GPU-only storage with no CPU allocation.
            // Preserve that contract; only explicit allocations expose their size.
            BufferObject source = explicitHandle(handle, ExplicitBuffer.class).buffer();
            return source.getId();
        }
        RGIBuffer.Descriptor descriptor = resourceCommands().bufferDescriptor(handle);
        if (descriptor.usage != RGIBuffer.Descriptor.Usage.STORAGE) {
            throw new IllegalArgumentException("Explicit indirect commands require STORAGE usage");
        }
        if (offset < 0 || bytes < 0 || offset > descriptor.byteSize - bytes) {
            throw new IllegalArgumentException("Indirect command range exceeds buffer allocation");
        }
        return resourceCommands().bufferId(handle);
    }

    @Override
    public void RGIDispatch(int x, int y, int z) {
        if (pendingState.bindings == null) {
            throw new IllegalStateException("Bind shader parameters before dispatch");
        }
        boolean usedSamplers = prepareExplicitSamplers();
        Throwable failure = null;
        try {
            setupDispatch();
            RGIDispatchCompute(x, y, z);
        } catch (RuntimeException | Error problem) {
            failure = problem;
            throw problem;
        } finally {
            finishExplicitSamplers(usedSamplers, failure);
        }
    }

}
