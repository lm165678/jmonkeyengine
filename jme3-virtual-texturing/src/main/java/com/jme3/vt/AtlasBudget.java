package com.jme3.vt;

/**
 * Application-owned byte cap shared by VT pools and other fixed-size atlases.
 * Counts GPU texture payload, excluding staging, feedback and driver overhead.
 * Reservations are thread-safe. Close them only after the owner retires the atlas.
 * No shared cap is installed by default.
 * <pre>{@code
 * // 第一步：为同一世界的 Surface Card 和 VT 建立共享显存预算。
 * AtlasBudget memory = new AtlasBudget(256L << 20);
 * // 第二步：登记现有 SurfaceAttributeAtlas，VT 在创建物理池前会检查余量。
 * try (var cards = memory.reserve(surfaceAtlas.getTextureBytes());
 *      var vt = new VirtualTextures(assets, 32, 16, true)) {
 *     vt.shareBudget(memory);
 *     vt.discover(root, catalog);
 *     vt.attach(viewPort);
 *     // 第三步：运行场景，退出时在渲染线程释放两个所有者。
 *     renderFrames();
 *     surfaceAtlas.close();
 * }
 * }</pre>
 */
public final class AtlasBudget {
    private final long limit;
    private long used;

    public AtlasBudget(long limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("Expected a positive atlas budget");
        }
        this.limit = limit;
    }

    public synchronized long remaining() {
        return limit - used;
    }

    public synchronized Reservation reserve(long bytes) {
        if (bytes <= 0 || bytes > limit - used) {
            throw new IllegalStateException("Exceeded shared atlas budget");
        }
        used += bytes;
        return new Reservation(bytes);
    }

    public final class Reservation implements AutoCloseable {
        private long bytes;

        private Reservation(long bytes) {
            this.bytes = bytes;
        }

        @Override
        public void close() {
            synchronized (AtlasBudget.this) {
                used -= bytes;
                bytes = 0;
            }
        }
    }
}
