/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.renderer.rgi.RGIResourceDependencies;
import com.jme3.scene.VertexBuffer;
import java.nio.FloatBuffer;

/**
 * CPU-only example of dependency invalidation for persistent prepared records.
 * Entry point: {@link #main(String[])}. No window, controls, GPU capabilities or
 * graphics backend are required. The prepared value here is a copied position;
 * this example does not enable a whole-draw cache in ordinary Material rendering.
 * It exits with a failure if an unchanged source is rebuilt, an update is missed,
 * or disposal leaves the prepared record valid.
 *
 * <pre>{@code
 * // 第一步：编译 examples，在 runtimeClasspath 上运行验证；不启动 SDK。
 * java -cp <examples-runtime-classpath> jme3test.renderer.TestRGIPreparedDependencies
 * // 第二步：在所属线程添加资源依赖，捕获版本后准备数据。
 * // 第三步：每次使用只查询版本；资源 updateData/setUpdateNeeded 通知失效。
 * // 第四步：关闭依赖组以取消监听。GPU 资源仍需由后端另行延迟回收。
 * }</pre>
 *
 * <p>All source access and preparation use the constructing thread. Changes to
 * non-native state require explicit invalidate(), and custom mutations without
 * an update notification must use a conservative fallback. Subscription does not
 * make source storage safe for concurrent mutation. No application defaults or
 * rendering routes are switched, so no restoration is needed.</p>
 */
public final class TestRGIPreparedDependencies {
    private TestRGIPreparedDependencies() {
    }

    public static void main(String[] args) {
        VertexBuffer positions = new VertexBuffer(VertexBuffer.Type.Position);
        positions.setupData(VertexBuffer.Usage.Dynamic, 3, VertexBuffer.Format.Float,
                FloatBuffer.wrap(new float[]{1, 2, 3}));
        try (PreparedPosition prepared = new PreparedPosition(positions)) {
            require(prepared.x() == 1, "Initial preparation");
            for (int i = 0; i < 100; i++) {
                require(prepared.x() == 1, "Unchanged reuse");
            }
            require(prepared.preparations == 1, "Unchanged data was rebuilt");
            positions.updateData(FloatBuffer.wrap(new float[]{4, 5, 6}));
            require(prepared.x() == 4 && prepared.preparations == 2, "Update was missed");
            positions.dispose();
            require(!prepared.dependencies.isCurrent(prepared.version), "Disposal was missed");
        }
        System.out.println("RGI_PREPARED_DEPENDENCIES_PASS unchanged=100 rebuilds=2 disposal=invalidated");
    }

    private static void require(boolean passed, String message) {
        if (!passed) {
            throw new AssertionError(message);
        }
    }

    private static final class PreparedPosition implements AutoCloseable {
        final RGIResourceDependencies dependencies = new RGIResourceDependencies();
        final VertexBuffer source;
        long version;
        boolean initialized;
        float preparedX;
        int preparations;

        PreparedPosition(VertexBuffer source) {
            this.source = source;
            dependencies.add(source);
        }

        float x() {
            if (!initialized || !dependencies.isCurrent(version)) {
                long candidate = dependencies.version();
                float value = ((FloatBuffer) source.getData()).get(0);
                require(dependencies.isCurrent(candidate), "Source changed during preparation");
                preparedX = value;
                version = candidate;
                initialized = true;
                preparations++;
            }
            return preparedX;
        }

        @Override
        public void close() {
            dependencies.close();
        }
    }
}
