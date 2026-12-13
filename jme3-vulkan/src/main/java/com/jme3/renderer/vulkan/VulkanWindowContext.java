/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.input.KeyInput;
import com.jme3.input.JoyInput;
import com.jme3.input.MouseInput;
import com.jme3.input.lwjgl.SdlInputHost;
import com.jme3.input.lwjgl.SdlKeyInput;
import com.jme3.input.lwjgl.SdlMouseInput;
import com.jme3.input.lwjgl.SdlJoystickInput;
import com.jme3.math.Vector2f;
import com.jme3.system.*;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_DisplayMode;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkInstance;
import static org.lwjgl.sdl.SDLError.*;
import static org.lwjgl.sdl.SDLInit.*;
import static org.lwjgl.sdl.SDLVideo.*;
import static org.lwjgl.sdl.SDLEvents.*;
import static org.lwjgl.sdl.SDLVulkan.*;

/**
 * Native SDL Vulkan display. Scene rendering uses the v67 recorder with later
 * compatibility fixes; RGIPresent owns the swapchain boundary. No OpenGL
 * context or CPU image copy is used. Default presentation is native SDR with
 * FIFO when VSync is enabled; VSync-off prefers IMMEDIATE, then MAILBOX/FIFO.
 * With native VSync and automatic presentation, the window normally waits
 * for a writable image before polling input and requests two images where
 * supported. Custom providers and unsynchronized windows acquire at present.
 * Resize and provider replacement drain WSI ownership.
 * On Windows, HDR requests use FP16 scRGB when gamma correction, the active
 * display and the surface format permit it. Otherwise native output stays SDR.
 * Display changes are observed on the window thread. A scene's explicit
 * display output overrides the application request until the scene is removed.
 *
 * <pre>{@code
 * // 第一步：添加 jme3-vulkan，选择原生 Vulkan 窗口。
 * AppSettings settings = new AppSettings(true);
 * settings.setRenderer(AppSettings.VULKAN_10);
 * settings.setResolution(1280, 720);
 * settings.setRgiBypass(true);
 * settings.setVSync(true); // 在采集输入前等待窗口图像。设为 false 恢复非同步呈现。
 * settings.setGammaCorrection(true);
 * settings.setHdrDisplayOutput(true); // 可选，默认关闭。显示器不支持时回退到 SDR。
 * app.setSettings(settings);
 * app.setShowSettings(false);
 * app.start();
 * // 第二步：初始化后在应用线程通过 getRGIPresent() 安装自定义提供者。
 * // app.getContext().getRGIPresent().setCustomPresent(provider);
 * // 第三步：传入 null 恢复原生呈现。修改尺寸或垂直同步后调用 app.restart()。
 * // app.getContext().getRGIPresent().setCustomPresent(null);
 * // 第四步：在应用线程恢复 SDR，场景输出需为 Application。
 * app.enqueue(() -> app.getContext().getSettings().setHdrDisplayOutput(false));
 * }</pre>
 * Standard AppSettings.VULKAN_10 through VULKAN_14 select the requested API.
 * A custom-renderer setup instead accepts the optional VulkanApiVersion integer
 * in VK_MAKE_VERSION encoding, defaulting to 1.0. Both are checked against the
 * loader/device. Unsupported versions and RGIBypass=false fail explicitly.
 * Backend changes require context
 * recreation. All native operations belong to the context callback thread.
 */
public final class VulkanWindowContext extends VulkanPresentationContext implements SdlInputHost {
    private static final long SET_FULLSCREEN_MODE = org.lwjgl.system.APIUtil.apiGetFunctionAddress(
            org.lwjgl.sdl.SDL.getLibrary(), "SDL_SetWindowFullscreenMode");
    private final SdlKeyInput keyboard = new SdlKeyInput((SdlInputHost) this);
    private final SdlMouseInput mouse = new SdlMouseInput((SdlInputHost) this);
    private volatile long window;
    private volatile int windowId;
    private SDL_Event event;
    private volatile String pendingTitle;
    private volatile int windowX;
    private volatile int windowY;
    private boolean sdlInitialized;
    private int logicalWidth;
    private int logicalHeight;
    private SdlJoystickInput joystick;

    @Override
    protected Backend createPlatformBackend(AppSettings applied) {
        if (!SDL_InitSubSystem(SDL_INIT_VIDEO | SDL_INIT_EVENTS)) {
            throw new IllegalStateException("SDL video initialization failed: " + SDL_GetError());
        }
        sdlInitialized = true;
        if (applied.getWidth() == -1 && applied.getHeight() == -1) {
            SDL_DisplayMode mode = SDL_GetCurrentDisplayMode(selectedDisplay(applied));
            if (mode == null) {
                throw new IllegalStateException("No current display mode: " + SDL_GetError());
            }
            applied.setResolution(mode.w(), mode.h());
        }
        long flags = SDL_WINDOW_VULKAN | SDL_WINDOW_HIDDEN;
        if (DisplayScaleUtils.requestsHighDensityFramebuffer(applied.getDisplayScaleMode())) {
            flags |= SDL_WINDOW_HIGH_PIXEL_DENSITY;
        }
        if (applied.isResizable()) {
            flags |= SDL_WINDOW_RESIZABLE;
        }
        window = SDL_CreateWindow(applied.getTitle(), applied.getWidth(), applied.getHeight(), flags);
        if (window == 0) {
            throw new IllegalStateException("SDL Vulkan window creation failed: " + SDL_GetError());
        }
        windowId = SDL_GetWindowID(window);
        configureWindow(applied);
        SDL_ShowWindow(window);
        PointerBuffer required = SDL_Vulkan_GetInstanceExtensions();
        if (required == null) {
            throw new IllegalStateException("SDL Vulkan extensions unavailable: " + SDL_GetError());
        }
        String[] extensions = new String[required.remaining()];
        for (int i = 0; i < extensions.length; i++) {
            extensions[i] = required.getStringUTF8(i);
        }
        int apiVersion = applied.getVulkanApiVersion();
        VulkanDrv driver = new VulkanDrv(new VulkanSurfaceProvider() {
            @Override
            public String[] extensions() {
                return extensions;
            }

            @Override
            public int apiVersion() {
                return apiVersion;
            }

            @Override
            public long createSurface(VkInstance instance) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    LongBuffer handle = stack.mallocLong(1);
                    if (!SDL_Vulkan_CreateSurface(window, instance, null, handle)) {
                        throw new IllegalStateException("SDL Vulkan surface creation failed: " + SDL_GetError());
                    }
                    return handle.get(0);
                }
            }
        }, applied);
        try {
            event = SDL_Event.calloc();
            refreshDimensions(applied);
            return new WindowBackend(driver, applied);
        } catch (RuntimeException | Error failure) {
            driver.RGICloseResourceCommands();
            throw failure;
        }
    }

    private int selectedDisplay(AppSettings value) {
        IntBuffer displays = SDL_GetDisplays();
        int index = value.getDisplay();
        if (displays == null) {
            throw new IllegalArgumentException("Unavailable display index: " + index);
        }
        try {
            if (index < 0 || index >= displays.remaining()) {
                throw new IllegalArgumentException("Unavailable display index: " + index);
            }
            return displays.get(index);
        } finally {
            org.lwjgl.sdl.SDLStdinc.SDL_free(displays);
        }
    }

    private void configureWindow(AppSettings value) {
        int display = selectedDisplay(value);
        if ((SDL_GetWindowFlags(window) & SDL_WINDOW_FULLSCREEN) != 0) {
            SDL_SetWindowFullscreen(window, false);
        }
        SDL_SetWindowSize(window, value.getWidth(), value.getHeight());
        if (value.isFullscreen() || value.getCenterWindow()) {
            int centered = SDL_WINDOWPOS_CENTERED_DISPLAY(display);
            SDL_SetWindowPosition(window, centered, centered);
        } else {
            SDL_SetWindowPosition(window, value.getWindowXPosition(), value.getWindowYPosition());
        }
        SDL_SetWindowResizable(window, value.isResizable());
        SDL_SetWindowTitle(window, value.getTitle());
        if (value.isFullscreen()) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                long modeAddress = 0;
                if (AppSettings.FULLSCREEN_MODE_EXCLUSIVE_FULLSCREEN.equals(value.getFullscreenMode())) {
                    SDL_DisplayMode mode = SDL_DisplayMode.calloc(stack);
                    if (!SDL_GetClosestFullscreenDisplayMode(display, value.getWidth(), value.getHeight(),
                            value.getFrequency() > 0 ? value.getFrequency() : 0f,
                            DisplayScaleUtils.requestsHighDensityFramebuffer(value.getDisplayScaleMode()), mode)) {
                        throw new IllegalStateException("No matching exclusive fullscreen mode: " + SDL_GetError());
                    }
                    modeAddress = mode.address();
                }
                if (!org.lwjgl.system.JNI.invokePPZ(window, modeAddress, SET_FULLSCREEN_MODE)
                        || !SDL_SetWindowFullscreen(window, true)) {
                    throw new IllegalStateException("Cannot enter Vulkan fullscreen mode: " + SDL_GetError());
                }
            }
        }
    }

    private void refreshDimensions(AppSettings applied) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            SDL_GetWindowSize(window, w, h);
            logicalWidth = w.get(0);
            logicalHeight = h.get(0);
            SDL_GetWindowSizeInPixels(window, w, h);
            applied.setResolution(w.get(0), h.get(0));
            getSettings().setResolution(w.get(0), h.get(0));
            SDL_GetWindowPosition(window, w, h);
            windowX = w.get(0);
            windowY = h.get(0);
        }
    }

    private final class WindowBackend extends PresentationBackend {
        private boolean metricsDirty;
        private boolean displayDirty;
        private boolean minimized;

        WindowBackend(VulkanDrv driver, AppSettings applied) {
            super(driver, applied, false);
            refreshDisplayHdr();
            initializePresentation();
        }

        private void refreshDisplayHdr() {
            setDisplayHdr(VulkanDisplayHdr.read(window));
        }

        @Override
        public boolean beforeFrame(SystemListener callbacks) {
            // Always pump events, even when a hidden window has timed out acquiring an image.
            boolean ready = !applied.isVSync() || minimized || prepareWindowInput();
            while (SDL_PollEvent(event)) {
                keyboard.onSDLEvent(event);
                mouse.onSDLEvent(event);
                if (joystick != null) {
                    joystick.onSDLEvent(event);
                }
                int type = event.type();
                if (type == SDL_EVENT_QUIT) {
                    callbacks.requestClose(false);
                } else if (type >= SDL_EVENT_WINDOW_FIRST && type <= SDL_EVENT_WINDOW_LAST
                        && event.window().windowID() == windowId) {
                    metricsDirty = true;
                    displayDirty |= VulkanDisplayHdr.changesDisplay(type);
                    switch (type) {
                        case SDL_EVENT_WINDOW_DISPLAY_CHANGED:
                            displayChanged();
                            break;
                        case SDL_EVENT_WINDOW_MINIMIZED:
                            minimized = true;
                            break;
                        case SDL_EVENT_WINDOW_RESTORED:
                            minimized = false;
                            break;
                        case SDL_EVENT_WINDOW_CLOSE_REQUESTED:
                            callbacks.requestClose(false);
                            break;
                        case SDL_EVENT_WINDOW_FOCUS_GAINED:
                            callbacks.gainFocus();
                            break;
                        case SDL_EVENT_WINDOW_FOCUS_LOST:
                            callbacks.loseFocus();
                            break;
                        default:
                            break;
                    }
                }
            }
            String title = pendingTitle;
            if (title != null) {
                SDL_SetWindowTitle(window, title);
                pendingTitle = null;
            }
            if (metricsDirty) {
                refreshDimensions(applied);
                if (displayDirty) {
                    refreshDisplayHdr();
                    displayDirty = false;
                }
                metricsDirty = false;
            }
            if (applied.getWidth() <= 0 || applied.getHeight() <= 0
                    || minimized) {
                return false;
            }
            return super.beforeFrame(callbacks) && ready;
        }

        @Override
        public void restart(AppSettings value) {
            super.restart(value);
            if (applied.isFullscreen() && applied.getWidth() == -1 && applied.getHeight() == -1) {
                SDL_DisplayMode current = SDL_GetCurrentDisplayMode(selectedDisplay(applied));
                if (current == null) {
                    throw new IllegalStateException("No current display mode: " + SDL_GetError());
                }
                applied.setResolution(current.w(), current.h());
                value.setResolution(current.w(), current.h());
            }
            configureWindow(value);
            displayDirty = true;
            metricsDirty = true;
        }
    }

    @Override
    protected void platformDestroyed() {
        if (event != null) {
            event.free();
            event = null;
        }
        if (window != 0) {
            SDL_DestroyWindow(window);
            window = 0;
            windowId = 0;
        }
        if (sdlInitialized) {
            SDL_QuitSubSystem(SDL_INIT_VIDEO | SDL_INIT_EVENTS);
            sdlInitialized = false;
        }
    }

    @Override
    public Type getType() {
        return Type.Display;
    }

    @Override
    public long getWindowHandle() {
        return window;
    }

    @Override
    public int getWindowId() {
        return windowId;
    }

    @Override
    public KeyInput getKeyInput() {
        return keyboard;
    }

    @Override
    public MouseInput getMouseInput() {
        return mouse;
    }

    @Override
    public JoyInput getJoyInput() {
        if (joystick == null) {
            joystick = new SdlJoystickInput(getSettings());
        }
        return joystick;
    }

    @Override
    public Vector2f getMouseInputScale(Vector2f store) {
        Vector2f result = store == null ? new Vector2f() : store;
        return result.set((float) getFramebufferWidth() / Math.max(logicalWidth, 1),
                (float) getFramebufferHeight() / Math.max(logicalHeight, 1));
    }

    @Override
    public int getWindowXPosition() {
        return windowX;
    }

    @Override
    public int getWindowYPosition() {
        return windowY;
    }

    @Override
    public void setTitle(String title) {
        super.setTitle(title);
        pendingTitle = title;
    }

    @Override
    public Displays getDisplays() {
        Displays result = new Displays();
        if (window == 0) {
            return result;
        }
        IntBuffer displays = SDL_GetDisplays();
        if (displays != null) {
            try {
                for (int i = 0; i < displays.remaining(); i++) {
                    int id = displays.get(i);
                    int index = result.addNewMonitor(Integer.toUnsignedLong(id));
                    SDL_DisplayMode mode = SDL_GetCurrentDisplayMode(id);
                    if (mode != null) {
                        result.setInfo(index, SDL_GetDisplayName(id), mode.w(), mode.h(), Math.round(mode.refresh_rate()));
                    }
                    if (id == SDL_GetPrimaryDisplay()) {
                        result.setPrimaryDisplay(index);
                    }
                }
            } finally {
                org.lwjgl.sdl.SDLStdinc.SDL_free(displays);
            }
        }
        return result;
    }

    @Override
    public int getPrimaryDisplay() {
        Displays displays = getDisplays();
        for (int i = 0; i < displays.size(); i++) {
            if (displays.get(i).isPrimary()) {
                return i;
            }
        }
        return -1;
    }
}
