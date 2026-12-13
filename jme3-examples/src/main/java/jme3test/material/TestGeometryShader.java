package jme3test.material;

import com.jme3.app.SimpleApplication;
import com.jme3.bounding.BoundingBox;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.util.BufferUtils;

/**
 * Created by michael on 23.02.15.
 *
 * Expands one point into a line strip using a material-owned geometry shader.
 * Requires GLSL330 and {@code Caps.GeometryShader}; unsupported devices do not
 * silently substitute another effect. The default main opens an OpenGL window
 * with the standard fly-camera controls (mouse/WASD, Escape to exit).
 * Vulkan currently uses the separate finite offscreen runner below.
 *
 * <pre>{@code
 * // 第一步：在应用初始化回调中创建普通材质，阶段声明由 j3md 管理。
 * Material material = new Material(assetManager, "Materials/Geom/SimpleGeom.j3md");
 * // 第二步：把材质赋给 Points 网格；几何阶段输出 line_strip。
 * geometry.setMaterial(material);
 * // 第三步：在相同运行依赖中逐后端运行 180 帧并保存三帧读回。
 * java -cp <runtime-classpath-and-tools> jme3tools.rgi.RgiExampleSmoke opengl jme3test.material.TestGeometryShader build/geom-gl
 * java -cp <runtime-classpath-and-tools> jme3tools.rgi.RgiExampleSmoke vulkan jme3test.material.TestGeometryShader build/geom-vk
 * // 第四步：逐字节比较两个目录的 frame-60/120/180.rgba。
 * // 自动批量比较：py -3 tools/rgi/run-example-smoke.py <config.json>
 * }</pre>
 * The runner configuration format is documented in tools/rgi/EXAMPLE_VALIDATION.md.
 * Keep scene changes on the application thread. Switching backends requires
 * closing the application/context and creating another one; no live switch is
 * supported. These finite captures do not certify FPS or window presentation.
 */
public class TestGeometryShader extends SimpleApplication {
    @Override
    public void simpleInitApp() {
        Mesh mesh = new Mesh();
        // There is one vertex; index 1 would read outside the position buffer.
        mesh.setBuffer(VertexBuffer.Type.Index, 1, BufferUtils.createIntBuffer(new int[]{0}));
        mesh.setBuffer(VertexBuffer.Type.Position, 3, BufferUtils.createFloatBuffer(new float[]{0, 0, 0}));
        mesh.setMode(Mesh.Mode.Points);
        mesh.setBound(new BoundingBox(new Vector3f(0, 0, 0), 10, 10, 10));
        mesh.updateCounts();
        Geometry geometry = new Geometry("Test", mesh);
        geometry.updateGeometricState();
        geometry.setMaterial(new Material(assetManager, "Materials/Geom/SimpleGeom.j3md"));
        //geometry.getMaterial().getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
        //geometry.setMaterial(assetManager.loadMaterial("Materials/Geom/SimpleTess.j3md"));
        rootNode.attachChild(geometry);

        Geometry geometry1 = new Geometry("T1", new Sphere(10, 10, 1));
        geometry1.setMaterial(new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md"));
        rootNode.attachChild(geometry1);

    }

    public static void main(String[] args) {
        TestGeometryShader app = new TestGeometryShader();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL33);
        app.setSettings(settings);
        app.start();
    }
}
