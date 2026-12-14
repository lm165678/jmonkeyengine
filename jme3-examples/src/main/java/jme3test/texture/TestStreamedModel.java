package jme3test.texture;

import com.jme3.app.SimpleApplication;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.light.DirectionalLight;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.system.AppSettings;
import com.jme3.vt.StreamedModel;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;

/**
 * Stream a local model before ordinary texture decoding. Requires desktop GL
 * 4.3 or Vulkan with SSBOs and compatible BC formats. Build the DDS page packs
 * first. V loads and restores the ordinary textures or resumes VT. Navigate
 * with the mouse and WASD. The example camera starts inside a Y-up atrium.
 * <pre>{@code
 * java -DvtAssets=Assets -DmodelKey=Models/Sponza/Sponza.gltf -Dverify=true jme3test.texture.TestStreamedModel
 * }</pre>
 * Add -Dvulkan=true for Vulkan. Verification requires a streamable model,
 * restores all deferred slots and resumes the same session before stopping.
 */
public final class TestStreamedModel extends SimpleApplication {
    private StreamedModel model;
    private CompletableFuture<Runnable> swap;
    private int frames;
    private int ordinaryFrames;
    private boolean ordinary;

    public static void main(String[] args) {
        var settings = new AppSettings(true);
        settings.setFullscreen(false);
        settings.setResolution(1600, 900);
        settings.setWindowSize(1600, 900);
        settings.setGpuSceneEnabled(true);
        settings.setRenderer(Boolean.getBoolean("vulkan") ? "Vulkan-1.0" : AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        var app = new TestStreamedModel();
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start();
    }

    @Override
    public void simpleInitApp() {
        // 第一步：在加载阶段利用资源映射读取粗页，保留原始材质键。
        try {
            model = StreamedModel.load(Path.of(System.getProperty("vtAssets", "Assets")),
                    System.getProperty("modelKey", "Models/Sponza/Sponza.gltf"),
                    Set.copyOf(renderer.getCaps()), 32, 16, true);
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
        // 第二步：在渲染线程安装独立模型与流送处理器。
        rootNode.attachChild(model.scene());
        model.attach(viewPort);
        var fill = new DirectionalLight(new Vector3f(1, -.65f, 1).normalizeLocal());
        fill.setColor(ColorRGBA.White.mult(4f));
        rootNode.addLight(fill);
        cam.setLocation(new Vector3f(-7, 1.7f, .35f));
        cam.lookAtDirection(Vector3f.UNIT_X, Vector3f.UNIT_Y);
        inputManager.addMapping("VT", new KeyTrigger(KeyInput.KEY_V));
        inputManager.addListener((ActionListener) (name, pressed, tpf) -> {
            if (pressed && frames > 0) {
                toggle();
            }
        }, "VT");
    }

    private void toggle() {
        // 第三步：预取普通贴图，期间继续绘制 VT。恢复时复用原有页池。
        if (ordinary) {
            model.resume();
            ordinary = false;
        } else if (swap == null) {
            swap = model.prepareOrdinary(ForkJoinPool.commonPool());
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        frames++;
        if (swap != null && swap.isDone()) {
            swap.join().run();
            swap = null;
            ordinary = true;
        }
        if (!Boolean.getBoolean("verify")) {
            return;
        }
        if (frames == 240) {
            System.out.println("Streaming " + model.statistics());
            if (!model.isActive() || model.deferredTextures() == 0) {
                throw new AssertionError("Expected deferred textures");
            }
            toggle();
        }
        if (ordinary && ++ordinaryFrames == 60) {
            System.out.println("Ordinary " + model.statistics());
            if (model.isActive() || model.deferredTextures() != 0) {
                throw new AssertionError("Incomplete restoration");
            }
            toggle();
            if (!model.isActive()) {
                throw new AssertionError("Cannot resume VT");
            }
            System.out.println("STREAMED_MODEL_PASS");
            stop();
        } else if (frames > 12000) {
            throw new AssertionError("Timed out preparing ordinary textures");
        }
    }

    @Override
    public void destroy() {
        // 第四步：退出时释放模型引用和页池，不额外读取整张纹理。
        if (model != null) {
            model.scene().removeFromParent();
            model.close();
        }
        super.destroy();
    }
}
