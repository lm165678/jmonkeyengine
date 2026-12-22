/*
 * Copyright (c) 2009-2025 jMonkeyEngine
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
package com.jme3.system;

import com.jme3.renderer.ProjectRenderSettings;
import com.jme3.renderer.rgi.pso.RGIPSOSettings;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/**
 * <code>AppSettings</code> provides a store of configuration
 * to be used by the application.
 * <p>
 * By default only the {@link JmeContext context} uses the configuration,
 * however the user may set and retrieve the settings as well.
 * The settings can be stored either in the Java preferences
 * (using {@link #save(java.lang.String) }) or
 * a .properties file (using {@link #save(java.io.OutputStream) }).
 *
 * @author Kirill Vainer
 */
public final class AppSettings extends HashMap<String, Object> {

    private static final long serialVersionUID = 1L;

    private static final Logger logger = Logger.getLogger(AppSettings.class.getName());

    private static final AppSettings defaults = new AppSettings(false);

    // Runtime-only: preserve the defining loader of a context supplied by an SDK/plugin.
    // Keeping Class outside the settings map also keeps properties persistence portable.
    private transient Class<? extends JmeContext> customRendererClass;

    /**
     * Do not request display scaling support on platforms where the backend can
     * opt out.
     */
    public static final float DISPLAY_SCALE_DISABLED = 0f;

    /**
     * Request the native-density framebuffer and expose physical framebuffer
     * pixels as the application coordinate system.
     */
    public static final float DISPLAY_SCALE_NATIVE_PIXELS = -1f;

    /**
     * Request the native-density framebuffer while keeping cameras, GUI,
     * picking, and input in DPI-aware logical coordinates.
     */
    public static final float DISPLAY_SCALE_DPI_AWARE = 1f;

    /**
     * Use borderless fullscreen desktop mode when fullscreen is enabled.
     *
     * @see #setFullscreenMode(java.lang.String)
     */
    public static final String FULLSCREEN_MODE_BORDERLESS_WINDOW = "BorderlessWindow";

    /**
     * Use an exclusive fullscreen display mode when fullscreen is enabled.
     *
     * @see #setFullscreenMode(java.lang.String)
     */
    public static final String FULLSCREEN_MODE_EXCLUSIVE_FULLSCREEN = "ExclusiveFullscreen";

    /**
     * Use LWJGL as the display system and force using the OpenGL2.0 renderer.
     * <p>
     * If the underlying system does not support OpenGL2.0, then the context
     * initialization will throw an exception.
     *
     * @see AppSettings#setRenderer(java.lang.String)
     */
    @Deprecated
    public static final String LWJGL_OPENGL2 = "LWJGL-OpenGL2";

    /**
     * Use LWJGL as the display system and force using the core OpenGL3.2 renderer.
     * <p>
     * If the underlying system does not support OpenGL3.2, then the context
     * initialization will throw an exception. Note that currently jMonkeyEngine
     * does not have any shaders that support OpenGL3.2 therefore this
     * option is not useful.
     * <p>
     * Note: OpenGL 3.2 is used to give 3.x support to Mac users.
     *
     * @deprecated Previously meant 3.2, use LWJGL_OPENGL32 or LWJGL_OPENGL30
     * @see AppSettings#setRenderer(java.lang.String)
     */
    @Deprecated
    public static final String LWJGL_OPENGL3 = "LWJGL-OpenGL3";

    /**
     * Use LWJGL as the display system and force using the core OpenGL3.0 renderer.
     * <p>
     * If the underlying system does not support OpenGL3.0, then the context
     * initialization will throw an exception. Note that currently jMonkeyEngine
     * does not have any shaders that support OpenGL3.0 therefore this
     * option is not useful.
     * </p>
     *
     * @see AppSettings#setRenderer(java.lang.String)
     */
    @Deprecated
    public static final String LWJGL_OPENGL30 = "LWJGL-OpenGL30";

    /**
     * Use LWJGL as the display system and force using the core OpenGL3.1 renderer.
     * <p>
     * If the underlying system does not support OpenGL3.1, then the context
     * initialization will throw an exception. Note that currently jMonkeyEngine
     * does not have any shaders that support OpenGL3.0 therefore this
     * option is not useful.
     * </p>
     *
     * @see AppSettings#setRenderer(java.lang.String)
     */
    @Deprecated
    public static final String LWJGL_OPENGL31 = "LWJGL-OpenGL31";

    /**
     * Use LWJGL as the display system and force using the core OpenGL3.2 renderer.
     * <p>
     * If the underlying system does not support OpenGL3.2, then the context
     * initialization will throw an exception. Note that currently jMonkeyEngine
     * does not have any shaders that support OpenGL3.2 therefore this
     * option is not useful.
     * <p>
     * Note: OpenGL 3.2 is used to give 3.x support to Mac users.
     *
     * @see AppSettings#setRenderer(java.lang.String)
     */
    public static final String LWJGL_OPENGL32 = LWJGL_OPENGL3;

    /**
     * Use LWJGL as the display system and force using the OpenGL3.3 renderer.
     * <p>
     * If the underlying system does not support OpenGL3.3, then the context
     * initialization will throw an exception.
     *
     * @see AppSettings#setRenderer(java.lang.String)
     */
    public static final String LWJGL_OPENGL33 = "LWJGL-OpenGL33";

    /** Native Vulkan1.0; requires the optional jme3-vulkan desktop module. */
    public static final String VULKAN_10 = "Vulkan-1.0";
    /** Native Vulkan1.1; unsupported loader/device versions fail explicitly. */
    public static final String VULKAN_11 = "Vulkan-1.1";
    /** Native Vulkan1.2; unsupported loader/device versions fail explicitly. */
    public static final String VULKAN_12 = "Vulkan-1.2";
    /** Native Vulkan1.3; unsupported loader/device versions fail explicitly. */
    public static final String VULKAN_13 = "Vulkan-1.3";
    /** Native Vulkan1.4; unsupported loader/device versions fail explicitly. */
    public static final String VULKAN_14 = "Vulkan-1.4";

    /**
     * Whether the selected standard desktop renderer is Vulkan. Custom contexts
     * retain their own backend routing and are not inferred from their class name.
     * Configure before creating a context; backend changes require recreation.
     * Existing OpenGL/ANGLE defaults are unchanged.
     * <pre>{@code
     * // 第一步：选择 Vulkan 后端及所需 API 版本，不会隐式降级到 OpenGL。
     * settings.setRenderer(AppSettings.VULKAN_13);
     * settings.setRgiBypass(true);
     * // 第二步：正常 app.start() 创建原生窗口，离屏启动仍使用相同版本。
     * app.setSettings(settings);
     * app.start();
     * // 第三步：切回 OpenGL 时停止应用，用新上下文和原来的 GL 设置重新创建。
     * settings.setRenderer(AppSettings.LWJGL_OPENGL43);
     * }</pre>
     * @return true for the standard Vulkan renderer identifiers
     */
    public boolean isVulkanRenderer() {
        return getRenderer() != null && getRenderer().startsWith("Vulkan-");
    }

    /**
     * Request a second compute-capable Vulkan queue at device creation.
     * Set before starting the application. Changes require device recreation.
     * By default the startup classpath asset Render/project.properties supplies
     * vulkan.asyncCompute (default false). An explicit value overrides the asset.
     * Other backends ignore the request. Existing passes keep their queue.
     * <pre>{@code
     * // 第一步：在 SDK 项目属性 Render → Async Compute 保存设置，或在启动前覆盖。
     * AppSettings settings = new AppSettings(true);
     * settings.setRenderer(AppSettings.VULKAN_13);
     * settings.setVulkanAsyncComputeEnabled(true);
     * app.setSettings(settings);
     * app.setShowSettings(false);
     * app.start();
     * // 第二步：在 simpleInitApp 检查是否取得第二条队列，失败时沿用单队列。
     * boolean active = renderer.getCaps().contains(Caps.AsyncComputeQueue);
     * // 第三步：下次启动前传 false 强制关闭，或删除覆盖以恢复项目配置。
     * settings.remove("VulkanAsyncCompute");
     * }</pre>
     * @param enabled whether to request an additional queue
     */
    public void setVulkanAsyncComputeEnabled(boolean enabled) {
        putBoolean("VulkanAsyncCompute", enabled);
    }

    /**
     * Resolve the startup request, reading the project asset when no override
     * is present. Use Caps.AsyncComputeQueue on the render thread at runtime.
     * @return the requested state before hardware fallback
     */
    public boolean isVulkanAsyncComputeEnabled() {
        return containsKey("VulkanAsyncCompute") ? getBoolean("VulkanAsyncCompute")
                : ProjectRenderSettings.loadVulkanAsyncCompute();
    }

    /**
     * Requested Vulkan API version encoded as major&lt;&lt;22 | minor&lt;&lt;12.
     * Custom Vulkan contexts may set the integer VulkanApiVersion key; absent
     * configuration uses1.0. The normal application API is setRenderer with a
     * VULKAN constant, as shown in isVulkanRenderer's example.
     * @return encoded Vulkan API version, never an automatic device downgrade
     */
    public int getVulkanApiVersion() {
        if (isVulkanRenderer()) {
            String version = getRenderer().substring("Vulkan-".length());
            if (!version.matches("1\\.[0-4]")) {
                throw new IllegalArgumentException("Unsupported Vulkan renderer: " + getRenderer());
            }
            return (1 << 22) | ((version.charAt(2) - '0') << 12);
        }
        int configured = getInteger("VulkanApiVersion");
        return configured == 0 ? 1 << 22 : configured;
    }

    /**
     * Use LWJGL as the display system and force using the OpenGL4.0 renderer.
     * <p>
     * If the underlying system does not support OpenGL4.0, then the context
     * initialization will throw an exception.
     *
     * @deprecated Use LWJGL_OPENGL40
     * @see AppSettings#setRenderer(java.lang.String)
     */
    @Deprecated
    public static final String LWJGL_OPENGL4 = "LWJGL-OpenGL4";

    /**
     * Use LWJGL as the display system and force using the OpenGL4.0 renderer.
     * <p>
     * If the underlying system does not support OpenGL4.0, then the context
     * initialization will throw an exception.
     *
     * @see AppSettings#setRenderer(java.lang.String)
     */
    public static final String LWJGL_OPENGL40 = LWJGL_OPENGL4;

    /**
     * Use LWJGL as the display system and force using the OpenGL4.1 renderer.
     * <p>
     * If the underlying system does not support OpenGL4.1, then the context
     * initialization will throw an exception.
     *
     * @see AppSettings#setRenderer(java.lang.String)
     */
    public static final String LWJGL_OPENGL41 = "LWJGL-OpenGL41";

    /**
     * Use LWJGL as the display system and force using the OpenGL4.2 renderer.
     * <p>
     * If the underlying system does not support OpenGL4.2, then the context
     * initialization will throw an exception.
     *
     * @see AppSettings#setRenderer(java.lang.String)
     */
    public static final String LWJGL_OPENGL42 = "LWJGL-OpenGL42";

    /**
     * Use LWJGL as the display system and force using the OpenGL4.3 renderer.
     * <p>
     * If the underlying system does not support OpenGL4.3, then the context
     * initialization will throw an exception.
     *
     * @see AppSettings#setRenderer(java.lang.String)
     */
    public static final String LWJGL_OPENGL43 = "LWJGL-OpenGL43";

    /**
     * Use LWJGL as the display system and force using the OpenGL4.4 renderer.
     * <p>
     * If the underlying system does not support OpenGL4.4, then the context
     * initialization will throw an exception.
     *
     * @see AppSettings#setRenderer(java.lang.String)
     */
    public static final String LWJGL_OPENGL44 = "LWJGL-OpenGL44";

    /**
     * Use LWJGL as the display system and force using the OpenGL4.5 renderer.
     * <p>
     * If the underlying system does not support OpenGL4.5, then the context
     * initialization will throw an exception.
     *
     * @see AppSettings#setRenderer(java.lang.String)
     */
    public static final String LWJGL_OPENGL45 = "LWJGL-OpenGL45";

    /**
     * Use the LWJGL OpenAL based renderer for audio capabilities.
     *
     * @see AppSettings#setAudioRenderer(java.lang.String)
     * @deprecated Use {@link #OPENAL} instead.
     */
    @Deprecated
    public static final String LWJGL_OPENAL = "LWJGL";

    public static final String ANGLE_GLES3 = "ANGLE_GLES3";

    /**
     * Use the default OpenAL renderer for the current platform.
     *
     * @see AppSettings#setAudioRenderer(java.lang.String)
     */
    public static final String OPENAL = "OPENAL";

    /**
     * Disable the on-screen virtual gamepad entirely.
     *
     * @see #setVirtualJoystick(String)
     */
    public static final String VIRTUAL_JOYSTICK_DISABLED = "VirtualJoystickDisabled";

    /**
     * Always display the full virtual gamepad, even on desktop and even when a
     * hardware gamepad is detected.
     *
     * @see #setVirtualJoystick(String)
     */
    public static final String VIRTUAL_JOYSTICK_ENABLED = "VirtualJoystickEnabled";

    /**
     * Display the full virtual gamepad automatically on mobile when no
     * hardware gamepad is detected.
     *
     * @see #setVirtualJoystick(String)
     */
    public static final String VIRTUAL_JOYSTICK_AUTO = "VirtualJoystickAuto";

    /**
     * Use the fixed Xbox-like virtual joystick layout.
     *
     * @see #setVirtualJoystickDefaultLayout(String)
     */
    public static final String VIRTUAL_JOYSTICK_LAYOUT_XBOX = "Xbox";

    /**
     * Use a virtual joystick layout that only displays bound controls.
     *
     * @see #setVirtualJoystickDefaultLayout(String)
     */
    public static final String VIRTUAL_JOYSTICK_LAYOUT_DYNAMIC = "Dynamic";


    /**
     * Use the Android MediaPlayer / SoundPool based renderer for Android audio capabilities.
     * <p>
     * NOTE: Supports Android 2.2+ platforms.
     *
     * @see AppSettings#setAudioRenderer(java.lang.String)
     * @deprecated This audio renderer has too many limitations. Use {@link #OPENAL} instead.
     */
    @Deprecated
    public static final String ANDROID_MEDIAPLAYER = "MediaPlayer";

    /**
     * Use the OpenAL Soft based renderer for Android audio capabilities.
     * <p>
     * NOTE: Only to be used on Android 2.3+ platforms due to using OpenSL.
     *
     * @see AppSettings#setAudioRenderer(java.lang.String)
     * @deprecated Use {@link #OPENAL} instead.
     */
    @Deprecated
    public static final String ANDROID_OPENAL_SOFT = "OpenAL_SOFT";

    /**
     * Use JogAmp's JOGL as the display system, with the OpenGL forward compatible profile
     * <p>
     * N.B: This backend is EXPERIMENTAL
     *
     * @see AppSettings#setRenderer(java.lang.String)
     * @deprecated Use LWJGL 
     */
    @Deprecated
    public static final String JOGL_OPENGL_FORWARD_COMPATIBLE = "JOGL_OPENGL_FORWARD_COMPATIBLE";

    /**
     * Use JogAmp's JOGL as the display system, with the backward compatible profile
     * <p>
     * N.B: This backend is EXPERIMENTAL
     *
     * @see AppSettings#setRenderer(java.lang.String)
     * @deprecated Use LWJGL 
     */
    @Deprecated
    public static final String JOGL_OPENGL_BACKWARD_COMPATIBLE = "JOGL_OPENGL_BACKWARD_COMPATIBLE";

    /**
     * Use JogAmp's JOAL as the audio renderer.
     * <p>
     * N.B: This backend is EXPERIMENTAL
     *
     * @see AppSettings#setAudioRenderer(java.lang.String)
     * @deprecated Use {@link #OPENAL} instead.
     */
    @Deprecated
    public static final String JOAL = "JOAL";

    /**
     * Map joysticks to Xbox-like layout.
     */
    public static final String JOYSTICKS_XBOX_MAPPER = "JOYSTICKS_XBOX_MAPPER";

    /**
     * Map joysticks to an Xbox-like layout, with fallback to raw if the joystick is not recognized.
     */
    public static final String JOYSTICKS_XBOX_WITH_FALLBACK_MAPPER = "JOYSTICKS_XBOX_WITH_FALLBACK_MAPPER";

    /**
     * Map joysticks to an Xbox-like layout using the legacy jME input
     */
    public static final String JOYSTICKS_XBOX_LEGACY_MAPPER = "JOYSTICKS_XBOX_LEGACY_MAPPER";

    /**
     * Map joysticks using the legacy jME mapper and input.
     */
    public static final String JOYSTICKS_LEGACY_MAPPER = "JOYSTICKS_LEGACY_MAPPER";

    /**
     * Don't map joysticks, use raw events instead (ie. bring your own mapper)
     */
    public static final String JOYSTICKS_RAW_MAPPER = "JOYSTICKS_RAW_MAPPER";

    static {
        defaults.put("Display", 0);
        defaults.put("CenterWindow", true);
        defaults.put("Width", 1440);
        defaults.put("Height", 900);
        defaults.put("WindowWidth", Integer.MIN_VALUE);
        defaults.put("WindowHeight", Integer.MIN_VALUE);
        defaults.put("BitsPerPixel", 32);
        defaults.put("Frequency", 0);
        defaults.put("DepthBits", 24);
        defaults.put("StencilBits", 0);
        defaults.put("Samples", 0);
        defaults.put("Fullscreen", false);
        defaults.put("FullscreenMode", FULLSCREEN_MODE_BORDERLESS_WINDOW);
        defaults.put("Title", JmeVersion.FULL_NAME);
        defaults.put("Renderer", ANGLE_GLES3);
        defaults.put("AudioRenderer", OPENAL);
        defaults.put("DisableJoysticks", false);
        defaults.put("UseInput", true);
        defaults.put("VSync", true);
        defaults.put("FrameRate", -1);
        defaults.put("SettingsDialogImage", "/com/jme3/app/Monkey.png");
        defaults.put("MinHeight", 0);
        defaults.put("MinWidth", 0);
        defaults.put("GammaCorrection", true);
        defaults.put("ShaderSrgbOutput", true);
        defaults.put("SrgbOutputDithering", false);
        defaults.put("HdrDisplayOutput", false);
        defaults.put("Resizable", true);
        defaults.put("GpuScene", true);
        defaults.put("RgiBypass", true);
        defaults.put("RgiVertexBudgetMiB", 64);
        defaults.put("RgiImageBudgetMiB", 2048);
        defaults.put("GpuSceneBindless", true);
        defaults.put("SwapBuffers", true);
        defaults.put("UseRetinaFrameBuffer", false);
        defaults.put("WindowYPosition", 0);
        defaults.put("WindowXPosition", 0);
        defaults.put("X11PlatformPreferred", false);
        defaults.put("JoysticksMapper", JOYSTICKS_XBOX_MAPPER);
        defaults.put("JoysticksTriggerToButtonThreshold", 0.5f);
        defaults.put("JoysticksAxisJitterThreshold", 0.0001f);
        defaults.put("SDLGameControllerDBResourcePath", "");
        defaults.put("OnDeviceJoystickRumble", false);
        defaults.put("UseAndroidSensorJoystick", false);
        defaults.put("VirtualJoystick", VIRTUAL_JOYSTICK_AUTO);
        defaults.put("VirtualJoystickDefaultLayout", VIRTUAL_JOYSTICK_LAYOUT_DYNAMIC);
        //  defaults.put("Icons", null);
    }

    /**
     * Selects direct backend execution or the optional application/device thread
     * split at startup. True preserves the existing single-thread path. False
     * records high-level rendering on GameThread and executes it on the native
     * context owner. The first context integration supports LWJGL3 OpenGL4.3+
     * offscreen contexts; other context types fail explicitly. No shader or
     * lighting model changes are implied. Create a fresh context to restore or
     * switch modes; live context restart is not supported by this initial path.
     *
     * <pre>{@code
     * // 第一步：启动前选择 GL4.3+ 和两线程执行。
     * AppSettings settings = new AppSettings(true);
     * settings.setRenderer(AppSettings.LWJGL_OPENGL43);
     * settings.setRgiBypass(false);
     * app.setSettings(settings);
     * // 第二步：当前先使用离屏上下文；场景、材质和 FrameGraph API 沿用原写法。
     * app.start(JmeContext.Type.OffscreenSurface);
     * // 第三步：正常 stop 并等待上下文销毁，再创建新应用恢复旧路径。
     * // newSettings.setRgiBypass(true);  // 默认值，兼容未保存该键的旧设置。
     * }</pre>
     * @param bypass true for direct execution, false for supported two-thread contexts
     */
    public void setRgiBypass(boolean bypass) {
        putBoolean("RgiBypass", bypass);
    }

    /**
     * Resolve pipeline settings for a new device. Explicit settings override JVM
     * options, then classpath PSO/project.properties. A development capture is
     * local to an unpacked project. Neither its id nor its paths are inherited
     * from the launch dialog's user preferences. All features default to off.
     * The renderer resolves this once at startup. Avoid calling it from a draw.
     * <pre>{@code
     * // 第一步：纯 Java 项目在 start 前配置。SDK 项目可直接沿用项目属性。
     * AppSettings settings = new AppSettings(true);
     * settings.setRenderer(AppSettings.VULKAN_13);
     * settings.setPsoDirectory("PSO"); // 使用外部目录时指定，使用 SDK 项目资源时省略
     * // 第二步：开发时采集，正常退出时保存。发布时从同一批描述预热。
     * if (developerCapture) {
     *     settings.setPsoCollection("Scenes/Atrium");
     * } else {
     *     settings.setPsoCollection("");
     *     settings.setPsoLoadEnabled(true);
     *     settings.setPsoPreload("Scenes/Atrium"); // 可省略，改为按需调用 preloadPSOList
     *     settings.setPsoIdleEntries(32);
     * }
     * // 第三步：传入配置，启动应用。
     * app.setSettings(settings);
     * app.start();
     * // 第四步：移除自定义配置，或清空采集、预热 ID 并关闭加载后重建设备。
     * }</pre>
     * @return a new configuration snapshot, independent of other applications
     */
    public RGIPSOSettings getPsoSettings() {
        return RGIPSOSettings.resolve(this);
    }

    /**
     * Select a development capture before creating the device.
     * @param fileId list id, or an empty string to disable capture
     * @see #getPsoSettings()
     */
    public void setPsoCollection(String fileId) {
        putString("PsoCollect", fileId);
    }

    private static boolean isPsoOption(String key) {
        switch (key) {
            case "PsoCollect":
            case "PsoLoad":
            case "PsoPreload":
            case "PsoDirectory":
            case "PsoCacheDirectory":
            case "PsoIdleEntries":
            case "PsoDiagnostics":
                return true;
            default:
                return false;
        }
    }

    /**
     * Enable explicit list loads and the local device cache. An explicit
     * startup list can also enable preloading.
     * @param enabled true to allow programmatic preloading
     * @see #getPsoSettings()
     */
    public void setPsoLoadEnabled(boolean enabled) {
        putBoolean("PsoLoad", enabled);
    }

    /**
     * @param fileIds comma-separated startup list ids, empty for manual loads only
     * @see #getPsoSettings()
     */
    public void setPsoPreload(String fileIds) {
        putString("PsoPreload", fileIds);
    }

    /**
     * @param directory directory of portable lists and descriptions, overriding
     *                  the project location (writable for development captures)
     * @see #getPsoSettings()
     */
    public void setPsoDirectory(String directory) {
        putString("PsoDirectory", directory);
    }

    /**
     * @param directory local device cache directory, empty for memory only
     * @see #getPsoSettings()
     */
    public void setPsoCacheDirectory(String directory) {
        putString("PsoCacheDirectory", directory);
    }

    /**
     * @param enabled true to report PSO preparation and transfer counts at device shutdown
     * @see #getPsoSettings()
     */
    public void setPsoDiagnostics(boolean enabled) {
        putBoolean("PsoDiagnostics", enabled);
    }

    /**
     * @param count maximum entries to retain after list release, zero by default
     * @see #getPsoSettings()
     */
    public void setPsoIdleEntries(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("Negative PSO idle limit");
        }
        putInteger("PsoIdleEntries", count);
    }

    /** @return startup execution policy; absent keys retain the direct path */
    public boolean isRgiBypass() {
        return !containsKey("RgiBypass") || getBoolean("RgiBypass");
    }

    /**
     * Sets the startup live copied-vertex budget for the recorded path, in MiB.
     * Default64, range1..1024. It does not alter mesh detail, shader quality or
     * the direct path. See {@link #setRgiBypass(boolean)} for startup/lifecycle.
     * @param mebibytes maximum live vertex payloads, including in-flight versions
     */
    public void setRgiVertexBudgetMiB(int mebibytes) {
        if (mebibytes < 1 || mebibytes > 1024) {
            throw new IllegalArgumentException("Recorded vertex budget must be 1..1024 MiB");
        }
        putInteger("RgiVertexBudgetMiB", mebibytes);
    }

    /** @return configured vertex budget, or64 for older settings */
    public int getRgiVertexBudgetMiB() {
        return containsKey("RgiVertexBudgetMiB") ? getInteger("RgiVertexBudgetMiB") : 64;
    }

    /**
     * Sets the startup live-image budget for the recorded path, in MiB.
     * Default2048, range16..8192. Larger render targets and retained lightmaps
     * may need more memory. This limits resource versions; it changes no texture
     * resolution, lighting or render quality. Allocation failures remain explicit.
     *
     * <pre>{@code
     * // 第一步：在相同画质下检查日志报告的资源峰值和可用内存。
     * // 第二步：启动前为实际工作量设置有界预算，例如高分辨率场景。
     * settings.setRgiImageBudgetMiB(4096);
     * settings.setRgiVertexBudgetMiB(64);
     * // 第三步：正常关闭旧上下文，再用这些设置启动；运行时不改变预算。
     * }</pre>
     * @param mebibytes maximum live image versions including potential mipmaps
     */
    public void setRgiImageBudgetMiB(int mebibytes) {
        if (mebibytes < 16 || mebibytes > 8192) {
            throw new IllegalArgumentException("Recorded image budget must be 16..8192 MiB");
        }
        putInteger("RgiImageBudgetMiB", mebibytes);
    }

    /** @return configured image budget, or2048 for older settings */
    public int getRgiImageBudgetMiB() {
        return containsKey("RgiImageBudgetMiB") ? getInteger("RgiImageBudgetMiB") : 2048;
    }

    /**
     * Create a new instance of <code>AppSettings</code>.
     * <p>
     * If <code>loadDefaults</code> is true, then the default settings
     * will be set on the AppSettings.
     * Use false if you want to change some settings but you would like the
     * application to load settings from previous launches.
     *
     * @param loadDefaults If default settings are to be loaded.
     */
    public AppSettings(boolean loadDefaults) {
        if (loadDefaults) {
            putAll(defaults);
        }
    }

    /**
     * Copies all settings from <code>other</code> to <code>this</code>
     * AppSettings.
     * <p>
     * Any settings that are specified in other will overwrite settings
     * set on this AppSettings.
     *
     * @param other The AppSettings to copy the settings from
     */
    public void copyFrom(AppSettings other) {
        if (other.containsKey("Renderer")) {
            customRendererClass = other.getCustomRendererClass();
        }
        this.putAll(other);
    }

    /**
     * Same as {@link #copyFrom(com.jme3.system.AppSettings) }, except
     * doesn't overwrite settings that are already set.
     *
     * @param other  The AppSettings to merge the settings from
     */
    public void mergeFrom(AppSettings other) {
        if (!containsKey("Renderer") && other.containsKey("Renderer")) {
            customRendererClass = other.getCustomRendererClass();
        }
        for (String key : other.keySet()) {
            if (!this.containsKey(key)) {
                put(key, other.get(key));
            }
        }
    }

    /**
     * Loads the settings from the given properties input stream.
     *
     * @param in The InputStream to load from
     * @throws IOException If an IOException occurs
     *
     * @see #save(java.io.OutputStream)
     */
    public void load(InputStream in) throws IOException {
        Properties props = new Properties();
        props.load(in);
        for (Map.Entry<Object, Object> entry : props.entrySet()) {
            String key = (String) entry.getKey();
            String val = (String) entry.getValue();
            if (val != null) {
                val = val.trim();
            }
            if (key.endsWith("(int)")) {
                key = key.substring(0, key.length() - 5);
                int iVal = Integer.parseInt(val);
                putInteger(key, iVal);
            } else if (key.endsWith("(string)")) {
                putString(key.substring(0, key.length() - 8), val);
            } else if (key.endsWith("(bool)")) {
                boolean bVal = Boolean.parseBoolean(val);
                putBoolean(key.substring(0, key.length() - 6), bVal);
            } else if (key.endsWith("(float)")) {
                float fVal = Float.parseFloat(val);
                putFloat(key.substring(0, key.length() - 7), fVal);
            } else {
                throw new IOException("Cannot parse key: " + key);
            }
        }
    }

    /**
     * Saves all settings to the given properties output stream.
     *
     * @param out The OutputStream to write to
     * @throws IOException If an IOException occurs
     *
     * @see #load(java.io.InputStream)
     */
    public void save(OutputStream out) throws IOException {
        Properties props = new Properties();
        for (Map.Entry<String, Object> entry : entrySet()) {
            Object val = entry.getValue();
            String type;
            if (val instanceof Integer) {
                type = "(int)";
            } else if (val instanceof String) {
                type = "(string)";
            } else if (val instanceof Boolean) {
                type = "(bool)";
            } else if (val instanceof Float) {
                type = "(float)";
            } else {
                // See the note in the AppSettings.save(String)
                // method regarding object type settings.
                continue;
            }
            props.setProperty(entry.getKey() + type, val.toString());
        }
        props.store(out, "jME3 AppSettings");
    }

    /**
     * Loads settings previously saved in the Java preferences.
     *
     * @param preferencesKey The preferencesKey previously used to save the settings.
     * @throws BackingStoreException If an exception occurs with the preferences
     *
     * @see #save(java.lang.String)
     */
    public void load(String preferencesKey) throws BackingStoreException {
        Preferences prefs = Preferences.userRoot().node(preferencesKey);
        String[] keys = prefs.keys();
        if (keys != null) {
            for (String key : keys) {
                if (key.startsWith("Pso", 2) && isPsoOption(key.substring(2))) {
                    continue;
                }
                if (key.charAt(1) == '_') {
                    // Try loading using new method
                    switch (key.charAt(0)) {
                        case 'I':
                            put(key.substring(2), prefs.getInt(key, 0));
                            break;
                        case 'F':
                            put(key.substring(2), prefs.getFloat(key, 0f));
                            break;
                        case 'S':
                            put(key.substring(2), prefs.get(key, null));
                            break;
                        case 'B':
                            put(key.substring(2), prefs.getBoolean(key, false));
                            break;
                        default:
                            throw new UnsupportedOperationException(
                                "Undefined setting type: " + key.charAt(0)
                            );
                    }
                } else {
                    // Use old method for compatibility with older preferences
                    // TODO: Remove when no longer necessary
                    Object defaultValue = defaults.get(key);
                    if (defaultValue instanceof Integer) {
                        put(key, prefs.getInt(key, (Integer) defaultValue));
                    } else if (defaultValue instanceof String) {
                        put(key, prefs.get(key, (String) defaultValue));
                    } else if (defaultValue instanceof Boolean) {
                        put(key, prefs.getBoolean(key, (Boolean) defaultValue));
                    }
                }
            }
        }
    }

    /**
     * Saves settings into the Java preferences.
     * <p>
     * On the Windows operating system, the preferences are saved in the registry
     * at the following key:<br>
     * <code>HKEY_CURRENT_USER\Software\JavaSoft\Prefs\[preferencesKey]</code>
     *
     * @param preferencesKey The preferences key to save at. Generally the
     * application's unique name.
     *
     * @throws BackingStoreException If an exception occurs with the preferences
     */
    public void save(String preferencesKey) throws BackingStoreException {
        Preferences prefs = Preferences.userRoot().node(preferencesKey);

        // Clear any previous settings set before saving, this will
        // purge any other parameters set in older versions of the app, so
        // that they don't leak onto the AppSettings of newer versions.
        prefs.clear();

        for (String key : keySet()) {
            // Developer capture must never leak through a shared display profile.
            if (isPsoOption(key)) {
                continue;
            }
            Object val = get(key);
            if (val instanceof Integer) {
                prefs.putInt("I_" + key, (Integer) val);
            } else if (val instanceof Float) {
                prefs.putFloat("F_" + key, (Float) val);
            } else if (val instanceof String) {
                prefs.put("S_" + key, (String) val);
            } else if (val instanceof Boolean) {
                prefs.putBoolean("B_" + key, (Boolean) val);
            }
            // NOTE: Ignore any parameters of unsupported types instead
            // of throwing exception. This is specifically for handling
            // BufferedImage which is used in setIcons(), as you do not
            // want to export such data in the preferences.
        }

        // Ensure the data is properly written into preferences before
        // continuing.
        prefs.sync();
    }

    /**
     * Get an integer from the settings.
     * <p>
     * If the key is not set, then 0 is returned.
     *
     * @param key the key of an integer setting
     * @return the corresponding value, or 0 if not set
     */
    public int getInteger(String key) {
        return getInteger(key, 0);
    }

    /**
     * Get an integer from the settings.
     * <p>
     * If the key is not set, or the stored value is not an Integer, then the
     * provided default value is returned.
     *
     * @param key the key of an integer setting
     * @param defaultValue the value to return if the key is not found or the
     * value is not an integer
     */
    public int getInteger(String key, int defaultValue) {
        Object val = get(key);
        if (val == null) {
            return defaultValue;
        }
        return (Integer) val;
    }

    /**
     * Get a boolean from the settings.
     * <p>
     * If the key is not set, then false is returned.
     *
     * @param key the key of a boolean setting
     * @return the corresponding value, or false if not set
     */
    public boolean getBoolean(String key) {
        return getBoolean(key, false);
    }

    /**
     * Get a boolean from the settings.
     * <p>
     * If the key is not set, or the stored value is not a Boolean, then the
     * provided default value is returned.
     *
     * @param key the key of a boolean setting
     * @param defaultValue the value to return if the key is not found or the
     * value is not a boolean
     */
    public boolean getBoolean(String key, boolean defaultValue) {
        Object val = get(key);
        if (val == null) {
            return defaultValue;
        }
        return (Boolean) val;
    }

    /**
     * Get a string from the settings.
     * <p>
     * If the key is not set, then null is returned.
     *
     * @param key the key of a string setting
     * @return the corresponding value, or null if not set
     */
    public String getString(String key) {
        return getString(key, null);
    }

    /**
     * Get a string from the settings.
     * <p>
     * If the key is not set, or the stored value is not a String, then the
     * provided default value is returned.
     *
     * @param key the key of a string setting
     * @param defaultValue the value to return if the key is not found or the
     * value is not a string
     */
    public String getString(String key, String defaultValue) {
        Object val = get(key);
        if (val == null) {
            return defaultValue;
        }
        return (String) val;
    }

    /**
     * Get a float from the settings.
     * <p>
     * If the key is not set, then 0.0 is returned.
     *
     * @param key the key of a float setting
     * @return the corresponding value, or 0 if not set
     */
    public float getFloat(String key) {
        return getFloat(key, 0f);
    }

    /**
     * Get a float from the settings.
     * <p>
     * If the key is not set, or the stored value is not a Float, then the
     * provided default value is returned.
     *
     * @param key the key of a float setting
     * @param defaultValue the value to return if the key is not found or the
     * value is not a float
     */
    public float getFloat(String key, float defaultValue) {
        Object val = get(key);
        if (val == null) {
            return defaultValue;
        }
        return (Float) val;
    }

    /**
     * Set an integer on the settings.
     *
     * @param key the desired key
     * @param value the desired integer value
     */
    public void putInteger(String key, int value) {
        put(key, value);
    }

    /**
     * Set a boolean on the settings.
     *
     * @param key the desired key
     * @param value the desired boolean value
     */
    public void putBoolean(String key, boolean value) {
        put(key, value);
    }

    /**
     * Set a string on the settings.
     *
     * @param key the desired key
     * @param value the desired string value
     */
    public void putString(String key, String value) {
        put(key, value);
    }

    /**
     * Set a float on the settings.
     *
     * @param key the desired key
     * @param value the desired float value
     */
    public void putFloat(String key, float value) {
        put(key, value);
    }

    /**
     * Enable or disable mouse emulation on touchscreen based devices.
     * This will convert taps on the touchscreen or movement of finger
     * over touchscreen (only the first) into the appropriate mouse events.
     *
     * @param emulateMouse If mouse emulation should be enabled.
     */
    public void setEmulateMouse(boolean emulateMouse) {
        putBoolean("TouchEmulateMouse", emulateMouse);
    }

    /**
     * Returns true if mouse emulation is enabled, false otherwise.
     *
     * @return Mouse emulation mode.
     */
    public boolean isEmulateMouse() {
        return getBoolean("TouchEmulateMouse");
    }

    /**
     * Specify if the X or Y (or both) axes should be flipped for emulated mouse.
     *
     * @param flipX Set to flip X axis
     * @param flipY Set to flip Y axis
     *
     * @see #setEmulateMouse(boolean)
     */
    public void setEmulateMouseFlipAxis(boolean flipX, boolean flipY) {
        putBoolean("TouchEmulateMouseFlipX", flipX);
        putBoolean("TouchEmulateMouseFlipY", flipY);
    }

    public boolean isEmulateMouseFlipX() {
        return getBoolean("TouchEmulateMouseFlipX");
    }

    public boolean isEmulateMouseFlipY() {
        return getBoolean("TouchEmulateMouseFlipY");
    }

    /**
     * Enable or disable keyboard emulation on touchscreen based devices.
     * This will convert soft keyboard key presses on the touchscreen
     * into the appropriate key events.
     *
     * @param emulateKeyboard If soft keyboard emulation should be enabled.
     */
    public void setEmulateKeyboard(boolean emulateKeyboard) {
        putBoolean("TouchEmulateKeyboard", emulateKeyboard);
    }

    /**
     * Returns true if keyboard emulation is enabled, false otherwise.
     *
     * @return Soft keyboard emulation mode.
     */
    public boolean isEmulateKeyboard() {
        return getBoolean("TouchEmulateKeyboard");
    }

    /**
     * @param frameRate The frame-rate is the upper limit on how high
     * the application's frames-per-second can go.
     * (Default: -1 no frame rate limit imposed)
     */
    public void setFrameRate(int frameRate) {
        putInteger("FrameRate", frameRate);
    }

    /**
     * @param use If true, the application will initialize and use input.
     * Set to false for headless applications that do not require keyboard
     * or mouse input.
     * (Default: true)
     */
    public void setUseInput(boolean use) {
        putBoolean("UseInput", use);
    }

    /**
     * @param use If true, the application will initialize and use joystick
     * input, including hardware gamepads when available. Set to false if no
     * joystick input is desired.
     * (Default: true)
     */
    public void setUseJoysticks(boolean use) {
        putBoolean("DisableJoysticks", !use);
    }

    /**
     * @param enabled If true, joystick rumble requests may be redirected to
     * the device rumble motor on supported platforms.
     * (Default: false)
     */
    public void setOnDeviceJoystickRumble(boolean enabled) {
        putBoolean("OnDeviceJoystickRumble", enabled);
    }

    /**
     * @param use If true, Android exposes device orientation sensors as a
     * joystick. This is disabled by default because the sensor joystick reports
     * movement from device rotation and can conflict with gamepad or virtual
     * joystick mappings.
     * (Default: false)
     */
    public void setUseAndroidSensorJoystick(boolean use) {
        putBoolean("UseAndroidSensorJoystick", use);
    }

    /**
     * Sets the on-screen virtual joystick mode.
     * <p>
     * The default mode is {@link #VIRTUAL_JOYSTICK_AUTO}, which displays the
     * virtual joystick on mobile only when joystick mappings exist and no
     * hardware gamepad is connected.
     * <ul>
     * <li>{@link #VIRTUAL_JOYSTICK_DISABLED}: disable the virtual gamepad
     * entirely.</li>
     * <li>{@link #VIRTUAL_JOYSTICK_ENABLED}: always display the virtual
     * joystick, even on desktop and even when a hardware gamepad is detected.</li>
     * <li>{@link #VIRTUAL_JOYSTICK_AUTO}: display the full virtual gamepad
     * automatically on mobile when joystick mappings exist and no hardware
     * gamepad is detected.</li>
     * </ul>
     *
     * @param mode one of {@link #VIRTUAL_JOYSTICK_DISABLED},
     * {@link #VIRTUAL_JOYSTICK_ENABLED}, or {@link #VIRTUAL_JOYSTICK_AUTO}
     */
    public void setVirtualJoystick(String mode) {
        if (!VIRTUAL_JOYSTICK_DISABLED.equals(mode)
                && !VIRTUAL_JOYSTICK_ENABLED.equals(mode)
                && !VIRTUAL_JOYSTICK_AUTO.equals(mode)) {
            throw new IllegalArgumentException("Unsupported virtual joystick mode: " + mode);
        }
        putString("VirtualJoystick", mode);
    }

    /**
     * Sets the default virtual joystick layout used by supporting backends.
     *
     * @param layout one of {@link #VIRTUAL_JOYSTICK_LAYOUT_XBOX} or
     * {@link #VIRTUAL_JOYSTICK_LAYOUT_DYNAMIC}
     */
    public void setVirtualJoystickDefaultLayout(String layout) {
        if (VIRTUAL_JOYSTICK_LAYOUT_XBOX.equalsIgnoreCase(layout)) {
            putString("VirtualJoystickDefaultLayout", VIRTUAL_JOYSTICK_LAYOUT_XBOX);
        } else if (VIRTUAL_JOYSTICK_LAYOUT_DYNAMIC.equalsIgnoreCase(layout)) {
            putString("VirtualJoystickDefaultLayout", VIRTUAL_JOYSTICK_LAYOUT_DYNAMIC);
        } else {
            throw new IllegalArgumentException("Unsupported virtual joystick layout: " + layout);
        }
    }

    /**
     * Set the graphics renderer to use, one of:<br>
     * <ul>
     * <li>AppSettings.LWJGL_OPENGL1 - Force OpenGL1.1 compatibility</li>
     * <li>AppSettings.LWJGL_OPENGL2 - Force OpenGL2 compatibility</li>
     * <li>AppSettings.LWJGL_OPENGL3 - Force OpenGL3.3 compatibility</li>
     * <li>AppSettings.LWJGL_OPENGL_ANY - Choose an appropriate
     * OpenGL version based on system capabilities</li>
     * <li>AppSettings.JOGL_OPENGL_BACKWARD_COMPATIBLE</li>
     * <li>AppSettings.JOGL_OPENGL_FORWARD_COMPATIBLE</li>
     * <li>null - Disable graphics rendering</li>
     * </ul>
     * @param renderer The renderer to set
     * (Default: AppSettings.LWJGL_OPENGL32)
     */
    public void setRenderer(String renderer) {
        customRendererClass = null;
        putString("Renderer", renderer);
    }

    /**
     * Sets a custom context with a public no-argument constructor. Retains its
     * defining class loader for modular hosts such as the SDK; the engine module
     * need not have a reverse dependency on the application module.
     * Configure before application startup. Changing the class requires context
     * recreation; this does not hot-swap a running renderer. copyFrom/mergeFrom
     * preserve this runtime reference. Persistence stores only the class name;
     * register the class again after loading settings in a modular host.
     * <pre>{@code
     * // 第一步：在 SDK/插件模块中配置自定义上下文，保留它自己的类加载器。
     * settings.setCustomRenderer(MyPanelsContext.class);
     * // 第二步：交给应用；内部复制 AppSettings 不会丢失此运行时注册。
     * application.setSettings(settings);
     * application.start();
     * // 第三步：重启前可恢复内置渲染器；普通 Forward/Deferred 切换无需重建上下文。
     * settings.setRenderer(AppSettings.LWJGL_OPENGL33);
     * }</pre>
     * @param clazz custom context class, not null (default: none)
     */
    public void setCustomRenderer(Class<? extends JmeContext> clazz) {
        java.util.Objects.requireNonNull(clazz, "clazz");
        put("Renderer", "CUSTOM" + clazz.getName());
        customRendererClass = clazz;
    }

    /**
     * Returns the runtime class registered by setCustomRenderer, or null when
     * only a persisted class name is available or another renderer was selected.
     * The desktop context factory uses this before resolving a name by a loader.
     * @return matching registered context class, otherwise null
     */
    public Class<? extends JmeContext> getCustomRendererClass() {
        return customRendererClass != null
                && ("CUSTOM" + customRendererClass.getName()).equals(getRenderer())
                ? customRendererClass : null;
    }

    /**
     * Set the audio renderer to use. One of:<br>
     * <ul>
     * <li>AppSettings.OPENAL - Default OpenAL renderer for the current platform</li>
     * <li>AppSettings.LWJGL_OPENAL - Deprecated LWJGL OpenAL renderer identifier</li>
     * <li>AppSettings.JOAL</li>
     * <li>null - Disable audio</li>
     * </ul>
     * @param audioRenderer
     * (Default: AppSettings.OPENAL)
     */
    public void setAudioRenderer(String audioRenderer) {
        putString("AudioRenderer", audioRenderer);
    }

    /**
     * @param value the width for the default frame buffer.
     * (Default: 640)
     */
    public void setWidth(int value) {
        putInteger("Width", value);
    }

    /**
     * @param value the height for the default frame buffer.
     * (Default: 480)
     */
    public void setHeight(int value) {
        putInteger("Height", value);
    }

    /**
     * Set the resolution for the default frame buffer
     * Use {@link #setWindowSize(int, int)} instead, for HiDPI display support.
     * @param width The width
     * @param height The height
     * (Default: 640x480)
     */
    public void setResolution(int width, int height) {
        setWidth(width);
        setHeight(height);
    }

    /**
     * Set the size of the window
     *
     * @param width The width in pixels (default = width of the default frame buffer)
     * @param height The height in pixels (default = height of the default frame buffer)
     */
    public void setWindowSize(int width, int height) {
        putInteger("WindowWidth", width);
        putInteger("WindowHeight", height);
    }

    /**
     * @param value the minimum width the settings window will allow for the rendering display.
     * (Default: 0)
     */
    public void setMinWidth(int value) {
        putInteger("MinWidth", value);
    }

    /**
     * @param value the minimum height the settings window will allow for the rendering display.
     * (Default: 0)
     */
    public void setMinHeight(int value) {
        putInteger("MinHeight", value);
    }

    /**
     * Set the minimum resolution the settings window will allow for the rendering display
     * @param width The minimum width
     * @param height The minimum height
     * (Default: 0x0)
     */
    public void setMinResolution(int width, int height) {
        setMinWidth(width);
        setMinHeight(height);
    }

    /**
     * Set the frequency, also known as refresh rate, for the
     * rendering display.
     * @param value The frequency
     * (Default: 60)
     */
    public void setFrequency(int value) {
        putInteger("Frequency", value);
    }

    /**
     * Sets the number of depth bits to use.
     * <p>
     * The number of depth bits specifies the precision of the depth buffer.
     * To increase precision, specify 32 bits. To decrease precision, specify
     * 16 bits. On some platforms 24 bits might not be supported, in that case,
     * specify 16 bits.<p>
     * (Default: 24)
     *
     * @param value The depth bits
     */
    public void setDepthBits(int value) {
        putInteger("DepthBits", value);
    }

    /**
     * Android Only
     * Sets the number of alpha bits to use.
     * <p>
     * The number of alpha bits specifies the precision of the surface view
     * background alpha value.  To set the surface view to opaque (fastest setting),
     * leave the number of alpha bits = 0.  This will cause faster rendering,
     * but android views located behind the surface view will not be viewable.
     * To set the surface view to translucent, set the number of alphaBits to 8
     * or higher.  Values less than 8 (except 0) will set the surface view pixel
     * format to transparent. <p>
     * (Default: 0)
     *
     * @param value The alpha bits
     */
    public void setAlphaBits(int value) {
        putInteger("AlphaBits", value);
    }

    /**
     * Set the number of stencil bits.
     * <p>
     * This value is only relevant when the stencil buffer is being used.
     * Specify 8 to indicate an 8-bit stencil buffer, specify 0 to disable
     * the stencil buffer.
     * </p>
     * (Default: 0)
     *
     * @param value Number of stencil bits
     */
    public void setStencilBits(int value) {
        putInteger("StencilBits", value);
    }

    /**
     * Requests a display pixel depth before context creation. Windowed options
     * are 32 bpp (default), RGB8 (24), and RGB565 (16). Fullscreen choices come
     * from the display. The backend selects the actual format, alpha bits are
     * configured separately, and the operating system controls display HDR.
     *
     * <pre>{@code
     * // 第一步：创建窗口设置，默认 32 bpp。
     * AppSettings settings = new AppSettings(true);
     * settings.setFullscreen(false);
     * settings.setBitsPerPixel(32);
     * app.setSettings(settings);
     * // 第二步：启动；如需恢复 24 bpp，下次创建窗口前设为 24。
     * app.start();
     * }</pre>
     *
     * @param value The requested display depth in bits per pixel (default: 32)
     */
    public void setBitsPerPixel(int value) {
        putInteger("BitsPerPixel", value);
    }

    /**
     * Set the number of samples per pixel. A value of 0 or 1 indicates
     * each pixel should be single-sampled, higher values indicate
     * a pixel should be multi-sampled.
     *
     * @param value The number of samples
     * (Default: 0)
     */
    public void setSamples(int value) {
        putInteger("Samples", value);
    }

    /**
     * @param title The title of the rendering display
     * (Default: jMonkeyEngine 3.0)
     */
    public void setTitle(String title) {
        putString("Title", title);
    }

    /**
     * @param value true to enable full-screen rendering, false to render in a window
     * (Default: false)
     */
    public void setFullscreen(boolean value) {
        putBoolean("Fullscreen", value);
    }

    /**
     * Sets how supporting backends enter fullscreen when
     * {@link #setFullscreen(boolean)} is enabled.
     * <ul>
     * <li>{@link #FULLSCREEN_MODE_BORDERLESS_WINDOW}: borderless fullscreen
     * desktop mode.</li>
     * <li>{@link #FULLSCREEN_MODE_EXCLUSIVE_FULLSCREEN}: exclusive fullscreen
     * using the closest display mode to the configured resolution and refresh
     * rate.</li>
     * </ul>
     * Some backends may ignore this setting.
     * (Default: {@link #FULLSCREEN_MODE_BORDERLESS_WINDOW})
     *
     * @param mode fullscreen mode
     */
    public void setFullscreenMode(String mode) {
        if (!FULLSCREEN_MODE_BORDERLESS_WINDOW.equals(mode)
                && !FULLSCREEN_MODE_EXCLUSIVE_FULLSCREEN.equals(mode)) {
            throw new IllegalArgumentException("Unsupported fullscreen mode: " + mode);
        }
        putString("FullscreenMode", mode);
    }

    /**
     * Enable or disable vertical synchronization. If enabled, rendering will be
     * synchronized with the display's refresh interval.
     *
     * @param value true to enable, false to disable (Default : true)
     */
    public void setVSync(boolean value) {
        putBoolean("VSync", value);
    }

    /**
     * Enable 3D stereo.
     * <p>This feature requires hardware support from the GPU driver.
     * See <a href="http://en.wikipedia.org/wiki/Quad_buffering">http://en.wikipedia.org/wiki/Quad_buffering</a><br>
     * Once enabled, filters or scene processors that handle 3D stereo rendering
     * could use this feature to render using hardware 3D stereo.</p>
     *
     * @param value true to enable 3-D stereo, false to disable (default=false)
     */
    public void setStereo3D(boolean value) {
        putBoolean("Stereo3D", value);
    }

    /**
     * Sets the application icons to be used, with the most preferred first.
     * For Windows, you should supply at least one 16x16 icon and one 32x32. The former is used for the title/task bar,
     * the latter for the alt-tab icon.
     * Linux (and similar platforms) expect one 32x32 icon.
     * Mac OS X should be supplied one 128x128 icon.
     * <br>
     * The icon is used for the settings window, and the LWJGL render window.
     * Note that a bug in Java 6 (bug ID 6445278, currently hidden but available in Google cache) currently prevents
     * the icon working for alt-tab on the settings dialog in Windows.
     *
     * @param value An array of BufferedImages to use as icons.
     * (Default: not set)
     */
    public void setIcons(Object[] value) {
        put("Icons", value);
    }

    /**
     * Sets the path of the settings dialog image to use.
     * <p>
     * The image will be displayed in the settings dialog when the
     * application is started.
     * </p>
     * (Default: /com/jme3/app/Monkey.png)
     *
     * @param path The path to the image in the classpath.
     */
    public void setSettingsDialogImage(String path) {
        putString("SettingsDialogImage", path);
    }

    /**
     * Requests automatic GPU Scene for main viewports. Default true. OpenGL 4.3
     * is required; unsupported hardware/materials/deformed or transparent meshes
     * retain traditional rendering. Explicit custom pipelines retain ownership.
     * The automatic pipeline uses scene LOD thresholds or the default pixel
     * diameters (80, 30, 10, 3). Hi-Z, distance cutoffs and command compaction
     * remain opt-in.
     * Configure before start; changing AppSettings alone does not alter a running
     * RenderManager. Use its render-thread setters for runtime switching.
     * <pre>{@code
     * // 第一步：启动前配置；默认请求 GPU Scene 和 Bindless，能力不足自动回退。
     * AppSettings settings = new AppSettings(true);
     * settings.setGpuSceneEnabled(true);
     * settings.setGpuSceneBindlessEnabled(true);
     * app.setSettings(settings);
     * // 第二步：旧项目可显式关闭，使用原队列渲染。
     * settings.setGpuSceneEnabled(false);
     * // 第三步：运行时在应用线程切换，不需要重启窗口。
     * app.enqueue(() -> {

     *     app.getRenderManager().setGpuSceneEnabled(false);

     *     return null;

     * });
     * // 第四步：重新开启后按当前场景注册；显式安装的自定义管线保持原所有权。
     * app.enqueue(() -> {

     *     app.getRenderManager().setGpuSceneEnabled(true);

     *     return null;

     * });
     * }</pre>
     * @param enabled requested automatic GPU Scene mode
     */
    public void setGpuSceneEnabled(boolean enabled) {
        putBoolean("GpuScene", enabled);
    }

    /** @return requested GPU Scene mode; absent keys default to true */
    public boolean isGpuSceneEnabled() {
        return !containsKey("GpuScene") || getBoolean("GpuScene");
    }

    /**
     * Requests bindless material sampling inside automatic GPU Scene. Default
     * true; missing extension, unsuitable textures or exhausted residency budget
     * fall back to texture units. GPU Scene itself stays usable with this false.
     * See setGpuSceneEnabled for the complete startup/runtime usage sequence.
     * @param enabled requested bindless sampling
     */
    public void setGpuSceneBindlessEnabled(boolean enabled) {
        putBoolean("GpuSceneBindless", enabled);
    }

    /** @return requested bindless mode; absent keys default to true */
    public boolean isGpuSceneBindlessEnabled() {
        return !containsKey("GpuSceneBindless") || getBoolean("GpuSceneBindless");
    }

    /**
     * Selects shader sRGB presentation for LWJGL3 and Vulkan windows and
     * application-owned AWT panels. Defaults to true, including settings loaded
     * without this key. False prefers hardware sRGB output where available.
     * A window without a suitable sRGB destination uses shader encoding instead.
     * GammaCorrection controls linear texture decoding and output encoding.
     * Active scRGB output bypasses both SDR encoders. The SDR preference is
     * retained for fallback and when HDR is turned off.
     * In SimpleApplication windows an attached world's explicit ShaderSrgbOutput
     * takes precedence until it is removed. A missing key inherits this value.
     * See {@link com.jme3.post.WorldSettings#setPostProcessing}.
     * OffscreenSurface and explicit framebuffer/readback targets keep raw linear
     * semantics; they are not automatically encoded. Other backends are unchanged.
     * Vulkan windows require RGBA16F composition. LWJGL3 OpenGL uses RGBA16F,
     * then RGBA32F where supported and falls back to RGBA8. AWT panels retain
     * the old target with a warning on unsupported hardware. This does not add Tonemap.
     * <pre>{@code
     * // 第一步：应用启动前设置默认值，场景没有指定此项时使用。
     * AppSettings settings = new AppSettings(true);
     * settings.setGammaCorrection(true);
     * settings.setShaderSrgbOutput(true);
     * app.setSettings(settings);
     * app.start();
     * // 第二步：正常加载场景并挂到 rootNode；窗口在全部视口合成后编码一次。
     * // rootNode.attachChild(assetManager.loadModel("Scenes/MyScene.j3o"));
     * // 第三步：在应用线程切换独立窗口的默认值，改回 true 恢复 shader 编码。
     * // 若场景显式设置了此项，移除场景后才会恢复使用应用值。
     * // app.enqueue(() -> app.getContext().getSettings().setShaderSrgbOutput(false));
     * // 自建 AWT 面板可在渲染线程用 panel.setShaderSrgbOutput(null) 单独恢复。
     * }</pre>
     * @param enabled true for explicit shader encoding, false for hardware preference
     */
    public void setShaderSrgbOutput(boolean enabled) {
        putBoolean("ShaderSrgbOutput", enabled);
    }

    /** Returns shader presentation policy; absent keys use the new true default. */
    public boolean isShaderSrgbOutput() {
        return !Boolean.FALSE.equals(get("ShaderSrgbOutput"));
    }

    /**
     * Enables ordered dithering after shader sRGB encoding for an 8-bit SDR
     * destination. Defaults to false, including old settings. Requires shader
     * sRGB encoding. Alpha and the linear composition buffer are unchanged.
     * SimpleApplication windows use an explicit SrgbOutputDithering option
     * from the active world in preference to this setting. Removing the world
     * or omitting that key restores the application preference.
     * <pre>{@code
     * // 第一步：启动前使用 shader sRGB，启用输出抖动。
     * AppSettings settings = new AppSettings(true);
     * settings.setGammaCorrection(true);
     * settings.setShaderSrgbOutput(true);
     * settings.setSrgbOutputDithering(true);
     * app.setSettings(settings);
     * app.start();
     * // 第二步：独立窗口可在应用线程关闭默认抖动，场景显式配置仍优先。
     * app.enqueue(() -> app.getContext().getSettings().setSrgbOutputDithering(false));
     * }</pre>
     *
     * @param enabled true to enable final-output dithering
     */
    public void setSrgbOutputDithering(boolean enabled) {
        putBoolean("SrgbOutputDithering", enabled);
    }

    /** Returns whether SDR output dithering is requested (default false). */
    public boolean isSrgbOutputDithering() {
        return getBoolean("SrgbOutputDithering");
    }

    /**
     * Requests native HDR display output for a standalone LWJGL3 OpenGL or
     * Vulkan window on Windows. The default is false. With gamma correction
     * enabled and an active HDR display, the window can present its linear
     * composition as FP16 scRGB through OpenGL/D3D11 interop or a Vulkan scRGB
     * swapchain. Keep scene highlights above linear white for HDR. If the
     * display, context or driver lacks the required support, normal SDR
     * presentation remains active. The request is preserved during fallback.
     * A scene's explicit display output setting takes precedence over the
     * application request. Leave it at Application to follow this setting.
     * Inspect the active Vulkan presentation surface's color encoding on the
     * render thread to distinguish scRGB from SDR.
     *
     * <pre>{@code
     * // 第一步：启动前启用线性渲染和 HDR 显示输出。
     * AppSettings settings = new AppSettings(true);
     * // 使用 Vulkan 时引入 jme3-vulkan 并选择所需版本。省略此行沿用默认 OpenGL。
     * settings.setRenderer(AppSettings.VULKAN_10);
     * settings.setGammaCorrection(true);
     * settings.setHdrDisplayOutput(true);
     * app.setSettings(settings);
     * app.start();
     *
     * // 第二步：运行中在渲染线程修改当前窗口设置。设为 false 恢复 SDR，true 重新请求 HDR。
     * app.enqueue(() -> app.getContext().getSettings().setHdrDisplayOutput(false));
     * }</pre>
     *
     * @param enabled true to request native HDR presentation
     * @see #isHdrDisplayOutput()
     * @see #setShaderSrgbOutput(boolean)
     */
    public void setHdrDisplayOutput(boolean enabled) {
        putBoolean("HdrDisplayOutput", enabled);
    }

    /**
     * Tests whether native HDR presentation was requested.
     *
     * @return true if requested, even if the display currently uses SDR
     */
    public boolean isHdrDisplayOutput() {
        return getBoolean("HdrDisplayOutput");
    }

    /**
     * Enable or disable gamma correction. If enabled, sRGB images will be
     * linearized and a window will encode SDR output for display. HDR display
     * output requires gamma correction and uses a separate transfer path.
     * <p>
     * Hardware framebuffer sRGB encoding requires GL_ARB_framebuffer_sRGB on
     * OpenGL or a suitable sRGB swapchain on Vulkan.
     *
     * @param gammaCorrection true to enable, false to disable (Default : true)
     */
    public void setGammaCorrection(boolean gammaCorrection) {
        putBoolean("GammaCorrection", gammaCorrection);
    }

    /**
     * Get the frame rate.
     *
     * @return the maximum rate (in frames per second), or -1 for unlimited
     * @see #setFrameRate(int)
     */
    public int getFrameRate() {
        return getInteger("FrameRate");
    }

    /**
     * Get the use input state.
     *
     * @return true if input is enabled, false if it's disabled
     * @see #setUseInput(boolean)
     */
    public boolean useInput() {
        return getBoolean("UseInput");
    }

    /**
     * Get the renderer
     *
     * @return the graphics renderer's name and version,
     * for example "LWJGL-OpenGL33"
     * @see #setRenderer(java.lang.String)
     */
    public String getRenderer() {
        return getString("Renderer");
    }

    /**
     * Get the width
     *
     * @return the width of the default frame buffer (in pixels)
     * @see #setWidth(int)
     */
    public int getWidth() {
        return getInteger("Width");
    }

    /**
     * Get the height
     *
     * @return the height of the default frame buffer (in pixels)
     * @see #setHeight(int)
     */
    public int getHeight() {
        return getInteger("Height");
    }

    /**
     * Get the width of the window
     *
     * @return the width of the window (in pixels)
     * @see #setWindowSize(int, int)
     */
    public int getWindowWidth() {
        int w = getInteger("WindowWidth");
        return w != Integer.MIN_VALUE ? w : getWidth();
    }

    /**
     * Get the height of the window
     *
     * @return the height of the window (in pixels)
     * @see #setWindowSize(int, int)
     */
    public int getWindowHeight() {
        int h = getInteger("WindowHeight");
        return h != Integer.MIN_VALUE ? h : getHeight();
    }

    /**
     * Get the width
     *
     * @return the minimum width for the rendering display (in pixels)
     * @see #setWidth(int)
     */
    public int getMinWidth() {
        return getInteger("MinWidth");
    }

    /**
     * Get the height
     *
     * @return the minimum height for the rendering display (in pixels)
     * @see #setHeight(int)
     */
    public int getMinHeight() {
        return getInteger("MinHeight");
    }

    /**
     * Get the bits per pixel
     *
     * @return the number of color bits per rendered pixel
     * @see #setBitsPerPixel(int)
     */
    public int getBitsPerPixel() {
        return getInteger("BitsPerPixel");
    }

    /**
     * Get the frequency
     *
     * @return the refresh rate of the (full-screen) display (in Hertz)
     * @see #setFrequency(int)
     */
    public int getFrequency() {
        return getInteger("Frequency");
    }

    /**
     * Get the number of depth bits
     *
     * @return the number of depth bits per rendered pixel
     * @see #setDepthBits(int)
     */
    public int getDepthBits() {
        return getInteger("DepthBits");
    }

    /**
     * Android Only
     * Get the number of alpha bits for the surface view to use.
     *
     * @return the number of alpha bits per rendered pixel
     * @see #setAlphaBits(int)
     */
    public int getAlphaBits() {
        return getInteger("AlphaBits");
    }

    /**
     * Get the number of stencil bits
     *
     * @return the number of stencil bits per rendered pixel
     * @see #setStencilBits(int)
     */
    public int getStencilBits() {
        return getInteger("StencilBits");
    }

    /**
     * Get the number of samples
     *
     * @return the number of samples per pixel (for multisample anti-aliasing)
     * @see #setSamples(int)
     */
    public int getSamples() {
        return getInteger("Samples");
    }

    /**
     * Get the application title
     *
     * @return the title text
     * @see #setTitle(java.lang.String)
     */
    public String getTitle() {
        return getString("Title");
    }

    /**
     * Test whether vertical synchronization should be enabled.
     *
     * @return true for enabled, false for disabled
     * @see #setVSync(boolean)
     */
    public boolean isVSync() {
        return getBoolean("VSync");
    }

    /**
     * Get the fullscreen state
     *
     * @return true for fullscreen display, false for windowed display
     * @see #setFullscreen(boolean)
     */
    public boolean isFullscreen() {
        return getBoolean("Fullscreen");
    }

    /**
     * Gets how supporting backends enter fullscreen.
     *
     * @return one of {@link #FULLSCREEN_MODE_BORDERLESS_WINDOW} or
     * {@link #FULLSCREEN_MODE_EXCLUSIVE_FULLSCREEN}
     * @see #setFullscreenMode(java.lang.String)
     */
    public String getFullscreenMode() {
        String mode = getString("FullscreenMode", FULLSCREEN_MODE_BORDERLESS_WINDOW);
        if (!FULLSCREEN_MODE_EXCLUSIVE_FULLSCREEN.equals(mode)) {
            return FULLSCREEN_MODE_BORDERLESS_WINDOW;
        }
        return mode;
    }

    /**
     * Get the use joysticks state
     *
     * @return true to enable joystick input, false to disable it
     * @see #setUseJoysticks(boolean)
     */
    public boolean useJoysticks() {
        return !getBoolean("DisableJoysticks");
    }

    /**
     * Get whether joystick rumble may be redirected to device rumble.
     *
     * @return true to redirect joystick rumble to device rumble when supported
     * @see #setOnDeviceJoystickRumble(boolean)
     */
    public boolean isOnDeviceJoystickRumble() {
        return getBoolean("OnDeviceJoystickRumble");
    }

    /**
     * Get the Android sensor joystick state.
     *
     * @return true to expose Android device orientation sensors as a joystick
     * @see #setUseAndroidSensorJoystick(boolean)
     */
    public boolean useAndroidSensorJoystick() {
        return getBoolean("UseAndroidSensorJoystick");
    }

    /**
     * Get whether supporting backends should expose an on-screen virtual joystick.
     *
     * @return true to expose the on-screen virtual joystick
     * @see #setVirtualJoystick(String)
     */
    public boolean isVirtualJoystick() {
        return !VIRTUAL_JOYSTICK_DISABLED.equals(getVirtualJoystickMode());
    }

    /**
     * Get whether supporting backends should expose an on-screen virtual joystick.
     *
     * @return true to expose the on-screen virtual joystick
     * @see #setVirtualJoystick(String)
     */
    public boolean isVirtualJoystickEnabled() {
        return isVirtualJoystick();
    }

    /**
     * Gets the on-screen virtual joystick mode.
     *
     * @return one of {@link #VIRTUAL_JOYSTICK_DISABLED},
     * {@link #VIRTUAL_JOYSTICK_ENABLED}, or {@link #VIRTUAL_JOYSTICK_AUTO}
     */
    public String getVirtualJoystickMode() {
        Object value = get("VirtualJoystick");
        if (value instanceof Boolean) {
            return (Boolean) value ? VIRTUAL_JOYSTICK_ENABLED : VIRTUAL_JOYSTICK_DISABLED;
        }
        if (value instanceof String) {
            String mode = (String) value;
            if (VIRTUAL_JOYSTICK_DISABLED.equalsIgnoreCase(mode)) {
                return VIRTUAL_JOYSTICK_DISABLED;
            } else if (VIRTUAL_JOYSTICK_ENABLED.equalsIgnoreCase(mode)) {
                return VIRTUAL_JOYSTICK_ENABLED;
            } else if (VIRTUAL_JOYSTICK_AUTO.equalsIgnoreCase(mode)) {
                return VIRTUAL_JOYSTICK_AUTO;
            } 
        }
        return VIRTUAL_JOYSTICK_AUTO;
    }

    /**
     * Gets the default virtual joystick layout.
     *
     * @return one of {@link #VIRTUAL_JOYSTICK_LAYOUT_XBOX} or
     * {@link #VIRTUAL_JOYSTICK_LAYOUT_DYNAMIC}
     */
    public String getVirtualJoystickDefaultLayout() {
        Object value = get("VirtualJoystickDefaultLayout");
        if (value instanceof String) {
            String layout = (String) value;
            if (VIRTUAL_JOYSTICK_LAYOUT_XBOX.equalsIgnoreCase(layout)) {
                return VIRTUAL_JOYSTICK_LAYOUT_XBOX;
            } else if (VIRTUAL_JOYSTICK_LAYOUT_DYNAMIC.equalsIgnoreCase(layout)) {
                return VIRTUAL_JOYSTICK_LAYOUT_DYNAMIC;
            }
        }
        return VIRTUAL_JOYSTICK_LAYOUT_DYNAMIC;
    }

    /**
     * Get the audio renderer
     *
     * @return the audio renderer's name, for example "OPENAL"
     * @see #setAudioRenderer(java.lang.String)
     */
    public String getAudioRenderer() {
        return getString("AudioRenderer");
    }

    /**
     * Get the stereo 3D state
     *
     * @return true if 3-D stereo is enabled, otherwise false
     * @see #setStereo3D(boolean)
     */
    public boolean useStereo3D() {
        return getBoolean("Stereo3D");
    }

    /**
     * Get the icon array
     *
     * @return the pre-existing array
     * @see #setIcons(java.lang.Object[])
     */
    public Object[] getIcons() {
        return (Object[]) get("Icons");
    }

    /**
     * Get the settings dialog image
     *
     * @return a path to the image asset
     * @see #setSettingsDialogImage(java.lang.String)
     */
    public String getSettingsDialogImage() {
        return getString("SettingsDialogImage");
    }

    /**
     * Test whether gamma correction should be enabled.
     *
     * @return true for enabled, false for disabled
     */
    public boolean isGammaCorrection() {
        return getBoolean("GammaCorrection");
    }

    /**
     * Allows the display window to be resized by dragging its edges.
     * <p>
     * Only supported for {@link JmeContext.Type#Display} contexts which
     * are in windowed mode, ignored for other types.
     * The default value is <code>false</code>.
     *
     * @param resizable True to make a resizable window, false to make a fixed
     * size window.
     */
    public void setResizable(boolean resizable) {
        putBoolean("Resizable", resizable);
    }

    /**
     * Determine if the display window can be resized by dragging its edges.
     *
     * @return True if the window is resizable, false if it is fixed size.
     *
     * @see #setResizable(boolean)
     */
    public boolean isResizable() {
        return getBoolean("Resizable");
    }

    /**
     * When enabled the display context will swap buffers every frame.
     * <p>
     * This may need to be disabled when integrating with an external
     * library that handles buffer swapping on its own, e.g. Oculus Rift.
     * When disabled, the engine will process window messages
     * after each frame, but it will not swap buffers. Note that this
     * will cause 100% CPU usage normally as there's no VSync or any framerate
     * caps (unless set via {@link #setFrameRate(int) }).
     * The default is <code>true</code>.
     *
     * @param swapBuffers True to enable buffer swapping, false to disable it.
     */
    public void setSwapBuffers(boolean swapBuffers) {
        putBoolean("SwapBuffers", swapBuffers);
    }

    /**
     * Determine if the display context will swap buffers every frame.
     *
     * @return True if buffer swapping is enabled, false otherwise.
     *
     * @see #setSwapBuffers(boolean)
     */
    public boolean isSwapBuffers() {
        return getBoolean("SwapBuffers");
    }

    /**
     * OpenCL support has been removed from the engine.
     *
     * @param support ignored
     * @deprecated OpenCL support has been removed.
     */
    @Deprecated
    public void setOpenCLSupport(boolean support) {
    }

    /**
     * OpenCL support has been removed from the engine.
     *
     * @return false
     * @deprecated OpenCL support has been removed.
     */
    @Deprecated
    public boolean isOpenCLSupport() {
        return false;
    }

    /**
     * OpenCL support has been removed from the engine.
     *
     * @param chooser ignored
     * @deprecated OpenCL support has been removed.
     */
    @Deprecated
    public void setOpenCLPlatformChooser(Class<?> chooser) {
    }

    /**
     * OpenCL support has been removed from the engine.
     *
     * @return null
     * @deprecated OpenCL support has been removed.
     */
    @Deprecated
    public String getOpenCLPlatformChooser() {
        return null;
    }

    /**
     * Determine if the renderer will be run in Graphics Debug mode, which means every openGL call is checked and
     * if it returns an error code, throw a {@link com.jme3.renderer.RendererException}.<br>
     * Without this, many openGL calls might fail without notice, so turning it on is recommended for development.
     * Graphics Debug mode will also label native objects and group calls on supported renderers. Compatible
     * graphics debuggers will be able to use this data to show a better outlook of your application
     *
     * @return whether the context will be run in Graphics Debug Mode or not
     * @see #setGraphicsDebug(boolean)
     */
    public boolean isGraphicsDebug() {
        return getBoolean("GraphicsDebug");
    }

    /**
     * Set whether the renderer will be run in Graphics Debug mode, which means every openGL call is checked and
     * if it returns an error code, throw a {@link com.jme3.renderer.RendererException}.<br>
     * Without this, many openGL calls might fail without notice, so turning it on is recommended for development.
     * Graphics Debug mode will also label native objects and group calls on supported renderers. Compatible
     * graphics debuggers will be able to use this data to show a better outlook of your application
     *
     * @param debug whether the context will be run in Graphics Debug Mode or not
     * @see #isGraphicsDebug()
     */
    public void setGraphicsDebug(boolean debug) {
        putBoolean("GraphicsDebug", debug);
    }

    /**
     * Determine if the renderer will be run in Graphics Timing mode, which means every openGL call is checked and
     * if it runs for longer than a millisecond, log it.<br>
     * It also keeps track of the time spent in GL Calls in general and displays them when
     * {@link com.jme3.renderer.opengl.GL#resetStats()} is called.
     *
     * @return whether the context will be run in Graphics Timing Mode or not
     * @see #setGraphicsTiming(boolean)
     * @see com.jme3.renderer.opengl.GLTiming
     */
    public boolean isGraphicsTiming() {
        return getBoolean("GraphicsTiming");
    }

    /**
     * Set whether the renderer will be run in Graphics Timing mode, which means every openGL call is checked and
     * if it runs for longer than a millisecond, log it.<br>
     * It also keeps track of the time spent in GL Calls in general and displays them when
     * {@link com.jme3.renderer.opengl.GL#resetStats()} is called.
     *
     * @param timing whether the context will be run in Graphics Timing Mode or not
     * @see #isGraphicsTiming()
     * @see com.jme3.renderer.opengl.GLTiming
     */
    public void setGraphicsTiming(boolean timing) {
        putBoolean("GraphicsTiming", timing);
    }

    /**
     * Determine if the renderer will be run in Graphics Trace mode, which means every openGL call is logged so one
     * can trace what openGL commands where executed in which order by the engine.
     *
     * @return whether the context will be run in Graphics Trace Mode or not
     * @see #setGraphicsTrace(boolean)
     * @see com.jme3.renderer.opengl.GLTracer
     */
    public boolean isGraphicsTrace() {
        return getBoolean("GraphicsTrace");
    }

    /**
     * Set whether the renderer will be run in Graphics Trace mode, which means every openGL call is logged so one
     * can trace what openGL commands where executed in which order by the engine.
     *
     * @param trace whether the context will be run in Graphics Trace Mode or not
     * @see #isGraphicsTrace()
     * @see com.jme3.renderer.opengl.GLTracer
     */
    public void setGraphicsTrace(boolean trace) {
        putBoolean("GraphicsTrace", trace);
    }

    /**
     * Returns the active display scale mode.
     * <p>
     * If {@link #setDisplayScaleMode(float)} was not called, this method
     * returns {@link #DISPLAY_SCALE_DISABLED}.
     * <p>
     * Values greater than {@link #DISPLAY_SCALE_DPI_AWARE} mean emulated display
     * scaling. For example, {@code 1.5f} keeps DPI-aware application coordinates
     * while rendering on-screen content to an intermediate framebuffer sized
     * {@code physicalFramebufferSize * 1.5}.
     *
     * @return the active display scale mode
     */
    public float getDisplayScaleMode() {
        Object mode = get("DisplayScaleMode");
        if (mode instanceof Float) {
            return DisplayScaleUtils.normalizeDisplayScaleMode((Float) mode);
        }
        return DISPLAY_SCALE_DISABLED;
    }

    /**
     * Sets the display scale mode. New applications should use this API
     * instead of {@link #setUseRetinaFrameBuffer(boolean)}.
     * <p>
     * Use {@link #DISPLAY_SCALE_DISABLED},
     * {@link #DISPLAY_SCALE_NATIVE_PIXELS}, or
     * {@link #DISPLAY_SCALE_DPI_AWARE} for built-in modes. Values below
     * {@code 1.0}, except {@link #DISPLAY_SCALE_NATIVE_PIXELS}, are normalized
     * to {@link #DISPLAY_SCALE_DISABLED}. Values above
     * {@link #DISPLAY_SCALE_DPI_AWARE} enable emulated display scaling above the
     * physical framebuffer size.
     *
     * @param mode the desired mode
     */
    public void setDisplayScaleMode(float mode) {
        if (!Float.isFinite(mode)) {
            throw new IllegalArgumentException("DisplayScaleMode must be finite.");
        }
        putFloat("DisplayScaleMode", DisplayScaleUtils.normalizeDisplayScaleMode(mode));
    }

    /**
     * Determine whether to use full resolution framebuffers on Retina displays.
     *
     * @return whether to use full resolution framebuffers on Retina displays.
     * @deprecated use {@link #getDisplayScaleMode()} instead.
     */
    @Deprecated
    public boolean isUseRetinaFrameBuffer() {
        return getBoolean("UseRetinaFrameBuffer");
    }

    /**
     * Specifies whether to use full resolution framebuffers on Retina/high-DPI
     * displays where the backend supports requesting them.
     *
     * @param useRetinaFrameBuffer whether to use full resolution framebuffers on Retina displays.
     * @deprecated use {@link #setDisplayScaleMode(float)} instead.
     */
    @Deprecated
    public void setUseRetinaFrameBuffer(boolean useRetinaFrameBuffer) {
        putBoolean("UseRetinaFrameBuffer", useRetinaFrameBuffer);
    }

    /**
     * Tests the state of the Center Window flag.
     *
     * <p>The Center Window flag is used only with LWJGL3 and has no effect on
     * fullscreen windows.
     *
     * @return true to center the window on the desktop, false to position the
     *    window at (WindowXPosition, WindowYPosition)
     * @see #setCenterWindow(boolean)
     */
    public boolean getCenterWindow() {
        return getBoolean("CenterWindow");
    }

    /**
     * Enables or disables the Center Window flag.
     *
     * <p>The Center Window flag is used only with LWJGL3 and has no effect on
     * fullscreen windows. It defaults to true.
     *
     * @param center true to center the window on the desktop, false to position
     *     the window at (WindowXPosition, WindowYPosition)
     */
    public void setCenterWindow(boolean center) {
        putBoolean("CenterWindow", center);
    }

    /**
     * Gets the window's initial X position on the desktop.
     *
     * <p>This setting is used only with LWJGL3, has no effect on fullscreen
     * windows, and is ignored if the Center Window flag is true.
     *
     * @return the initial position of the window's left edge relative to the
     *     left edge of the desktop
     * @see #setCenterWindow(boolean)
     * @see #setWindowXPosition(int)
     */
    public int getWindowXPosition() {
        return getInteger("WindowXPosition");
    }

    /**
     * Sets the window's initial X position on the desktop.
     *
     * <p>This setting is used only with LWJGL3, has no effect on fullscreen
     * windows, and is ignored if the Center Window flag is true. Its default
     * value is 0.
     *
     * @param pos the desired initial position of the window's left edge
     *     relative to the left edge of the desktop
     * @see #setCenterWindow(boolean)
     */
    public void setWindowXPosition(int pos) {
        putInteger("WindowXPosition", pos);
    }

    /**
     * Gets the window's initial Y position on the desktop.
     *
     * <p>This setting is used only with LWJGL3, has no effect on fullscreen
     * windows, and is ignored if the Center Window flag is true.
     *
     * @return the initial position of the window's upper edge relative to the
     *     upper edge of the desktop
     * @see #setCenterWindow(boolean)
     * @see #setWindowYPosition(int)
     */
    public int getWindowYPosition() {
        return getInteger("WindowYPosition");
    }

    /**
     * Sets the window's initial Y position on the desktop.
     *
     * <p>This setting is used only with LWJGL3, has no effect on fullscreen
     * windows, and is ignored if the Center Window flag is true. Its default
     * value is 0.
     *
     * @param pos the desired initial position of the window's upper edge
     *     relative to the upper edge of the desktop
     * @see #setCenterWindow(boolean)
     */
    public void setWindowYPosition(int pos) {
        putInteger("WindowYPosition", pos);
    }

    /**
     * Gets the display number used when creating a window.
     *
     * <p>
     * This setting is used only with LWJGL3, it defines which display to use when creating a OpenGL
     * window.
     *
     * @return the desired display used when creating a OpenGL window
     */
    public int getDisplay() {
        return getInteger("Display");
    }

    /**
     * Sets the display number used when creating a window. The position number is the number in the
     * list of monitors GlfwGetMonitors returns.
     *
     * <p>
     * This setting is used only with LWJGL3, it defines which display to use when creating a OpenGL
     * window. its default value is 0.
     *
     * @param mon the desired display used when creating a OpenGL window
     *
     */
    public void setDisplay(int mon) {
        putInteger("Display", mon);
    }

    /**
     * Prints all key-value pairs stored under a given preferences key
     * in the Java Preferences API to standard output.
     *
     * @param preferencesKey The preferences key (node path) to inspect.
     * @throws BackingStoreException If an exception occurs while accessing the preferences.
     */
    public static void printPreferences(String preferencesKey) throws BackingStoreException {
        Preferences prefs = Preferences.userRoot().node(preferencesKey);
        String[] keys = prefs.keys();

        if (keys == null || keys.length == 0) {
            logger.log(Level.WARNING, "No Preferences found under key: {0}", preferencesKey);
        } else {
            StringBuilder sb = new StringBuilder();
            sb.append("Preferences for key: ").append(preferencesKey);
            for (String key : keys) {
                // Retrieve the value as a String (default fallback for Preferences API)
                String value = prefs.get(key, "[Value Not Found]");
                sb.append("\n * ").append(key).append(" = ").append(value);
            }
            logger.log(Level.INFO, sb.toString());
        }
    }
    /**
     * Sets the preferred native platform for creating the GL context on Linux distributions.
     * <p>
     * This setting is relevant for Linux distributions or derivatives that utilize a Wayland session alongside an X11 via the XWayland bridge.
     * Enabling this option allows the use of GLX for window positioning and/or icon configuration.
     *
     * @param preferred true to prefer GLX (native X11) for the GL context, false to prefer EGL (native Wayland).
     */
    public void setX11PlatformPreferred(boolean preferred) {
        putBoolean("X11PlatformPreferred", preferred);
    }
    
    /**
     * Determines which native platform is preferred for GL context creation on Linux distributions.
     * <p>
     * This setting is only valid on Linux distributions or derivatives that support Wayland,
     * and it indicates whether GLX (native X11) or EGL (native Wayland) is enabled for the GL context.
     *
     * @return true if GLX is preferred, otherwise false if EGL is preferred (native Wayland).
     */
    public boolean isX11PlatformPreferred() {
        return getBoolean("X11PlatformPreferred");
    }

    /**
     * Set which joystick mapping to use for normalization of controller inputs
     *
     * @param mapper
     *            JOYSTICKS_MAPPER_* constant defining which mapping to use
     */
    public void setJoysticksMapper(String mapper) {
        putString("JoysticksMapper", mapper);
    }

    /**
     * Get which joystick mapping to use for normalization of controller inputs
     */
    public String getJoysticksMapper() {
        return getString("JoysticksMapper");
    }

    /**
     * Sets the threshold above which an analog trigger should also generate a button-press event.
     * If the value is set to -1, the trigger will never generate button-press events.
     *
     * <p>
     * This is intended to normalize behavior between controllers that expose triggers as analog
     * axes and controllers that expose triggers as digital buttons.
     *
     * @param threshold the trigger threshold in the range [0, 1] (default: 0.5f) 
     */
    public void setJoysticksTriggerToButtonThreshold(float threshold) {
        putFloat("JoysticksTriggerToButtonThreshold", threshold);
    }

    /**
     * Gets the threshold above which an analog trigger should also generate a button-press event.
     *
     * @return the trigger threshold in the range [0, 1] (default: 0.5f)
     * @see #setJoysticksTriggerToButtonThreshold(float)
     */
    public float getJoysticksTriggerToButtonThreshold() {
        return getFloat("JoysticksTriggerToButtonThreshold");
    }

    /**
     * Sets the jitter threshold for joystick axes.
     * 
     * <p>
     * Axis movements with a delta smaller than this threshold will be ignored. This is intended to reduce
     * noise from analog joysticks.
     */
    public void setJoysticksAxisJitterThreshold(float threshold) {
        putFloat("JoysticksAxisJitterThreshold", threshold);
    }

    /**
     * Gets the jitter threshold for joystick axes.
     * 
     * @return the jitter threshold
     * @see #setJoysticksAxisJitterThreshold(float)
     */
    public float getJoysticksAxisJitterThreshold() {
        return getFloat("JoysticksAxisJitterThreshold");
    }

    /**
     * Set resource path for a custom SDL game controller database.
     * 
     * @param path
     */
    public void setSDLGameControllerDBResourcePath(String path) {
        putString("SDLGameControllerDBResourcePath", path);
    }

    /**
     * Get resource path for a custom SDL game controller database.
     * 
     * @return resource path
     */
    public String getSDLGameControllerDBResourcePath() {
        return getString("SDLGameControllerDBResourcePath");
    }
}
