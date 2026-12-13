/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.input.KeyInput;
import com.jme3.input.MouseInput;
import com.jme3.input.awt.AwtKeyInput;
import com.jme3.input.awt.AwtMouseInput;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeCanvasContext;
import com.jme3.system.SystemListener;
import java.awt.AWTException;
import java.awt.Canvas;
import java.awt.EventQueue;
import java.awt.Graphics;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.HierarchyEvent;
import java.util.concurrent.locks.LockSupport;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.awt.AWTVK;

/**
 * A heavyweight AWT Canvas presenting directly through Vulkan WSI. Uses the same
 * SDR composition, VSync and custom present hooks as {@link VulkanWindowContext}.
 * The canvas supplies mouse and keyboard events. Rendering uses AWT logical
 * dimensions, as for the OpenGL Canvas, and scales to the native surface extent.
 * No application-side pixel readback or OpenGL context is needed.
 *
 * <pre>{@code
 * // 第一步：添加 jme3-vulkan，指定 Vulkan 版本。Canvas 不显示设置对话框。
 * AppSettings settings = new AppSettings(true);
 * settings.setRenderer(AppSettings.VULKAN_10);
 * settings.setRgiBypass(true);
 * app.setSettings(settings);
 * app.createCanvas();
 * Canvas canvas = ((JmeCanvasContext) app.getContext()).getCanvas();
 * // 第二步：在 EDT 挂载 Canvas。也可以在挂载前调用 app.startCanvas(false)。
 * EventQueue.invokeLater(() -> {
 *     java.awt.Frame frame = new java.awt.Frame("Vulkan");
 *     frame.add(canvas);
 *     frame.setSize(800, 600);
 *     frame.addWindowListener(new java.awt.event.WindowAdapter() {
 *         public void windowClosing(java.awt.event.WindowEvent event) {
 *             app.stop(false);
 *             frame.dispose();
 *         }
 *     });
 *     frame.setVisible(true);
 * });
 * // 第三步：在应用线程通过 getRGIPresent() 设置提供者，传 null 恢复原生呈现。
 * // 切回 OpenGL 时先停止应用，重新创建 Canvas 并选择 LWJGL_OPENGL43。
 * }</pre>
 *
 * The first displayable, visible, non-empty peer starts rendering. Creation is
 * asynchronous on the EDT and before a visible peer exists. Hiding suspends
 * rendering. Removal retires the swapchain and surface on the context thread.
 * Reattaching retains device resources and creates a new presentation generation.
 * Custom providers must release their own swapchains before a surface change,
 * and obtain the new surface handle afterwards. Stop the application explicitly
 * when the canvas will no longer be reattached. An AWT peer does not expose
 * the monitor's scRGB white level and headroom. HDR requests therefore use
 * normal SDR output on this canvas. Use {@link VulkanWindowContext} for native
 * scRGB negotiation. RGIBypass=false is unsupported and there is no automatic
 * OpenGL fallback.
 */
public final class VulkanCanvasContext extends VulkanPresentationContext implements JmeCanvasContext {
    // Peer identity changes even if a remove/add pair finishes between frames.
    private static final class Peer {
        final long id;
        final int width;
        final int height;
        final boolean showing;
        final boolean focused;

        Peer(long id, int width, int height, boolean showing, boolean focused) {
            this.id = id;
            this.width = width;
            this.height = height;
            this.showing = showing;
            this.focused = focused;
        }

        boolean drawable() {
            return id != 0 && showing && width > 0 && height > 0;
        }
    }

    private static final Peer DETACHED = new Peer(0, 0, 0, false, false);
    private volatile Peer peer = DETACHED;
    private long revision;
    private boolean attached;
    private volatile boolean autoStart = true;
    private AwtKeyInput keyboard;
    private AwtMouseInput mouse;
    private final Canvas canvas = new Canvas() {
        @Override
        public void addNotify() {
            super.addNotify();
            attached = true;
            revision++;
            publishPeer();
            if (autoStart && getSystemListener() != null) {
                create(false);
            }
            requestFocusInWindow();
        }

        @Override
        public void removeNotify() {
            // Never wait for a render callback while AWT owns the component tree.
            attached = false;
            peer = DETACHED;
            super.removeNotify();
        }

        @Override
        public void paint(Graphics graphics) {
            // The swapchain owns all visible pixels.
        }

        @Override
        public void update(Graphics graphics) {
            // Avoid clearing the canvas with Java2D on expose.
        }
    };

    /** Creates an unmounted canvas. Configure the listener before attaching it. */
    public VulkanCanvasContext() {
        canvas.setIgnoreRepaint(true);
        canvas.addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) {
                publishPeer();
            }
        });
        canvas.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent event) {
                publishPeer();
            }
        });
        canvas.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent event) {
                publishPeer();
            }

            @Override
            public void focusLost(FocusEvent event) {
                publishPeer();
            }
        });
    }

    private void publishPeer() {
        if (attached) {
            peer = new Peer(revision, canvas.getWidth(), canvas.getHeight(), canvas.isShowing(), canvas.isFocusOwner());
        }
    }

    @Override
    public Type getType() {
        return Type.Canvas;
    }

    @Override
    public Canvas getCanvas() {
        return canvas;
    }

    @Override
    public KeyInput getKeyInput() {
        if (keyboard == null) {
            keyboard = new AwtKeyInput();
            keyboard.setInputSource(canvas);
        }
        return keyboard;
    }

    @Override
    public MouseInput getMouseInput() {
        if (mouse == null) {
            mouse = new AwtMouseInput();
            mouse.setInputSource(canvas);
        }
        return mouse;
    }

    @Override
    public void create(boolean waitFor) {
        autoStart = false;
        super.create(waitFor && peer.drawable() && !EventQueue.isDispatchThread());
    }

    @Override
    public void destroy(boolean waitFor) {
        autoStart = false;
        super.destroy(waitFor);
    }

    @Override
    public boolean isRenderable() {
        return isCreated() && peer.drawable();
    }

    private static final class PeerRemoved extends IllegalStateException {
    }

    private final class Surface implements VulkanSurfaceProvider {
        private final int apiVersion;
        private long peerId;

        Surface(int apiVersion) {
            this.apiVersion = apiVersion;
        }

        @Override
        public int apiVersion() {
            return apiVersion;
        }

        @Override
        public String[] extensions() {
            return new String[]{KHRSurface.VK_KHR_SURFACE_EXTENSION_NAME, AWTVK.getSurfaceExtensionName()};
        }

        @Override
        public long createSurface(VkInstance instance) {
            Peer current = peer;
            if (!current.drawable()) {
                throw new PeerRemoved();
            }
            long handle;
            try {
                // LWJGL locks and releases the JAWT drawing surface during creation.
                handle = AWTVK.create(canvas, instance);
            } catch (AWTException problem) {
                if (current.id != peer.id) {
                    throw new PeerRemoved();
                }
                throw new IllegalStateException("Cannot create a Vulkan surface for the AWT peer", problem);
            }
            if (current.id != peer.id) {
                KHRSurface.vkDestroySurfaceKHR(instance, handle, null);
                throw new PeerRemoved();
            }
            peerId = current.id;
            return handle;
        }
    }

    @Override
    protected Backend createPlatformBackend(AppSettings applied) {
        while (!isCloseRequested()) {
            Peer current = peer;
            if (!current.drawable()) {
                LockSupport.parkNanos(this, 10_000_000L);
                continue;
            }
            Surface surface = new Surface(applied.getVulkanApiVersion());
            VulkanDrv driver = null;
            try {
                driver = new VulkanDrv(surface, applied);
                if (surface.peerId != peer.id) {
                    throw new PeerRemoved();
                }
                applied.setResolution(current.width, current.height);
                getSettings().setResolution(current.width, current.height);
                return new CanvasBackend(driver, applied, surface);
            } catch (RuntimeException | Error failure) {
                if (driver != null) {
                    try {
                        driver.RGICloseResourceCommands();
                    } catch (RuntimeException | Error cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                }
                if (failure.getSuppressed().length != 0 || !(failure instanceof PeerRemoved
                        || failure instanceof VulkanSwapchain.SurfaceLost && surface.peerId != peer.id)) {
                    throw failure;
                }
            }
        }
        return null;
    }

    private final class CanvasBackend extends PresentationBackend {
        private final Surface surface;
        private boolean focused;

        CanvasBackend(VulkanDrv driver, AppSettings applied, Surface surface) {
            super(driver, applied, true);
            this.surface = surface;
            // A JAWT surface has no SDL window from which to read monitor levels.
            setDisplayHdr(VulkanDisplayHdr.SDR);
            initializePresentation();
        }

        @Override
        public boolean beforeFrame(SystemListener callbacks) {
            Peer current = peer;
            if (focused != current.focused) {
                focused = current.focused;
                if (focused) {
                    callbacks.gainFocus();
                } else {
                    callbacks.loseFocus();
                }
            }
            if (surface.peerId != 0 && surface.peerId != current.id) {
                detachSurface();
                surface.peerId = 0;
            }
            if (!current.drawable()) {
                return false;
            }
            try {
                if (surface.peerId == 0) {
                    driver.attachPresentationSurface();
                }
                if (applied.getWidth() != current.width || applied.getHeight() != current.height) {
                    applied.setResolution(current.width, current.height);
                    getSettings().setResolution(current.width, current.height);
                }
                return super.beforeFrame(callbacks);
            } catch (PeerRemoved removed) {
                return false;
            } catch (VulkanSwapchain.SurfaceLost lost) {
                if (surface.peerId == peer.id) {
                    throw lost;
                }
                return false;
            }
        }

        @Override
        public void afterFrame() {
            Peer current = peer;
            if (!current.drawable() || surface.peerId != current.id) {
                return;
            }
            try {
                super.afterFrame();
            } catch (VulkanSwapchain.SurfaceLost lost) {
                if (surface.peerId == peer.id) {
                    throw lost;
                }
            }
        }
    }
}
