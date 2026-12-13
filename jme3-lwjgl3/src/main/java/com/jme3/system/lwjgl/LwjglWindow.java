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
package com.jme3.system.lwjgl;

import com.jme3.app.Application;
import com.jme3.app.SimpleApplication;
import com.jme3.asset.AssetManager;
import com.jme3.input.JoyInput;
import com.jme3.input.KeyInput;
import com.jme3.input.MouseInput;
import com.jme3.input.TouchInput;
import com.jme3.input.lwjgl.SdlEventListener;
import com.jme3.input.lwjgl.SdlJoystickInput;
import com.jme3.input.lwjgl.SdlKeyInput;
import com.jme3.input.lwjgl.SdlMouseInput;
import com.jme3.material.Material;
import com.jme3.math.Vector2f;
import com.jme3.post.WorldSettings.DisplayOutput;
import com.jme3.post.WorldSettings.SdrOutput;
import com.jme3.renderer.Caps;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Limits;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.rgi.RGICustomPresent;
import com.jme3.renderer.rgi.RGIPresent;
import com.jme3.renderer.rgi.RGIPresentController;
import com.jme3.renderer.rgi.RGIPresentDriver;
import com.jme3.renderer.RendererException;
import com.jme3.renderer.opengl.GLRenderer;
import com.jme3.system.AppSettings;
import com.jme3.system.Displays;
import com.jme3.system.DisplayScaleUtils;
import com.jme3.system.JmeContext;
import com.jme3.system.JmeSystem;
import com.jme3.system.NanoTimer;
import com.jme3.system.NativeLibraries.LibraryInfo;
import com.jme3.system.NativeLibraryLoader;
import com.jme3.system.Platform;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.FrameBuffer.FrameBufferTarget;
import com.jme3.texture.Image;
import com.jme3.texture.Image.Format;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.ui.Picture;
import com.jme3.util.BufferUtils;
import com.jme3.util.SafeArrayList;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.lwjgl.Version;
import org.lwjgl.sdl.SDL;
import org.lwjgl.sdl.SDL_DisplayMode;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_Rect;
import org.lwjgl.sdl.SDL_Surface;
import org.lwjgl.sdl.SDLStdinc;
import org.lwjgl.system.Configuration;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.sdl.SDLError.*;
import static org.lwjgl.sdl.SDLEvents.*;
import static org.lwjgl.sdl.SDLHints.*;
import static org.lwjgl.sdl.SDLInit.*;
import static org.lwjgl.sdl.SDLPixels.*;
import static org.lwjgl.sdl.SDLProperties.SDL_GetBooleanProperty;
import static org.lwjgl.sdl.SDLSurface.*;
import static org.lwjgl.sdl.SDLStdinc.SDL_setenv_unsafe;
import static org.lwjgl.sdl.SDLVideo.*;
import static org.lwjgl.system.APIUtil.apiGetFunctionAddress;
import static org.lwjgl.system.JNI.invokePPZ;
import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * SDL3-backed window/context implementation for LWJGL 3.4+.
 *
 * @author Daniel Johansson
 * @author Riccardo Balbo
 */
public abstract class LwjglWindow extends LwjglContext implements Runnable, com.jme3.input.lwjgl.SdlInputHost {
    private static final String BLIT_MATERIAL = "Common/MatDefs/Blit/Blit.j3md";
    private static final long SDL_SET_WINDOW_FULLSCREEN_MODE = apiGetFunctionAddress(
            SDL.getLibrary(), "SDL_SetWindowFullscreenMode");
    private static final LibraryInfo angleEGL = new LibraryInfo("angleEGL")
            .addNativeVariant(Platform.Windows64, "native/angle/windows/x86_64/libEGL.dll", "libEGL.dll")
            .addNativeVariant(Platform.Windows_ARM64, "native/angle/windows/arm64/libEGL.dll", "libEGL.dll")
            .addNativeVariant(Platform.Linux64, "native/angle/linux/x86_64/libEGL.so", "libEGL.so")
            .addNativeVariant(Platform.Linux_ARM64, "native/angle/linux/arm64/libEGL.so", "libEGL.so")
            .addNativeVariant(Platform.MacOSX64, "native/angle/osx/x86_64/libEGL.dylib", "libEGL.dylib")
            .addNativeVariant(Platform.MacOSX_ARM64, "native/angle/osx/arm64/libEGL.dylib", "libEGL.dylib");


    private static final LibraryInfo angleGLESv2 = new LibraryInfo("angleGLESv2")
            .addNativeVariant(Platform.Windows64, "native/angle/windows/x86_64/libGLESv2.dll", "libGLESv2.dll")
            .addNativeVariant(Platform.Windows_ARM64, "native/angle/windows/arm64/libGLESv2.dll", "libGLESv2.dll")
            .addNativeVariant(Platform.Linux64, "native/angle/linux/x86_64/libGLESv2.so", "libGLESv2.so")
            .addNativeVariant(Platform.Linux_ARM64, "native/angle/linux/arm64/libGLESv2.so", "libGLESv2.so")
            .addNativeVariant(Platform.MacOSX64, "native/angle/osx/x86_64/libGLESv2.dylib", "libGLESv2.dylib")
            .addNativeVariant(Platform.MacOSX_ARM64, "native/angle/osx/arm64/libGLESv2.dylib", "libGLESv2.dylib");


    private static final LibraryInfo d3dcompiler_47 = new LibraryInfo("d3dcompiler_47")
            .addNativeVariant(Platform.Windows64, "native/d3dcompiler/windows/x86_64/d3dcompiler_47.dll")
            .addNativeVariant(Platform.Windows_ARM64, "native/d3dcompiler/windows/arm64/d3dcompiler_47.dll");

    static {
        disableNvidiaThreadedOptimizations();
        NativeLibraryLoader.registerNativeLibrary(angleEGL);
        NativeLibraryLoader.registerNativeLibrary(angleGLESv2);
        NativeLibraryLoader.registerNativeLibrary(d3dcompiler_47);
    }

    private static final Logger LOGGER = Logger.getLogger(LwjglWindow.class.getName());
    private static final int SDL_WINDOW_SUBSYSTEM_FLAGS = SDL_INIT_VIDEO | SDL_INIT_EVENTS;

    private static final EnumSet<JmeContext.Type> SUPPORTED_TYPES = EnumSet.of(
            JmeContext.Type.Display,
            JmeContext.Type.Canvas,
            JmeContext.Type.OffscreenSurface
    );

    private static final Map<String, Runnable> RENDER_CONFIGS = new HashMap<>();

    static {
        RENDER_CONFIGS.put(AppSettings.LWJGL_OPENGL32, () -> {
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 3);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 2);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_CORE);
        });
        RENDER_CONFIGS.put(AppSettings.LWJGL_OPENGL33, () -> {
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 3);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 3);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_CORE);
        });
        RENDER_CONFIGS.put(AppSettings.LWJGL_OPENGL40, () -> {
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 4);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 0);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_CORE);
        });
        RENDER_CONFIGS.put(AppSettings.LWJGL_OPENGL41, () -> {
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 4);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 1);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_CORE);
        });
        RENDER_CONFIGS.put(AppSettings.LWJGL_OPENGL42, () -> {
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 4);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 2);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_CORE);
        });
        RENDER_CONFIGS.put(AppSettings.LWJGL_OPENGL43, () -> {
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 4);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 3);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_CORE);
        });
        RENDER_CONFIGS.put(AppSettings.LWJGL_OPENGL44, () -> {
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 4);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 4);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_CORE);
        });
        RENDER_CONFIGS.put(AppSettings.LWJGL_OPENGL45, () -> {
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 4);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 5);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_CORE);
        });
        RENDER_CONFIGS.put(AppSettings.ANGLE_GLES3, () -> {
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 3);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 0);
            SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_ES);
        });
    }

    protected final AtomicBoolean needClose = new AtomicBoolean(false);
    protected final AtomicBoolean needRestart = new AtomicBoolean(false);

    private final JmeContext.Type type;
    private final SafeArrayList<WindowSizeListener> windowSizeListeners = new SafeArrayList<>(WindowSizeListener.class);
    private final SafeArrayList<SdlEventListener> sdlEventListeners = new SafeArrayList<>(SdlEventListener.class);
    private final AtomicBoolean windowCloseRequested = new AtomicBoolean(false);

    private Thread mainThread;
    private Thread rgiGameThread;
    private volatile com.jme3.renderer.Renderer rgiProducerRenderer;
    private volatile com.jme3.renderer.opengl.OpenGLRecordingStream rgiStream;
    private AppSettings rgiApplicationSettings;
    private volatile boolean rgiProducerStopped;
    private volatile Throwable rgiFailure;
    private final java.util.concurrent.atomic.AtomicReference<int[]> rgiResize = new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicReference<Boolean> rgiFocus = new java.util.concurrent.atomic.AtomicReference<>();
    private int rgiOutputWidth;
    private int rgiOutputHeight;

    private long display = 0L;
    private long window = NULL;
    private long glContext = NULL;
    private int windowId;
    protected int frameRateLimit = -1;

    protected boolean wasActive = false;
    protected boolean autoFlush = true;
    protected boolean allowSwapBuffers = false;

    // state maintained by updateSizes()
    private int logicalWidth = 1;
    private int logicalHeight = 1;
    private int windowWidth = 1;
    private int windowHeight = 1;
    private int framebufferWidth = 1;
    private int framebufferHeight = 1;
    private int oldFramebufferWidth;
    private int oldFramebufferHeight;
    private int oldLogicalWidth;
    private int oldLogicalHeight;
    private final Vector2f displayScale = new Vector2f(1, 1);
    private Material blitMaterial;
    private boolean blitShaderSrgb;
    private boolean blitDither;
    private SdlScRgbPresentation hdrPresentation;
    private boolean hdrPresentationFailed;
    private RGIPresentController rgiPresent;
    private RGICustomPresent restartCustomPresent;
    private boolean hdrPresentPending;
    private int presentationSyncInterval;
    private volatile boolean hdrDisplayOutputActive;
    private Picture blitGeometry;
    private final Camera blitCamera = new Camera(1, 1);
    private FrameBuffer blitFramebuffer;
    private FrameBuffer blitResolveFramebuffer;
    // Cache the request, since a hardware fallback can use fewer samples.
    private int blitRequestedSamples;
    private Texture2D blitColorTexture;
    private boolean blitFramebufferDirty;
    private Format reportedCompositionFormat;
    private boolean blitFramebufferTextureMultisampleWarningIssued;
    private boolean blitFramebufferResolveWarningIssued;
    private boolean windowStateChangedSinceLastSwap;
    private boolean windowSizeUpdatePending;
    private final LwjglFrameTimingRecorder frameTiming = new LwjglFrameTimingRecorder();

    @Override
    public RGIPresent getRGIPresent() {
        return rgiPresent;
    }

    /** Initializes only on the thread owning this native GL context. */
    protected final void initializePresentation() {
        if (type == Type.OffscreenSurface) {
            presentationSyncInterval = settings.isVSync() ? 1 : 0;
            return;
        }
        if (rgiPresent != null) {
            return;
        }
        presentationSyncInterval = settings.isVSync() ? 1 : 0;
        RGIOpenGLPresentAccess access = new RGIOpenGLPresentAccess() {
            @Override
            public long getSdlWindow() {
                return window;
            }

            @Override
            public long getGlContext() {
                return glContext;
            }
        };
        rgiPresent = new RGIPresentController(new RGIPresentDriver() {
            @Override
            public int getSyncInterval() {
                return settings.isVSync() ? 1 : 0;
            }

            @Override
            public FrameBuffer getSourceFrameBuffer() {
                return blitResolveFramebuffer != null ? blitResolveFramebuffer : blitFramebuffer;
            }

            @Override
            public <T> T getNativeAccess(Class<T> type) {
                return type == RGIOpenGLPresentAccess.class && window != NULL ? type.cast(access) : null;
            }

            @Override
            public boolean present(int syncInterval) {
                return presentNativeFrame(syncInterval);
            }

            @Override
            public void awaitIdle() {
                if (useAngle) {
                    org.lwjgl.opengles.GLES20.glFinish();
                } else {
                    org.lwjgl.opengl.GL11.glFinish();
                }
            }

            @Override
            public void advanceBackbuffer() {
                // GL has no separately acquired host backbuffer index to advance.
            }

            @Override
            public void close() {
                // Native context/window ownership remains with LwjglWindow.
            }
        }, new RGIPresent.Surface(RGIPresent.Backend.OPENGL, getFramebufferWidth(), getFramebufferHeight(),
                RGIPresent.ColorEncoding.SRGB, 0));
        RGICustomPresent restore = restartCustomPresent;
        restartCustomPresent = null;
        if (restore != null) {
            rgiPresent.setCustomPresent(restore);
        }
    }

    /** Native backend operation behind the shared presentation endpoint. */
    protected boolean presentNativeFrame(int syncInterval) {
        if (hdrPresentPending) {
            if (syncInterval != (settings.isVSync() ? 1 : 0)) {
                throw new UnsupportedOperationException("This HDR presenter requires its configured sync interval");
            }
            hdrPresentation.present();
            return true;
        }
        if (syncInterval != presentationSyncInterval) {
            if (!SDL_GL_SetSwapInterval(syncInterval)) {
                throw new IllegalStateException("SDL_GL_SetSwapInterval failed: " + SDL_GetError());
            }
            presentationSyncInterval = syncInterval;
        }
        long swapStart = frameTiming.startSegment();
        boolean swapped;
        try {
            swapped = SDL_GL_SwapWindow(window);
        } finally {
            frameTiming.endSegment(LwjglFrameTiming.Phase.SWAP, swapStart);
        }
        if (!swapped) {
            String error = SDL_GetError();
            pollEvents(true);
            if (!isTransientSwapFailure()) {
                throw new IllegalStateException("SDL_GL_SwapWindow failed: " + error);
            }
            LOGGER.log(Level.FINE, "Skipping transient SDL_GL_SwapWindow failure: {0}", error);
        } else {
            windowStateChangedSinceLastSwap = false;
        }
        return swapped;
    }

    /** Call on the render thread after native resize; never from an AWT component listener. */
    protected final void updatePresentationSurface(boolean hdr) {
        if (rgiPresent == null) {
            return;
        }
        RGIPresent.Surface previous = rgiPresent.getSurface();
        RGIPresent.ColorEncoding encoding = hdr ? RGIPresent.ColorEncoding.SCRGB : RGIPresent.ColorEncoding.SRGB;
        int width = getFramebufferWidth();
        int height = getFramebufferHeight();
        if (previous.width == width && previous.height == height && previous.encoding == encoding) {
            return;
        }
        rgiPresent.surfaceChanging();
        rgiPresent.surfaceChanged(new RGIPresent.Surface(RGIPresent.Backend.OPENGL, width, height,
                encoding, previous.generation + 1));
    }

    protected final void preservePresentationForRestart() {
        if (rgiPresent != null) {
            restartCustomPresent = rgiPresent.getCustomPresent();
        }
        destroyPresentation();
    }

    protected final void destroyPresentation() {
        if (rgiPresent != null) {
            RGIPresentController previous = rgiPresent;
            rgiPresent = null;
            previous.close();
        }
    }

    /**
     * Enables optional elapsed-time diagnostics for the SDL window loop. Disabled
     * by default; disabled frames read no diagnostic clock and allocate no timing
     * objects. Changes may be made from any thread and apply at the next frame
     * boundary. Existing samples remain available when timing is disabled.
     *
     * <p>This measures wall time, including waits, not GPU rendering time. Canvas
     * implementations with their own AWT loop do not publish these SDL samples.
     * Initialization, context restart, teardown and incomplete frames are excluded.
     * Instrumented runs should be compared with equally instrumented baselines.</p>
     * <pre>{@code
     * // 第一步：仅对 LWJGL3 的 SDL 窗口启用；不修改 JmeContext 通用接口。
     * LwjglWindow window = (LwjglWindow) application.getContext();
     * if (!window.isFrameTimingSupported()) {
     *     throw new UnsupportedOperationException("SDL window timing is unavailable");
     * }
     * boolean previous = window.isFrameTimingEnabled();
     * window.setFrameTimingEnabled(true);
     * LwjglFrameTiming sample = new LwjglFrameTiming();
     * // 第二步：在后续 update 中读取上一个完整帧，复用 sample，按序号去重。
     * if (window.copyFrameTiming(sample)) {
     *     long sequence = sample.getSequence();
     *     long swapNanos = sample.getDurationNanos(LwjglFrameTiming.Phase.SWAP);
     *     long callbackNanos = sample.getDurationNanos(LwjglFrameTiming.Phase.APPLICATION);
     * }
     * // 第三步：采样结束恢复原开关；HDR 子项已包含在 FINAL_RESOLVE_BLIT 中。
     * window.setFrameTimingEnabled(previous);
     * }</pre>
     *
     * @param enabled true to measure complete subsequent SDL window frames
     */
    public void setFrameTimingEnabled(boolean enabled) {
        if (enabled && !isFrameTimingSupported()) {
            throw new UnsupportedOperationException("Frame timing requires the SDL window loop, not AWT Canvas");
        }
        frameTiming.setEnabled(enabled);
    }

    /** @return true for the SDL display/offscreen loop, false for the AWT Canvas loop */
    public boolean isFrameTimingSupported() {
        return type != Type.Canvas;
    }

    /** @return the requested setting; a running frame keeps its initial setting */
    public boolean isFrameTimingEnabled() {
        return frameTiming.isEnabled();
    }

    /**
     * Copies the latest completed measured frame into reusable caller storage.
     * May be called from any thread. It returns the previous complete frame while
     * the window is rendering a new one; samples are not a queue and may be skipped
     * by a slow consumer. A false result leaves the destination unchanged.
     *
     * @param destination caller-owned snapshot, not null
     * @return true if a completed measured frame exists
     */
    public boolean copyFrameTiming(LwjglFrameTiming destination) {
        if (!isFrameTimingSupported()) {
            throw new UnsupportedOperationException("Frame timing requires the SDL window loop, not AWT Canvas");
        }
        return frameTiming.copyTo(destination);
    }

    public LwjglWindow(final JmeContext.Type type) {
        if (!SUPPORTED_TYPES.contains(type)) {
            throw new IllegalArgumentException("Unsupported type '" + type.name() + "' provided");
        }
        this.type = type;
    }

    public void registerWindowSizeListener(WindowSizeListener listener) {
        windowSizeListeners.add(listener);
    }

    public void removeWindowSizeListener(WindowSizeListener listener) {
        windowSizeListeners.remove(listener);
    }

    public void registerSdlEventListener(SdlEventListener listener) {
        sdlEventListeners.add(listener);
    }

    public void removeSdlEventListener(SdlEventListener listener) {
        sdlEventListeners.remove(listener);
    }

    private static void disableNvidiaThreadedOptimizations() {
        if (SDL_setenv_unsafe("__GL_THREADED_OPTIMIZATIONS", "0", 1) != 0) {
            throw new IllegalStateException("Unable to disable NVIDIA OpenGL threaded optimizations: "
                    + SDL_GetError());
        }
    }

    @Override
    protected String getCurrentVideoDriver() {
        return "SDL " + SDL_GetCurrentVideoDriver();
    }

    @Override
    public JmeContext.Type getType() {
        return type;
    }

    @Override
    public void setTitle(final String title) {
        if (created.get() && window != NULL) {
            SDL_SetWindowTitle(window, title);
        }
    }

    @Override
    public void restart() {
        if (rgiStream != null) {
            throw new UnsupportedOperationException("Create a fresh context to restart the initial two-thread offscreen path");
        }
        if (created.get()) {
            needRestart.set(true);
        } else {
            LOGGER.warning("Display is not created, cannot restart window.");
        }
    }

    protected void createContext(final AppSettings settings) {
        disableNvidiaThreadedOptimizations();
        useAngle = AppSettings.ANGLE_GLES3.equals(settings.getRenderer());
        configureVideoDriverHints(settings);
        configureOpenGLDriverHints(settings);

        if (!SDL_InitSubSystem(SDL_WINDOW_SUBSYSTEM_FLAGS)) {
            throw new IllegalStateException("Unable to initialize SDL video subsystem: " + SDL_GetError());
        }

        SDL_SetHint(SDL_HINT_QUIT_ON_LAST_WINDOW_CLOSE, "0");
        SDL_GL_ResetAttributes();
        configureGLAttributes(settings);

        display = settings.isFullscreen() ? getDisplay(settings.getDisplay()) : SDL_GetPrimaryDisplay();
        SDL_DisplayMode videoMode = SDL_GetCurrentDisplayMode((int) display);

        int requestWidth = settings.getWindowWidth();
        int requestHeight = settings.getWindowHeight();
        if (requestWidth <= 0 || requestHeight <= 0) {
            if (videoMode != null) {
                requestWidth = videoMode.w();
                requestHeight = videoMode.h();
            } else {
                requestWidth = 1280;
                requestHeight = 720;
            }
        }

        int requestX;
        int requestY;
        if (settings.isFullscreen()) {
            int[] displayOrigin = getDisplayOrigin();
            requestX = displayOrigin[0];
            requestY = displayOrigin[1];
        } else {
            if (settings.getCenterWindow()) {
                requestX = SDL_WINDOWPOS_CENTERED_DISPLAY((int) display);
                requestY = SDL_WINDOWPOS_CENTERED_DISPLAY((int) display);
            } else {
                requestX = settings.getWindowXPosition();
                requestY = settings.getWindowYPosition();
            }
        }

        long windowFlags = SDL_WINDOW_OPENGL | SDL_WINDOW_HIDDEN;
        if (settings.isResizable()) {
            windowFlags |= SDL_WINDOW_RESIZABLE;
        }
        if (DisplayScaleUtils.requestsHighDensityFramebuffer(settings.getDisplayScaleMode())) {
            windowFlags |= SDL_WINDOW_HIGH_PIXEL_DENSITY;
        }
        window = SDL_CreateWindow(settings.getTitle(), requestWidth, requestHeight, windowFlags);
        if (window == NULL) {
            throw new RuntimeException("Failed to create SDL window: " + SDL_GetError());
        }

        windowId = SDL_GetWindowID(window);
        windowCloseRequested.set(false);
        SDL_SetWindowPosition(window, requestX, requestY);
        applyFullscreenMode(settings, requestWidth, requestHeight);

        glContext = SDL_GL_CreateContext(window);
        if (glContext == NULL) {
            throw new RuntimeException("Failed to create SDL GL context: " + SDL_GetError());
        }

        if (!SDL_GL_MakeCurrent(window, glContext)) {
            throw new RuntimeException("Failed to make SDL GL context current: " + SDL_GetError());
        }

        if (!SDL_GL_SetSwapInterval(settings.isVSync() ? 1 : 0)) {
            LOGGER.log(Level.WARNING, "Unable to set SDL swap interval: {0}", SDL_GetError());
        }

        setWindowIcon(settings);
        showWindow();

        // Some platforms report wrong initial scale until a couple of polls happen.
        for (int i = 0; i < 4; i++) {
            pollEvents(false);
        }

        allowSwapBuffers = settings.isSwapBuffers();

        updateSizes(false);
    }

    private void applyFullscreenMode(AppSettings settings, int width, int height) {
        if (!settings.isFullscreen()) {
            return;
        }

        if (AppSettings.FULLSCREEN_MODE_EXCLUSIVE_FULLSCREEN.equals(settings.getFullscreenMode())) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                SDL_DisplayMode fullscreenMode = SDL_DisplayMode.malloc(stack);
                float refreshRate = settings.getFrequency() > 0 ? settings.getFrequency() : 0f;
                boolean includeHighDensityModes = DisplayScaleUtils.requestsHighDensityFramebuffer(
                        settings.getDisplayScaleMode());
                if (!SDL_GetClosestFullscreenDisplayMode((int) display, width, height, refreshRate,
                        includeHighDensityModes, fullscreenMode)) {
                    throw new RuntimeException("Unable to find an SDL exclusive fullscreen mode for "
                            + width + "x" + height + "@" + refreshRate + "Hz: " + SDL_GetError());
                }
                if (!setWindowFullscreenMode(window, fullscreenMode.address())) {
                    throw new RuntimeException("Unable to set SDL exclusive fullscreen mode "
                            + fullscreenMode.w() + "x" + fullscreenMode.h() + "@"
                            + fullscreenMode.refresh_rate() + "Hz: " + SDL_GetError());
                }
            }
        } else if (!setWindowFullscreenMode(window, NULL)) {
            throw new RuntimeException("Unable to set SDL borderless fullscreen mode: " + SDL_GetError());
        }

        if (!SDL_SetWindowFullscreen(window, true)) {
            throw new RuntimeException("Unable to enter SDL fullscreen mode: " + SDL_GetError());
        }

        int actualDisplay = SDL_GetDisplayForWindow(window);
        LOGGER.log(Level.INFO, "Entered SDL {0} fullscreen on display {1} (requested display {2})",
                new Object[] {
                        AppSettings.FULLSCREEN_MODE_EXCLUSIVE_FULLSCREEN.equals(settings.getFullscreenMode())
                                ? "exclusive" : "borderless",
                        actualDisplay,
                        display
                });
    }

    private boolean setWindowFullscreenMode(long window, long mode) {
        return invokePPZ(window, mode, SDL_SET_WINDOW_FULLSCREEN_MODE);
    }

    private int[] getDisplayOrigin() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SDL_Rect bounds = SDL_Rect.malloc(stack);
            if (SDL_GetDisplayBounds((int) display, bounds)) {
                return new int[] { bounds.x(), bounds.y() };
            }
        }

        LOGGER.log(Level.WARNING, "Unable to query SDL display bounds for display {0}: {1}",
                new Object[] { display, SDL_GetError() });
        return new int[] {
                SDL_WINDOWPOS_UNDEFINED_DISPLAY((int) display),
                SDL_WINDOWPOS_UNDEFINED_DISPLAY((int) display)
        };
    }

    private void configureVideoDriverHints(AppSettings settings) {
        if (org.lwjgl.system.Platform.get() == org.lwjgl.system.Platform.LINUX) {
            if (settings.isX11PlatformPreferred()) {
                SDL_SetHint(SDL_HINT_VIDEO_DRIVER, "x11");
            } else if (JmeSystem.isWaylandSession()) {
                SDL_SetHint(SDL_HINT_VIDEO_DRIVER, "wayland");
            }
        }

        if (settings.isFullscreen()) {
            SDL_SetHint(SDL_HINT_VIDEO_WAYLAND_ALLOW_LIBDECOR, "0");
        } else {
            SDL_SetHint(SDL_HINT_VIDEO_WAYLAND_PREFER_LIBDECOR, "1");
        }
    }

    private void configureOpenGLDriverHints(AppSettings settings) {
        final boolean angleGles = AppSettings.ANGLE_GLES3.equals(settings.getRenderer());
        if (!angleGles) {
            resetAngleLibraries();
            if (org.lwjgl.system.Platform.get() == org.lwjgl.system.Platform.LINUX && !settings.isX11PlatformPreferred()) {
                SDL_SetHint(SDL_HINT_VIDEO_FORCE_EGL, "1");
            } else {
                SDL_ResetHint(SDL_HINT_VIDEO_FORCE_EGL);
            }
            return;
        }

        String angleEGLPath = null;
        String angleGLESv2Path = null;

        angleEGLPath = NativeLibraryLoader.loadNativeLibrary("angleEGL", true);
        angleGLESv2Path = NativeLibraryLoader.loadNativeLibrary("angleGLESv2", true);

        NativeLibraryLoader.loadNativeLibrary("d3dcompiler_47", false); // windows only

        Configuration.OPENGLES_LIBRARY_NAME.set(angleGLESv2Path);
        Configuration.EGL_LIBRARY_NAME.set(angleEGLPath);

        SDL_SetHint(SDL_HINT_EGL_LIBRARY, angleEGLPath);
        SDL_SetHint(SDL_HINT_OPENGL_LIBRARY, angleGLESv2Path);
        SDL_SetHint(SDL_HINT_OPENGL_ES_DRIVER, "1");
        SDL_SetHint(SDL_HINT_VIDEO_FORCE_EGL, "1");
    }

    private void resetAngleLibraries() {
        SDL_ResetHint(SDL_HINT_EGL_LIBRARY);
        SDL_ResetHint(SDL_HINT_OPENGL_LIBRARY);
        SDL_ResetHint(SDL_HINT_OPENGL_ES_DRIVER);
        Configuration.OPENGLES_LIBRARY_NAME.set(null);
        Configuration.EGL_LIBRARY_NAME.set(null);
    }

    private void configureGLAttributes(AppSettings settings) {
        final String renderer = settings.getRenderer();
        final boolean glesContext = AppSettings.ANGLE_GLES3.equals(renderer);
        RENDER_CONFIGS.getOrDefault(renderer, RENDER_CONFIGS.get(AppSettings.LWJGL_OPENGL32)).run();

        // SDL's video backend selects the EGL platform for its native display.

        int contextFlags = 0;
        if (settings.isGraphicsDebug()) {
            contextFlags |= SDL_GL_CONTEXT_DEBUG_FLAG;
        }
        if (!glesContext) {
            contextFlags |= SDL_GL_CONTEXT_FORWARD_COMPATIBLE_FLAG;
        }
        SDL_GL_SetAttribute(SDL_GL_CONTEXT_FLAGS, contextFlags);

        SDL_GL_SetAttribute(SDL_GL_DOUBLEBUFFER, 1);
        SDL_GL_SetAttribute(SDL_GL_DEPTH_SIZE, settings.getDepthBits());
        SDL_GL_SetAttribute(SDL_GL_STENCIL_SIZE, settings.getStencilBits());
        SDL_GL_SetAttribute(SDL_GL_ALPHA_SIZE, settings.getAlphaBits());
        SDL_GL_SetAttribute(SDL_GL_MULTISAMPLEBUFFERS, settings.getSamples() > 0 ? 1 : 0);
        SDL_GL_SetAttribute(SDL_GL_MULTISAMPLESAMPLES, Math.max(settings.getSamples(), 0));

        if (settings.getBitsPerPixel() == 24) {
            SDL_GL_SetAttribute(SDL_GL_RED_SIZE, 8);
            SDL_GL_SetAttribute(SDL_GL_GREEN_SIZE, 8);
            SDL_GL_SetAttribute(SDL_GL_BLUE_SIZE, 8);
        } else if (settings.getBitsPerPixel() == 16) {
            SDL_GL_SetAttribute(SDL_GL_RED_SIZE, 5);
            SDL_GL_SetAttribute(SDL_GL_GREEN_SIZE, 6);
            SDL_GL_SetAttribute(SDL_GL_BLUE_SIZE, 5);
        }

    }

    protected void updateSizes() {
        updateSizes(true);
    }

    private void updateSizes(boolean notifyListener) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer winW = stack.mallocInt(1);
            IntBuffer winH = stack.mallocInt(1);
            if (!SDL_GetWindowSize(window, winW, winH)) {
                return;
            }

            windowWidth = Math.max(winW.get(0), 16);
            windowHeight = Math.max(winH.get(0), 16);
            if (settings.getWindowWidth() != windowWidth || settings.getWindowHeight() != windowHeight) {
                settings.setWindowSize(windowWidth, windowHeight);
                if (notifyListener) {
                    for (WindowSizeListener wsListener : windowSizeListeners.getArray()) {
                        wsListener.onWindowSizeChanged(windowWidth, windowHeight);
                    }
                }
            }

            IntBuffer fbW = stack.mallocInt(1);
            IntBuffer fbH = stack.mallocInt(1);
            if (!SDL_GetWindowSizeInPixels(window, fbW, fbH)) {
                return;
            }

            framebufferWidth = Math.max(fbW.get(0), 16);
            framebufferHeight = Math.max(fbH.get(0), 16);
            updateScaleState(windowWidth, windowHeight, framebufferWidth, framebufferHeight);

            float mode = settings.getDisplayScaleMode();
            int[] logicalSize = DisplayScaleUtils.resolveLogicalSize(mode, windowWidth, windowHeight,
                    framebufferWidth, framebufferHeight, displayScale.x, displayScale.y);
            logicalWidth = logicalSize[0];
            logicalHeight = logicalSize[1];

            if (!notifyListener) {
                settings.setResolution(logicalWidth, logicalHeight);
                return;
            }

            if (logicalWidth != oldLogicalWidth || logicalHeight != oldLogicalHeight
                    || framebufferWidth != oldFramebufferWidth || framebufferHeight != oldFramebufferHeight) {
                settings.setResolution(logicalWidth, logicalHeight);
                if (rgiStream == null) {
                    updatePresentationSurface(hdrDisplayOutputActive);
                    listener.reshape(logicalWidth, logicalHeight, getRenderFramebufferWidth(), getRenderFramebufferHeight());
                    listener.reshape(logicalWidth, logicalHeight);
                } else {
                    rgiResize.set(new int[]{logicalWidth, logicalHeight, getRenderFramebufferWidth(), getRenderFramebufferHeight()});
                }
                oldLogicalWidth = logicalWidth;
                oldLogicalHeight = logicalHeight;
                oldFramebufferWidth = framebufferWidth;
                oldFramebufferHeight = framebufferHeight;
            }

        }
    }

    private void updateScaleState(int windowWidth, int windowHeight, int framebufferWidth, int framebufferHeight) {
        float density = DisplayScaleUtils.sanitizeScale(SDL_GetWindowPixelDensity(window));
        float scale = SDL_GetWindowDisplayScale(window);
        if (!Float.isFinite(scale) || scale <= 0f) {
            scale = density;
        }
        scale = DisplayScaleUtils.sanitizeScale(scale);
        displayScale.set(scale, scale);
    }

    protected void showWindow() {
        SDL_ShowWindow(window);
    }

    protected void setWindowIcon(final AppSettings settings) {
        final Object[] icons = settings.getIcons();
        if (icons == null || icons.length == 0) {
            return;
        }

        String driver = SDL_GetCurrentVideoDriver();
        if ("wayland".equalsIgnoreCase(driver)) {
            // Wayland compositors generally ignore custom icons.
            return;
        }

        BufferedImage image = (BufferedImage) icons[0];
        SDL_Surface surface = imageToSdlSurface(image);
        if (surface != null) {
            SDL_SetWindowIcon(window, surface);
            SDL_DestroySurface(surface);
        }
    }

    private SDL_Surface imageToSdlSurface(BufferedImage image) {
        if (image.getType() != BufferedImage.TYPE_INT_ARGB_PRE) {
            BufferedImage convertedImage = new BufferedImage(
                    image.getWidth(),
                    image.getHeight(),
                    BufferedImage.TYPE_INT_ARGB_PRE
            );
            Graphics2D graphics = convertedImage.createGraphics();
            graphics.drawImage(image, 0, 0, image.getWidth(), image.getHeight(), null);
            graphics.dispose();
            image = convertedImage;
        }

        ByteBuffer buffer = BufferUtils.createByteBuffer(image.getWidth() * image.getHeight() * 4);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int color = image.getRGB(x, y);
                buffer.put((byte) ((color >> 16) & 0xFF));
                buffer.put((byte) ((color >> 8) & 0xFF));
                buffer.put((byte) (color & 0xFF));
                buffer.put((byte) ((color >> 24) & 0xFF));
            }
        }
        buffer.flip();
        return SDL_CreateSurfaceFrom(image.getWidth(), image.getHeight(), SDL_PIXELFORMAT_RGBA32, buffer,
                image.getWidth() * 4);
    }

    protected void destroyContext() {
        Throwable failure = null;
        try {
            destroyPresentation();
        } catch (RuntimeException | Error problem) {
            failure = problem;
        }
        try {
            destroyHdrPresentation();
            hdrPresentationFailed = false;
            destroyBlitFramebufferResources();
            if (renderer != null) {
                renderer.cleanup();
            }
        } catch (RuntimeException | Error ex) {
            if (failure == null) {
                failure = ex;
            } else if (failure != ex) {
                failure.addSuppressed(ex);
            }
        }

        try {
            if (glContext != NULL) {
                destroyContextWithDebugCallback(() -> {
                    if (!SDL_GL_DestroyContext(glContext)) {
                        throw new IllegalStateException("Failed to destroy SDL GL context: " + SDL_GetError());
                    }
                    glContext = NULL;
                });
            }
        } catch (RuntimeException | Error ex) {
            if (failure == null) {
                failure = ex;
            } else {
                failure.addSuppressed(ex);
            }
        }

        try {
            if (window != NULL) {
                SDL_DestroyWindow(window);
                window = NULL;
                windowId = 0;
            }
            oldFramebufferWidth = 0;
            oldFramebufferHeight = 0;
            oldLogicalWidth = 0;
            oldLogicalHeight = 0;
        } catch (RuntimeException | Error ex) {
            if (failure == null) {
                failure = ex;
            } else {
                failure.addSuppressed(ex);
            }
        }

        if (failure != null) {
            listener.handleError("Failed to destroy context", failure);
        }
    }

    @Override
    public void create(boolean waitFor) {
        if (created.get()) {
            LOGGER.warning("create() called when display is already created!");
            return;
        }

        if (org.lwjgl.system.Platform.get() == org.lwjgl.system.Platform.MACOSX) {
            mainThread = Thread.currentThread();
            mainThread.setName("jME3 Main");
            if (waitFor) {
                LOGGER.warning("create(true) is not supported for macOS!");
            }
            run();
        } else {
            mainThread = new Thread(this, "jME3 Main");
            mainThread.start();
            if (waitFor) {
                waitFor(true);
            }
        }
    }

    @Override
    public com.jme3.renderer.Renderer getRenderer() {
        if (Thread.currentThread() == rgiGameThread && rgiProducerRenderer != null) {
            return rgiProducerRenderer;
        }
        return super.getRenderer();
    }

    @Override
    public AppSettings getSettings() {
        if (Thread.currentThread() == rgiGameThread && rgiApplicationSettings != null) {
            return rgiApplicationSettings;
        }
        return super.getSettings();
    }

    private void startRgiApplication() {
        rgiProducerStopped = false;
        rgiFailure = null;
        if (!(renderer instanceof com.jme3.renderer.rgi.RGIRenderer)) {
            throw new UnsupportedOperationException("Two-thread execution requires an RGI device facade");
        }
        com.jme3.renderer.rgi.RGIInterface device = ((com.jme3.renderer.rgi.RGIRenderer) renderer).getRGI();
        if (!(device instanceof com.jme3.renderer.opengl.OpenGLDrv)) {
            throw new UnsupportedOperationException("This startup path requires OpenGLDrv");
        }
        rgiApplicationSettings = new AppSettings(false);
        rgiApplicationSettings.copyFrom(settings);
        rgiOutputWidth = getRenderFramebufferWidth();
        rgiOutputHeight = getRenderFramebufferHeight();
        rgiResize.set(new int[]{logicalWidth, logicalHeight, rgiOutputWidth, rgiOutputHeight});
        rgiGameThread = new Thread(this::runRgiApplication, "jME3 GameThread");
        rgiStream = new com.jme3.renderer.opengl.OpenGLRecordingStream(
                (com.jme3.renderer.opengl.OpenGLDrv) device, rgiGameThread, null,
                rgiOutputWidth, rgiOutputHeight,
                settings.getRgiVertexBudgetMiB() * 1024L * 1024L,
                settings.getRgiImageBudgetMiB() * 1024L * 1024L);
        Thread.currentThread().setName("jME3 RGIThread");
        rgiGameThread.start();
    }

    /**
     * Returns the active two-thread stream's observed GPU-completed full-frame
     * count, or -1 when no such stream is active. Safe from any observation thread;
     * reading never synchronizes a frame or calls GL. This does not count presents.
     *
     * <pre>{@code
     * // 第一步：应用初始化后，读取当前窗口宿主的完成计数。
     * long before = window.getRgiCompletedFrameCount();
     * long startedAt = System.nanoTime();
     * // 第二步：正常运行后再次读取；-1 表示当前没有双线程流，不能换算帧率。
     * long after = window.getRgiCompletedFrameCount();
     * if (before >= 0 && after >= before) {
     *     double completedFps = (after - before) / ((System.nanoTime() - startedAt) / 1e9);
     * }
     * // 生命周期重启后计数重新开始；不要跨上下文重建比较两个样本。
     * }</pre>
     *
     * @return full-frame completion count, or -1 without an active stream
     */
    public long getRgiCompletedFrameCount() {
        com.jme3.renderer.opengl.OpenGLRecordingStream current = rgiStream;
        return current == null ? -1 : current.getCompletedFrameCount();
    }

    private void dispatchRgiCallbacks() {
        int[] dimensions = rgiResize.getAndSet(null);
        if (dimensions != null) {
            if (dimensions[2] != rgiOutputWidth || dimensions[3] != rgiOutputHeight) {
                throw new UnsupportedOperationException("Two-thread output resize requires a new drained context epoch");
            }
            rgiApplicationSettings.setResolution(dimensions[0], dimensions[1]);
            listener.reshape(dimensions[0], dimensions[1], dimensions[2], dimensions[3]);
            listener.reshape(dimensions[0], dimensions[1]);
        }
        Boolean focus = rgiFocus.getAndSet(null);
        if (focus != null) {
            if (focus) {
                listener.gainFocus();
                timer.reset();
            } else {
                listener.loseFocus();
            }
        }
        if (windowCloseRequested.getAndSet(false)) {
            listener.requestClose(false);
        }
    }

    private void runRgiApplication() {
        boolean initialized = false;
        try {
            rgiProducerRenderer = rgiStream.attachProducer();
            rgiStream.beginFrame();
            listener.initialize();
            initialized = true;
            dispatchRgiCallbacks();
            rgiStream.endFrame();
            while (!needClose.get()) {
                rgiStream.beginFrame();
                dispatchRgiCallbacks();
                if (!needClose.get()) {
                    listener.update();
                }
                rgiStream.endFrame();
                Sync.sync(autoFlush ? rgiApplicationSettings.getFrameRate() : 20);
            }
        } catch (Throwable failure) {
            rgiFailure = failure;
            needClose.set(true);
        } finally {
            try {
                rgiStream.cancelFrame();
                if (initialized) {
                    if (rgiFailure == null) {
                        rgiStream.beginFrame();
                        listener.destroy();
                        rgiStream.endFrame();
                    } else {
                        listener.destroy();
                    }
                }
            } catch (Throwable cleanup) {
                if (rgiFailure == null) {
                    rgiFailure = cleanup;
                } else if (rgiFailure != cleanup) {
                    rgiFailure.addSuppressed(cleanup);
                }
            }
            try {
                rgiStream.closeProducer();
            } catch (Throwable cleanup) {
                if (rgiFailure == null) {
                    rgiFailure = cleanup;
                } else if (rgiFailure != cleanup) {
                    rgiFailure.addSuppressed(cleanup);
                }
            }
            rgiProducerStopped = true;
            needClose.set(true);
        }
        if (rgiFailure != null) {
            listener.handleError("RGI application execution failed", rgiFailure);
        }
    }

    private void finishRgiApplication() {
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (!rgiProducerStopped || !rgiStream.isIdle()) {
            if (System.nanoTime() >= deadline) {
                throw new IllegalStateException("RGI application did not drain before its shutdown deadline", rgiFailure);
            }
            if (rgiStream.getFailure() == null) {
                rgiStream.pumpOnce();
            } else {
                rgiStream.drainGpuCompletions();
            }
            Thread.yield();
        }
        rgiStream.close();
        if (rgiFailure == null) {
            try {
                rgiGameThread.join(1000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted waiting for GameThread shutdown", interrupted);
            }
            if (rgiGameThread.isAlive()) {
                throw new IllegalStateException("GameThread remained alive after producer cleanup");
            }
        }
    }

    protected boolean initInThread() {
        try {
            if (!JmeSystem.isLowPermissions()) {
                Thread.currentThread().setUncaughtExceptionHandler((thread, thrown) -> {
                    listener.handleError("Uncaught exception thrown in " + thread, thrown);
                    if (needClose.get()) {
                        deinitInThread();
                    }
                });
            }

            timer = new NanoTimer();
            if (rgiGameThread != null && rgiGameThread.isAlive()) {
                throw new IllegalStateException("The previous GameThread must stop before creating another context");
            }
            rgiStream = null;
            rgiGameThread = null;
            rgiProducerRenderer = null;
            rgiApplicationSettings = null;
            rgiResize.set(null);
            rgiFocus.set(null);
            if (!settings.isRgiBypass() && type != Type.OffscreenSurface) {
                throw new UnsupportedOperationException("RGI Bypass=false currently requires an OpenGL offscreen context");
            }
            createContext(settings);
            printContextInitInfo();

            created.set(true);
            super.internalCreate();
        } catch (Exception ex) {
            try {
                destroyContext();
                if ((SDL_WasInit(SDL_WINDOW_SUBSYSTEM_FLAGS) & SDL_WINDOW_SUBSYSTEM_FLAGS) != 0) {
                    SDL_QuitSubSystem(SDL_WINDOW_SUBSYSTEM_FLAGS);
                }
            } catch (Exception ex2) {
                LOGGER.log(Level.WARNING, null, ex2);
            }
            listener.handleError("Failed to create display", ex);
            synchronized (createdLock) {
                createdLock.notifyAll();
            }
            return false;
        }

        if (!settings.isRgiBypass()) {
            startRgiApplication();
            return true;
        }
        initializePresentation();
        listener.initialize();
        updateSizes();
        return true;
    }

    private boolean canUseBlitFramebuffer() {
        return (type == Type.Display || type == Type.Canvas) && listener instanceof Application;
    }

    protected boolean useBlitFramebuffer() {
        return canUseBlitFramebuffer();
    }

    protected int getRenderFramebufferWidth() {
        float mode = settings.getDisplayScaleMode();
        if (DisplayScaleUtils.isEmulatedScaleMode(mode)) {
            return Math.max(Math.round(framebufferWidth * mode), 1);
        }
        return Math.max(framebufferWidth, 1);
    }

    protected int getRenderFramebufferHeight() {
        float mode = settings.getDisplayScaleMode();
        if (DisplayScaleUtils.isEmulatedScaleMode(mode)) {
            return Math.max(Math.round(framebufferHeight * mode), 1);
        }
        return Math.max(framebufferHeight, 1);
    }

    @Override
    protected boolean isDefaultFramebufferSrgb() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer value = stack.mallocInt(1);
            if (SDL_GL_GetAttribute(SDL_GL_FRAMEBUFFER_SRGB_CAPABLE, value)) {
                if (value.get(0) != 0) {
                    return true;
                }
                return super.isDefaultFramebufferSrgb();
            }
            LOGGER.log(Level.WARNING, "Unable to query SDL sRGB framebuffer capability: {0}", SDL_GetError());
        }
        return super.isDefaultFramebufferSrgb();
    }

    private Application getApplicationListener() {
        if (listener instanceof Application) {
            return (Application) listener;
        }
        return null;
    }

    private int getBlitFramebufferSampleCount() {
        int samples = Math.max(settings.getSamples(), 1);
        int requested = samples;
        if (samples > 1) {
            boolean direct = renderer.getCaps().contains(Caps.TextureMultisample);
            boolean resolve = renderer.getCaps().contains(Caps.FrameBufferBlit);
            if (!renderer.getCaps().contains(Caps.FrameBufferMultisample) || (!direct && !resolve)) {
                samples = 1;
            } else {
                samples = Math.min(samples, renderer.getLimits().getOrDefault(Limits.FrameBufferSamples, 1));
                if (direct) {
                    samples = Math.min(samples, renderer.getLimits().getOrDefault(Limits.ColorTextureSamples, 1));
                }
                samples = Math.max(samples, 1);
            }
        }
        if (samples != requested && !blitFramebufferTextureMultisampleWarningIssued) {
            LOGGER.log(Level.WARNING,
                    "Blit framebuffer requested {0}x MSAA; using {1}x.",
                    new Object[]{requested, samples});
            blitFramebufferTextureMultisampleWarningIssued = true;
        }
        return samples;
    }

    private void rebuildBlitFramebufferIfNeeded() {
        int width = getRenderFramebufferWidth();
        int height = getRenderFramebufferHeight();

        if (blitFramebuffer != null && blitFramebuffer.getWidth() == width
                && blitFramebuffer.getHeight() == height && blitRequestedSamples == settings.getSamples()) {
            return;
        }

        destroyBlitFramebuffer();
        blitRequestedSamples = settings.getSamples();
        int samples = getBlitFramebufferSampleCount();
        boolean resolve = samples > 1 && !renderer.getCaps().contains(Caps.TextureMultisample);
        createBlitFramebuffer(width, height, samples, resolve);
        if (!resolve) {
            return;
        }

        // Allocate both targets now so unsupported MSAA can fall back before rendering.
        try {
            renderer.setFrameBuffer(blitFramebuffer);
            renderer.setFrameBuffer(blitResolveFramebuffer);
            return;
        } catch (RendererException | IllegalStateException exception) {
            if (!blitFramebufferResolveWarningIssued) {
                LOGGER.log(Level.WARNING,
                        "Multisample blit framebuffer unsupported; falling back to single-sample rendering.",
                        exception);
                blitFramebufferResolveWarningIssued = true;
            }
        } finally {
            renderer.setFrameBuffer(null);
        }
        destroyBlitFramebuffer();
        createBlitFramebuffer(width, height, 1, false);
    }

    private void createBlitFramebuffer(int width, int height, int samples, boolean resolve) {
        boolean halfFloatSupported = renderer.getCaps().contains(Caps.OpenGL32)
                || (renderer.getCaps().contains(Caps.HalfFloatColorBufferRGBA)
                && renderer.getCaps().contains(Caps.HalfFloatTexture));
        Format colorFormat = halfFloatSupported ? Format.RGBA16F
                : renderer.getCaps().contains(Caps.FloatColorBufferRGBA) ? Format.RGBA32F : Format.RGBA8;

        FrameBuffer frameBuffer = new FrameBuffer(width, height, samples);
        frameBuffer.setName("LWJGL3 Blit FrameBuffer");
        frameBuffer.setSrgb(false);

        Texture2D colorTexture = new Texture2D(
                new Image(colorFormat, width, height, null, ColorSpace.Linear));
        colorTexture.setMagFilter(Texture.MagFilter.Bilinear);
        colorTexture.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        if (samples > 1 && !resolve) {
            colorTexture.getImage().setMultiSamples(samples);
        }
        if (resolve) {
            frameBuffer.addColorTarget(FrameBufferTarget.newTarget(colorFormat));
            blitResolveFramebuffer = new FrameBuffer(width, height, 1);
            blitResolveFramebuffer.setName("LWJGL3 Blit Resolve FrameBuffer");
            blitResolveFramebuffer.setSrgb(false);
            blitResolveFramebuffer.addColorTarget(FrameBufferTarget.newTarget(colorTexture));
        } else {
            frameBuffer.addColorTarget(FrameBufferTarget.newTarget(colorTexture));
        }

        if (settings.getDepthBits() > 0 || settings.getStencilBits() > 0) {
            Format depthFormat;
            if (settings.getStencilBits() > 0) {
                depthFormat = Format.Depth24Stencil8;
            } else {
                switch (settings.getDepthBits()) {
                    case 16:
                        depthFormat = Format.Depth16;
                        break;
                    case 24:
                        depthFormat = Format.Depth24;
                        break;
                    case 32:
                        depthFormat = renderer.getCaps().contains(Caps.Depth32) ? Format.Depth32 : Format.Depth32F;
                        break;
                    default:
                        depthFormat = Format.Depth;
                        break;
                }
            }
            frameBuffer.setDepthTarget(FrameBufferTarget.newTarget(depthFormat));
        }

        blitColorTexture = colorTexture;
        blitFramebuffer = frameBuffer;
        blitFramebufferDirty = true;
    }

    private boolean ensureBlitResources() {
        if (!useBlitFramebuffer()) {
            return false;
        }

        Application application = getApplicationListener();
        if (application == null) {
            return false;
        }

        AssetManager assetManager = application.getAssetManager();
        RenderManager renderManager = application.getRenderManager();
        if (assetManager == null || renderManager == null) {
            return false;
        }

        if (blitMaterial == null) {
            blitMaterial = new Material(assetManager, BLIT_MATERIAL);
            blitMaterial.getAdditionalRenderState().setDepthTest(false);
            blitMaterial.getAdditionalRenderState().setDepthWrite(false);
        }

        if (blitGeometry == null) {
            blitGeometry = new Picture("Blit FrameBuffer");
            blitGeometry.setWidth(1f);
            blitGeometry.setHeight(1f);
            blitGeometry.setMaterial(blitMaterial);
        }

        if (blitFramebufferDirty && blitColorTexture != null) {
            blitMaterial.setTexture("Texture", blitColorTexture);
            if (blitFramebuffer != null && blitResolveFramebuffer == null && blitFramebuffer.getSamples() > 1) {
                blitMaterial.setInt("NumSamples", blitFramebuffer.getSamples());
            } else {
                blitMaterial.clearParam("NumSamples");
            }
            blitFramebufferDirty = false;
        }

        return true;
    }

    // Resolve once after the scene update. Hardware writes and the shader must
    // agree on the same frame, including attachment and removal of a world.
    private boolean configureSdrBlit() {
        SdrOutput output = listener instanceof SimpleApplication
                ? ((SimpleApplication) listener).getSceneServices().getSdrOutput() : SdrOutput.APPLICATION;
        boolean gamma = settings.isGammaCorrection();
        boolean hardware = gamma && defaultFramebufferSupportsSrgb && !output.isShaderSrgbOutput(settings);
        boolean shader = gamma && !hardware;
        boolean dither = shader && output.isSrgbOutputDithering(settings);
        if (shader != blitShaderSrgb) {
            blitMaterial.setBoolean("Srgb", shader);
            blitShaderSrgb = shader;
        }
        if (dither != blitDither) {
            blitMaterial.setBoolean("OutputDithering", dither);
            blitDither = dither;
        }
        return hardware;
    }

    private void destroyBlitFramebuffer() {
        if (blitFramebuffer != null) {
            blitFramebuffer.dispose();
            blitFramebuffer = null;
        }
        if (blitResolveFramebuffer != null) {
            blitResolveFramebuffer.dispose();
            blitResolveFramebuffer = null;
        }
        if (blitColorTexture != null && blitColorTexture.getImage() != null) {
            blitColorTexture.getImage().dispose();
        }
        blitColorTexture = null;
        blitFramebufferDirty = true;
    }

    private void destroyBlitFramebufferResources() {
        destroyBlitFramebuffer();
        blitMaterial = null;
        blitShaderSrgb = false;
        blitDither = false;
        blitGeometry = null;
        reportedCompositionFormat = null;
        blitFramebufferTextureMultisampleWarningIssued = false;
        blitFramebufferResolveWarningIssued = false;
    }

    /**
     * Reports whether the last frame was presented as native HDR. The window can
     * fall back to SDR when the output or the current rendering path changes.
     *
     * @return true after a successful scRGB present
     * @see AppSettings#setHdrDisplayOutput(boolean)
     */
    public boolean isHdrDisplayOutputActive() {
        return hdrDisplayOutputActive;
    }

    private void destroyHdrPresentation() {
        boolean wasActive = hdrDisplayOutputActive;
        hdrDisplayOutputActive = false;
        if (hdrPresentation != null) {
            SdlScRgbPresentation presentation = hdrPresentation;
            hdrPresentation = null;
            try {
                presentation.close();
            } catch (RuntimeException failure) {
                LOGGER.log(Level.WARNING, "Could not release shared HDR presentation resources", failure);
            } finally {
                restoreOpenGlContext();
            }
            if (wasActive) {
                LOGGER.info("LWJGL3 HDR presentation ended, restoring OpenGL SDR output");
            }
        }
    }

    private void restoreOpenGlContext() {
        if (SDL_GL_GetCurrentContext() != glContext && !SDL_GL_MakeCurrent(window, glContext)) {
            throw new IllegalStateException("Could not restore OpenGL context: " + SDL_GetError());
        }
    }

    private boolean canPresentHdr() {
        return type == Type.Display && renderable.get() && allowSwapBuffers && autoFlush
                && requestsHdrDisplayOutput() && settings.isGammaCorrection()
                && JmeSystem.getPlatform().getOs() == Platform.Os.Windows
                && !useAngle
                && blitFramebuffer.getColorTarget().getFormat().isFloatingPont()
                && SDL_GetBooleanProperty(SDL_GetWindowProperties(window), SDL_PROP_WINDOW_HDR_ENABLED_BOOLEAN, false);
    }

    private boolean requestsHdrDisplayOutput() {
        if (listener instanceof SimpleApplication) {
            DisplayOutput sceneOutput = ((SimpleApplication) listener).getSceneServices().getDisplayOutput();
            if (sceneOutput != DisplayOutput.Application) {
                return sceneOutput == DisplayOutput.Hdr;
            }
        }
        return settings.isHdrDisplayOutput();
    }

    private boolean presentHdrFrame(RenderManager renderManager, int width, int height) {
        if (!canPresentHdr()) {
            destroyHdrPresentation();
            hdrPresentationFailed = false;
            return false;
        }
        if (hdrPresentationFailed) {
            return false;
        }
        try {
            if (hdrPresentation == null) {
                hdrPresentation = new SdlScRgbPresentation(window, settings.isVSync(), frameTiming);
                restoreOpenGlContext();
            }
            float headroom = hdrPresentation.getHeadroom();
            if (!Float.isFinite(headroom) || headroom <= 1f) {
                LOGGER.info("LWJGL3 scRGB output has no HDR headroom, using OpenGL SDR");
                destroyHdrPresentation();
                hdrPresentationFailed = true;
                return false;
            }
            try {
                hdrPresentation.bind(width, height, headroom);
                blitMaterial.setBoolean("HdrOutput", true);
                blitMaterial.setFloat("HdrHeadroom", headroom);
                renderManager.renderGeometry(blitGeometry);
            } finally {
                blitMaterial.clearParam("HdrOutput");
                hdrPresentation.unbind();
            }
            updatePresentationSurface(true);
            hdrPresentPending = true;
            try {
                rgiPresent.present();
            } finally {
                hdrPresentPending = false;
            }
            restoreOpenGlContext();
            if (!hdrDisplayOutputActive) {
                LOGGER.log(Level.INFO, "LWJGL3 HDR presentation: shared OpenGL/D3D11 FP16 scRGB, SDR white={0}, headroom={1}x",
                        new Object[]{hdrPresentation.getSdrWhitePoint(), headroom});
            }
            hdrDisplayOutputActive = true;
            windowStateChangedSinceLastSwap = false;
            return true;
        } catch (RuntimeException failure) {
            LOGGER.log(Level.WARNING, "LWJGL3 shared HDR presentation failed, using OpenGL SDR", failure);
            hdrPresentationFailed = true;
            destroyHdrPresentation();
            return false;
        }
    }

    protected boolean renderFrameWithBlitFramebuffer() {
        if (!(renderer instanceof GLRenderer) || !useBlitFramebuffer()) {
            return false;
        }

        FrameBuffer previousMainFramebuffer = renderer.getCurrentFrameBuffer();
        if (previousMainFramebuffer != null) {
            return false;
        }

        rebuildBlitFramebufferIfNeeded();
        if (blitFramebuffer == null || !ensureBlitResources()) {
            return false;
        }

        GLRenderer glRenderer = (GLRenderer) renderer;
        RenderManager renderManager = getApplicationListener().getRenderManager();
        FrameBuffer restoreMainFramebuffer = previousMainFramebuffer;

        glRenderer.setMainFrameBufferOverride(blitFramebuffer);
        try {
            updateApplication();
            FrameBuffer currentMainFramebuffer = renderer.getCurrentFrameBuffer();
            if (currentMainFramebuffer != blitFramebuffer) {
                restoreMainFramebuffer = currentMainFramebuffer;
            }
        } finally {
            glRenderer.setMainFrameBufferOverride(restoreMainFramebuffer);
        }

        long finalBlitStart = frameTiming.startSegment();
        glRenderer.setMainFrameBufferOverride(null);
        Camera previousCamera = renderManager.getCurrentCamera();
        boolean previousSrgb = renderer.isMainFrameBufferSrgb();
        try {
            boolean hardwareSrgb = configureSdrBlit();
            if (previousSrgb != hardwareSrgb) {
                renderer.setMainFrameBufferSrgb(hardwareSrgb);
            }
            if (blitResolveFramebuffer != null) {
                try {
                    renderer.copyFrameBuffer(blitFramebuffer, blitResolveFramebuffer, true, false);
                } catch (RuntimeException | Error failure) {
                    renderer.invalidateState();
                    renderer.setFrameBuffer(null);
                    throw failure;
                }
            }
            glRenderer.setFrameBuffer(null);
            int blitWidth = Math.max(getFramebufferWidth(), 1);
            int blitHeight = Math.max(getFramebufferHeight(), 1);
            if (blitCamera.getWidth() != blitWidth
                    || blitCamera.getHeight() != blitHeight) {
                blitCamera.resize(blitWidth, blitHeight, true);
            }
            renderManager.setCamera(blitCamera, true);
            if (blitGeometry.getWidth() != blitWidth || blitGeometry.getHeight() != blitHeight) {
                blitGeometry.setWidth(blitWidth);
                blitGeometry.setHeight(blitHeight);
            }
            blitGeometry.updateGeometricState();
            if (!presentHdrFrame(renderManager, blitWidth, blitHeight)) {
                renderManager.renderGeometry(blitGeometry);
            }
            reportWindowColorFormats();
        } finally {
            renderer.setMainFrameBufferSrgb(previousSrgb);
            glRenderer.setMainFrameBufferOverride(restoreMainFramebuffer);
            if (previousCamera != null) {
                renderManager.setCamera(previousCamera, false);
            }
            frameTiming.endSegment(LwjglFrameTiming.Phase.FINAL_RESOLVE_BLIT, finalBlitStart);
        }
        return true;
    }

    private void updateApplication() {
        long start = frameTiming.startSegment();
        try {
            listener.update();
        } finally {
            frameTiming.endSegment(LwjglFrameTiming.Phase.APPLICATION, start);
        }
    }

    private void reportWindowColorFormats() {
        Format compositionFormat = blitFramebuffer.getColorTarget().getFormat();
        if (reportedCompositionFormat == compositionFormat) {
            return;
        }
        reportedCompositionFormat = compositionFormat;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer value = stack.mallocInt(1);
            LOGGER.log(Level.INFO, "LWJGL3 color buffers: linear composition={0}, window GL RGBA bits={1}/{2}/{3}/{4}",
                    new Object[]{compositionFormat,
                        readColorChannelBits(SDL_GL_RED_SIZE, value),
                        readColorChannelBits(SDL_GL_GREEN_SIZE, value),
                        readColorChannelBits(SDL_GL_BLUE_SIZE, value),
                        readColorChannelBits(SDL_GL_ALPHA_SIZE, value)});
        }
    }

    private static String readColorChannelBits(int attribute, IntBuffer value) {
        return SDL_GL_GetAttribute(attribute, value) ? Integer.toString(value.get(0)) : "?";
    }

    protected void runLoop() {
        if (rgiStream != null) {
            pollEvents(false);
            if (getRenderFramebufferWidth() != rgiOutputWidth || getRenderFramebufferHeight() != rgiOutputHeight) {
                rgiFailure = new UnsupportedOperationException("The initial two-thread path requires a fixed offscreen output extent");
                needClose.set(true);
            }
            if (!needClose.get()) {
                try {
                    if (!rgiStream.pumpOnce()) {
                        rgiStream.awaitWork();
                    }
                } catch (RuntimeException | Error failure) {
                    rgiFailure = failure;
                    needClose.set(true);
                }
            }
            Thread.yield();
            return;
        }
        if (needRestart.getAndSet(false)) {
            restartContext();
        }

        if (!created.get()) {
            throw new IllegalStateException();
        }

        frameTiming.beginFrame();
        boolean completed = false;
        try {
            pollEvents(true);
            if (needClose.get() || windowCloseRequested.get()) {
                return;
            }

            if (!renderFrameWithBlitFramebuffer()) {
                destroyHdrPresentation();
                updateApplication();
            }

            if (renderable.get()) {
                try {
                    if ((type != Type.Canvas) && allowSwapBuffers && autoFlush && !hdrDisplayOutputActive) {
                        if (type == Type.OffscreenSurface) {
                            // A hidden offscreen SDL window retains its legacy
                            // swap behavior without exposing a Display endpoint.
                            presentNativeFrame(settings.isVSync() ? 1 : 0);
                        } else {
                            updatePresentationSurface(false);
                            rgiPresent.present();
                        }
                    }
                } catch (Throwable ex) {
                    renderable.set(false);
                    needClose.set(true);
                    listener.handleError("Error while swapping buffers", ex);
                    return;
                }
            }

            if (renderer != null) {
                long postFrameStart = frameTiming.startSegment();
                try {
                    renderer.postFrame();
                } finally {
                    frameTiming.endSegment(LwjglFrameTiming.Phase.POST_FRAME, postFrameStart);
                }
            }

            if (autoFlush) {
                if (frameRateLimit != getSettings().getFrameRate()) {
                    setFrameRateLimit(getSettings().getFrameRate());
                }
            } else if (frameRateLimit != 20) {
                setFrameRateLimit(20);
            }

            long limitStart = frameTiming.startSegment();
            try {
                Sync.sync(frameRateLimit);
            } finally {
                frameTiming.endSegment(LwjglFrameTiming.Phase.FRAME_LIMIT, limitStart);
            }
            pollEvents(true);
            completed = true;
        } finally {
            frameTiming.endFrame(completed, hdrDisplayOutputActive);
        }
    }

    private boolean isTransientSwapFailure() {
        if (needClose.get() || windowCloseRequested.get() || windowStateChangedSinceLastSwap) {
            return true;
        }
        long flags = window == NULL ? 0 : SDL_GetWindowFlags(window);
        return (flags & (SDL_WINDOW_HIDDEN | SDL_WINDOW_MINIMIZED | SDL_WINDOW_OCCLUDED)) != 0;
    }

    private void pollEvents(boolean dispatchToInputs) {
        long start = frameTiming.startSegment();
        try {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                SDL_Event event = SDL_Event.malloc(stack);
                while (SDL_PollEvent(event)) {
                    handleWindowEvent(event);
                    if (dispatchToInputs) {
                        dispatchSDLEvent(event);
                    }
                }
            }
            if (windowSizeUpdatePending) {
                windowSizeUpdatePending = false;
                updateSizes(created.get() && dispatchToInputs);
            }
        } finally {
            frameTiming.endSegment(LwjglFrameTiming.Phase.EVENTS, start);
        }
    }

    private void handleWindowEvent(SDL_Event event) {
        int type = event.type();
        if (type == SDL_EVENT_QUIT) {
            windowCloseRequested.set(true);
            return;
        }

        if (type < SDL_EVENT_WINDOW_FIRST || type > SDL_EVENT_WINDOW_LAST) {
            return;
        }

        if (event.window().windowID() != windowId) {
            return;
        }

        switch (type) {
            case SDL_EVENT_WINDOW_FOCUS_GAINED:
                if (!created.get()) {
                    break;
                }
                if (!wasActive) {
                    if (rgiStream == null) {
                        listener.gainFocus();
                        timer.reset();
                    } else {
                        rgiFocus.set(true);
                    }
                    wasActive = true;
                }
                break;
            case SDL_EVENT_WINDOW_FOCUS_LOST:
                if (!created.get()) {
                    break;
                }
                if (wasActive) {
                    if (rgiStream == null) {
                        listener.loseFocus();
                    } else {
                        rgiFocus.set(false);
                    }
                    wasActive = false;
                }
                break;
            case SDL_EVENT_WINDOW_CLOSE_REQUESTED:
            case SDL_EVENT_WINDOW_DESTROYED:
                windowCloseRequested.set(true);
                break;
            case SDL_EVENT_WINDOW_RESIZED:
            case SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED:
            case SDL_EVENT_WINDOW_DISPLAY_SCALE_CHANGED:
                windowStateChangedSinceLastSwap = true;
                windowSizeUpdatePending = true;
                break;
            case SDL_EVENT_WINDOW_SHOWN:
            case SDL_EVENT_WINDOW_HIDDEN:
            case SDL_EVENT_WINDOW_EXPOSED:
            case SDL_EVENT_WINDOW_MINIMIZED:
            case SDL_EVENT_WINDOW_RESTORED:
            case SDL_EVENT_WINDOW_OCCLUDED:
            case SDL_EVENT_WINDOW_ENTER_FULLSCREEN:
            case SDL_EVENT_WINDOW_LEAVE_FULLSCREEN:
                windowStateChangedSinceLastSwap = true;
                break;
            case SDL_EVENT_WINDOW_DISPLAY_CHANGED:
            case SDL_EVENT_WINDOW_HDR_STATE_CHANGED:
                windowStateChangedSinceLastSwap = true;
                hdrPresentationFailed = false;
                break;
            default:
                break;
        }
    }

    private void dispatchSDLEvent(SDL_Event event) {
        for (SdlEventListener listener : sdlEventListeners.getArray()) {
            try {
                listener.onSDLEvent(event);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error handling SDL event", e);
            }
        }
        if (keyInput instanceof SdlEventListener) {
            ((SdlEventListener) keyInput).onSDLEvent(event);
        }
        if (mouseInput instanceof SdlEventListener) {
            ((SdlEventListener) mouseInput).onSDLEvent(event);
        }
        if (joyInput instanceof SdlEventListener) {
            ((SdlEventListener) joyInput).onSDLEvent(event);
        }
    }

    protected void restartContext() {
        try {
            preservePresentationForRestart();
            destroyContext();
            createContext(settings);
        } catch (Exception ex) {
            LOGGER.log(Level.SEVERE, "Failed to set display settings!", ex);
        }

        reinitContext();
        initializePresentation();
        updateSizes();

        if (keyInput != null && keyInput.isInitialized() && keyInput instanceof SdlKeyInput) {
            ((SdlKeyInput) keyInput).resetContext();
        }
        if (mouseInput != null && mouseInput.isInitialized() && mouseInput instanceof SdlMouseInput) {
            ((SdlMouseInput) mouseInput).resetContext();
        }

        LOGGER.fine("Display restarted.");
    }

    protected final void setFrameRateLimit(int frameRateLimit) {
        this.frameRateLimit = frameRateLimit;
    }

    protected void deinitInThread() {
        Throwable failure = null;
        try {
            destroyPresentation();
        } catch (RuntimeException | Error problem) {
            failure = problem;
        }
        try {
            if (rgiStream == null) {
                listener.destroy();
            } else {
                finishRgiApplication();
            }
        } catch (RuntimeException | Error problem) {
            failure = combineCleanupFailure(failure, problem);
        }
        try {
            destroyContext();
        } catch (RuntimeException | Error problem) {
            failure = combineCleanupFailure(failure, problem);
        }
        try {
            super.internalDestroy();
        } catch (RuntimeException | Error problem) {
            failure = combineCleanupFailure(failure, problem);
        }
        try {
            if ((SDL_WasInit(SDL_WINDOW_SUBSYSTEM_FLAGS) & SDL_WINDOW_SUBSYSTEM_FLAGS) != 0) {
                SDL_QuitSubSystem(SDL_WINDOW_SUBSYSTEM_FLAGS);
            }
        } catch (RuntimeException | Error problem) {
            failure = combineCleanupFailure(failure, problem);
        }
        if (failure != null) {
            listener.handleError("Failed to clean up window presentation", failure);
        }

        LOGGER.fine("Display destroyed.");
    }

    private static Throwable combineCleanupFailure(Throwable failure, Throwable next) {
        if (failure == null) {
            return next;
        }
        if (failure != next) {
            failure.addSuppressed(next);
        }
        return failure;
    }

    @Override
    public void run() {
        if (listener == null) {
            throw new IllegalStateException(
                    "SystemListener is not set on context!Must set with JmeContext.setSystemListener().");
        }

        LOGGER.log(Level.FINE, "Using LWJGL {0}", Version.getVersion());

        if (!initInThread()) {
            LOGGER.log(Level.SEVERE, "Display initialization failed. Cannot continue.");
            return;
        }

        while (true) {
            runLoop();

            if (needClose.get()) {
                break;
            }

            if (windowCloseRequested.get() && rgiStream == null) {
                listener.requestClose(false);
            }
        }

        deinitInThread();
    }

    @Override
    public JoyInput getJoyInput() {
        if (joyInput == null) {
            joyInput = new SdlJoystickInput(settings);
        }
        return joyInput;
    }

    @Override
    public MouseInput getMouseInput() {
        if (mouseInput == null) {
            mouseInput = new SdlMouseInput(this);
        }
        return mouseInput;
    }

    @Override
    public KeyInput getKeyInput() {
        if (keyInput == null) {
            keyInput = new SdlKeyInput(this);
        }
        return keyInput;
    }

    @Override
    public TouchInput getTouchInput() {
        return null;
    }

    @Override
    public void setAutoFlushFrames(boolean enabled) {
        this.autoFlush = enabled;
    }

    @Override
    public void destroy(boolean waitFor) {
        needClose.set(true);

        if (mainThread == Thread.currentThread() || rgiGameThread == Thread.currentThread()) {
            return;
        }

        if (waitFor) {
            waitFor(false);
        }
    }

    public long getWindowHandle() {
        return window;
    }

    public int getWindowId() {
        return windowId;
    }

    public Vector2f getMouseInputScale(Vector2f store) {
        if (store == null) {
            store = new Vector2f();
        }
        float mode = settings.getDisplayScaleMode();
        if (DisplayScaleUtils.isDpiAwareMode(mode)) {
            return store.set((float) logicalWidth / Math.max(windowWidth, 1),
                    (float) logicalHeight / Math.max(windowHeight, 1));
        }
        return store.set((float) framebufferWidth / Math.max(windowWidth, 1),
                (float) framebufferHeight / Math.max(windowHeight, 1));
    }

    @Override
    public int getFramebufferHeight() {
        return framebufferHeight;
    }

    @Override
    public int getFramebufferWidth() {
        return framebufferWidth;
    }

    @Override
    public int getWindowXPosition() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer x = stack.mallocInt(1);
            IntBuffer y = stack.mallocInt(1);
            if (!SDL_GetWindowPosition(window, x, y)) {
                return 0;
            }
            return x.get(0);
        }
    }

    @Override
    public int getWindowYPosition() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer x = stack.mallocInt(1);
            IntBuffer y = stack.mallocInt(1);
            if (!SDL_GetWindowPosition(window, x, y)) {
                return 0;
            }
            return y.get(0);
        }
    }

    @Override
    public int getPrimaryDisplay() {
        int primary = SDL_GetPrimaryDisplay();
        Displays monitors = getDisplays();
        for (int i = 0; i < monitors.size(); i++) {
            if ((int) monitors.get(i).getDisplay() == primary) {
                return i;
            }
        }

        LOGGER.log(Level.SEVERE, "Couldn't locate Primary Display in the list of displays.");
        return -1;
    }

    private long getDisplay(int pos) {
        Displays displays = getDisplays();
        if (pos < displays.size()) {
            return displays.get(pos).getDisplay();
        }

        LOGGER.log(Level.SEVERE, "Couldn't locate Display requested in the list of Displays. pos: {0} size: {1}",
                new Object[]{pos, displays.size()});
        return SDL_GetPrimaryDisplay();
    }

    @Override
    public Displays getDisplays() {
        Displays displayList = new Displays();
        IntBuffer displays = SDL_GetDisplays();
        if (displays == null) {
            return displayList;
        }

        int primary = SDL_GetPrimaryDisplay();
        try {
            for (int i = 0; i < displays.limit(); i++) {
                int displayId = displays.get(i);
                int monPos = displayList.addNewMonitor(displayId);
                if (primary == displayId) {
                    displayList.setPrimaryDisplay(monPos);
                }

                SDL_DisplayMode mode = SDL_GetCurrentDisplayMode(displayId);
                String name = SDL_GetDisplayName(displayId);
                if (name == null || name.trim().isEmpty()) {
                    name = "Display " + i;
                }

                int width = mode != null ? mode.w() : 0;
                int height = mode != null ? mode.h() : 0;
                int rate = mode != null ? Math.round(mode.refresh_rate()) : 0;
                displayList.setInfo(monPos, name, width, height, rate);

                LOGGER.log(Level.INFO, "Display id: {0} Resolution: {1} x {2} @ {3}",
                        new Object[]{displayId, width, height, rate});
            }
        } finally {
            SDLStdinc.SDL_free(displays);
        }

        return displayList;
    }
}
