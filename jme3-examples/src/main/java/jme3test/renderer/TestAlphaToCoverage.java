package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import java.util.Arrays;

/**
 * Checks alpha-to-coverage and default anisotropy state on the actual renderer.
 * This tests the state accessors, independently of multisampled image quality.
 * The regular launch uses the selected desktop backend and stops automatically.
 * Run jme3test.renderer.TestAlphaToCoverage --verify for offscreen OpenGL 4.3
 * or add --vulkan with jme3-vulkan available for Vulkan 1.0. No user input or
 * assets are required. Successful verification prints ALPHA_TO_COVERAGE_PASS.
 */
public class TestAlphaToCoverage extends SimpleApplication {

    public static void main(String[] args) {
        TestAlphaToCoverage app = new TestAlphaToCoverage();
        if (!Arrays.asList(args).contains("--verify")) {
            app.start();
            return;
        }
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(Arrays.asList(args).contains("--vulkan")
                ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setResolution(64, 64);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    private void verifyAlphaToCoverage(boolean expected) {
        renderer.setAlphaToCoverage(expected);
        if (renderer.getAlphaToCoverage() != expected) {
            throw new AssertionError("Expected alpha-to-coverage " + expected);
        }
    }

    @Override
    public void simpleInitApp() {
        // 第一步：在渲染线程读取当前上下文的状态，保留真实设备能力。
        boolean originalCoverage = renderer.getAlphaToCoverage();
        int originalFilter = renderer.getDefaultAnisotropicFilter();
        try {
            // 第二步：通过同一个 Renderer 开关覆盖状态并读回默认过滤级别。
            verifyAlphaToCoverage(false);
            verifyAlphaToCoverage(true);
            verifyAlphaToCoverage(false);
            renderer.setDefaultAnisotropicFilter(1);
            if (renderer.getDefaultAnisotropicFilter() != 1) {
                throw new AssertionError("Expected default anisotropy 1");
            }
        } finally {
            // 第三步：在离开当前上下文前恢复原设置。
            renderer.setAlphaToCoverage(originalCoverage);
            renderer.setDefaultAnisotropicFilter(originalFilter);
        }
        System.out.println("ALPHA_TO_COVERAGE_PASS renderer=" + renderer.getClass().getName());
        stop();
    }

}
