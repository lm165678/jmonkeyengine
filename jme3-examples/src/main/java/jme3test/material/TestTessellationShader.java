package jme3test.material;

import com.jme3.app.SimpleApplication;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.AnalogListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.material.Material;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.util.BufferUtils;

import java.util.concurrent.Callable;
import java.util.Arrays;

/**
 * Run {@code jme3test.material.TestTessellationShader} with OpenGL 4.0
 * (default) or {@code --vulkan} to draw a wireframe quad. Press O to raise
 * and L to lower the subdivision factor. The device must expose
 * {@code Caps.TesselationShader} and wireframe rasterization. Vulkan also
 * requires the Vulkan module, and maintenance2 on Vulkan 1.0. There is no
 * automatic renderer fallback. Restart without the flag to use GL again.
 * <pre>{@code
 * // 第一步：启动前选择后端，创建上下文之后不再修改。
 * settings.setRenderer(AppSettings.VULKAN_10);
 * // 第二步：在 simpleInitApp 中加载成对的控制、求值阶段并设置面片大小。
 * Material material = new Material(assetManager, "Materials/Tess/SimpleTess.j3md");
 * quad.setMode(Mesh.Mode.Patch);
 * quad.setPatchVertexCount(4);
 * // 第三步：在应用线程更新材质，验证线框密度变化。
 * material.setInt("TessellationFactor", 5);
 * }</pre>
 * Automated comparison from the engine root:
 * {@code py -3 tools/rgi/run-example-smoke.py config.json}. Use this class
 * as the sole example with {@code -Drgi.example.tessellationSweep=true} in
 * vm_arguments. See tools/rgi/EXAMPLE_VALIDATION.md for the classpath and outputs.
 */
public class TestTessellationShader extends SimpleApplication {
    private Material tessellationMaterial;
    private int tessFactor=5;
    @Override
    public void simpleInitApp() {
        tessellationMaterial = new Material(getAssetManager(), "Materials/Tess/SimpleTess.j3md");
        tessellationMaterial.setInt("TessellationFactor", tessFactor);
        tessellationMaterial.getAdditionalRenderState().setWireframe(true);
        Quad quad = new Quad(10, 10);
        quad.clearBuffer(VertexBuffer.Type.Index);
        quad.setBuffer(VertexBuffer.Type.Index, 4, BufferUtils.createIntBuffer(0, 1, 2, 3));
        quad.setMode(Mesh.Mode.Patch);
        quad.setPatchVertexCount(4);
        Geometry geometry = new Geometry("tessTest", quad);
        geometry.setMaterial(tessellationMaterial);
        rootNode.attachChild(geometry);

        getInputManager().addMapping("TessUp", new KeyTrigger(KeyInput.KEY_O));
        getInputManager().addMapping("TessDo", new KeyTrigger(KeyInput.KEY_L));
        getInputManager().addListener(new AnalogListener() {
            @Override
            public void onAnalog(String name, float value, float tpf) {
                if(name.equals("TessUp")){
                    tessFactor++;
                    enqueue(new Callable<Boolean>() {
                        @Override
                        public Boolean call() throws Exception {
                            tessellationMaterial.setInt("TessellationFactor",tessFactor);
                            return true;
                        }
                    });
                }
                if(name.equals("TessDo")){
                    tessFactor--;
                    enqueue(new Callable<Boolean>() {
                        @Override
                        public Boolean call() throws Exception {
                            tessellationMaterial.setInt("TessellationFactor",tessFactor);
                            return true;
                        }
                    });
                }
            }
        },"TessUp","TessDo");
    }

    public static void main(String[] args) {
        TestTessellationShader app = new TestTessellationShader();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(Arrays.asList(args).contains("--vulkan")
                ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL40);
        app.setSettings(settings);
        app.start();
    }
}
