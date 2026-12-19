package com.jme3.environment.gi;

import com.jme3.export.*;
import com.jme3.material.Material;
import com.jme3.material.MatParam;
import com.jme3.material.MaterialParams;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.texture.*;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * <p>New bakes store distance mean/second moment in R/G and independent standard
 * deviation in B (A=1). Readers prefer B to avoid half-float cancellation. Old
 * assets with A=0 use the legacy R/G decoder; rebake to recover lost precision.
 * The extra channels already existed, so texture dimensions and memory stay
 * unchanged. Do not edit only R/G of a new bake without updating B/A.</p>
 *

 * <p>SimpleApplication automatically manages attached GiProbeVolume nodes through
 * SceneServicesState. For explicit low-level bindings/streaming as below, call
 * {@code app.getSceneServices().setEnabled(false)} before installing manual
 * bindings. Close manual bindings before enabling automatic services again.
 * Standalone data not attached as a volume is unaffected.</p>
 *

 * Serializable resident GI chunk: SH9 irradiance and octahedral distance moments.
 * Default normalized half storage uses 72 bytes/probe for SH9 and
 * 8*resolution^2 bytes/probe for visibility, excluding atlas padding. Full-float
 * storage doubles these figures. Validity and relocation share SH alpha channels.
 * Separated sky adds 72 bytes/probe in compact storage for sky visibility SH.
 * It does not store sky radiance twice. Legacy total-lighting assets remain
 * supported, but need rebaking to acquire separated sky visibility.
 * No cubemaps survive baking. Split a world into bounded chunks and
 * load/unload these assets with the corresponding geometry. Neighboring chunks
 * should share their boundary probe positions and capture the same surroundings.
 *
 * <p>Binding is explicit and material-owned, so instancing/GpuScene retains its
 * normal material grouping. bind() attaches one chunk; use GiProbeSet or
 * GiProbeStreamer to blend multiple chunks on shared materials. No render path
 * or SDF state is changed. Outside
 * coverage the contribution is zero. Missing data is represented by no binding.
 * Positive visibility weights are normalized relative to their largest weight;
 * low confidence alone does not abruptly discard irradiance. Exactly occluded
 * or invalid neighbors still contribute zero. This sampling correction applies
 * to existing baked assets without rebaking, but cannot recover light absent
 * from captures or add probes to undersampled rooms.
 *
 * <pre>{@code
 * // 第一步：在渲染线程读取已烘焙分块（BinaryExporter/Importer 支持此资源）。
 * GiProbeData data = volume.getData();
 * // 第二步：绑定到内置 PBR、Lighting 或 Unshaded 材质。
 * GiProbeData.Binding binding = data.bind(material, volume.getWorldTranslation(), 0.05f);
 * // 第三步：单体积边界默认按 1 个世界单位渐变，可按场景尺度调整。
 * material.setFloat("GiFadeDistance", 2f);
 * // 第四步：卸载分块或恢复原材质参数；先解绑，再释放资源。
 * binding.close();
 * // 第五步：在工作线程压缩存储；不要同时释放或修改此数据。
 * // try (OutputStream out = Files.newOutputStream(path)) {
 * //     data.saveCompressed(out);
 * // }
 * // 加载同样可在工作线程执行；材质绑定和释放必须回到渲染线程。
 * }</pre>
 * Receivers need position and normal vertex attributes; normal-mapped materials
 * also need tangents. Bind/close and image disposal must run on the render thread, outside drawing.
 * Do not overlap bindings on the same material. Unshaded explicitly opts into
 * additive diffuse GI on binding; its unlit base is retained. Without a binding
 * its original unlit behavior remains.
 * Distance bias uses world units and offsets both visibility queries and the
 * interpolation cell; coverage still uses the unmodified surface. Zero disables
 * the offset. Invalid/fully occluded overlapping grids do not override valid
 * coarse-grid lighting. Coefficients contain irradiance, not irradiance/pi.
 */
public final class GiProbeData implements Savable {
    /** One metadata row followed by an 8x8 octahedral tile in a 9x9 record. */
    static final int OCT_RECORD_ROWS = 1 + GiProbeBaker.OCT_SIZE;
    private Texture2D octahedral;
    private Vector3f origin;
    private Vector3f spacing;
    private Vector3f counts;
    private Texture2D irradiance;
    private Texture2D moments;
    private Texture2D skyVisibility;
    private int resolution;
    private boolean surfaceLayout;
    private int columns;
    private float distanceScale = 1;
    private float irradianceScale = 1;

    /** Serialization constructor. Use the scene baker to create valid data. */
    public GiProbeData() {
    }

    GiProbeData(GiProbeGrid grid, int resolution, float[][] sh, float[][] distances) {
        this(grid, resolution, sh, distances, null, null, false, 1);
    }

    GiProbeData(GiProbeGrid grid, int resolution, float[][] sh, float[][] distances,
            Vector3f[] offsets, boolean[] valid, boolean compact, float maxDistance) {
        this(grid, resolution, sh, distances, offsets, valid, compact, maxDistance, null);
    }

    GiProbeData(GiProbeGrid grid, int resolution, float[][] sh, float[][] distances,
            Vector3f[] offsets, boolean[] valid, boolean compact, float maxDistance, float[][] skySh) {
        origin = grid.getOrigin();
        spacing = grid.getSpacing();
        counts = grid.getCounts();
        this.resolution = resolution;
        int probes = grid.getProbeCount();
        columns = (int) Math.ceil(Math.sqrt(probes));
        int rows = (probes + columns - 1) / columns;
        int bytesPerPixel = compact ? 8 : 16;
        if (compact) {
            distanceScale = maxDistance;
            for (float[] probe : sh) {
                for (float coefficient : probe) {
                    irradianceScale = Math.max(irradianceScale, Math.abs(coefficient));
                }
            }
        }
        ByteBuffer coefficients = BufferUtils.createByteBuffer(columns * 9 * rows * bytesPerPixel);
        ByteBuffer visibility = BufferUtils.createByteBuffer(columns * rows * resolution * resolution * bytesPerPixel);
        for (int p = 0; p < probes; p++) {
            for (int c = 0; c < 9; c++) {
                int pixel = (p / columns * columns * 9 + p % columns * 9 + c) * 4;
                for (int channel = 0; channel < 3; channel++) {
                    put(coefficients, pixel + channel, sh[p][c * 3 + channel] / irradianceScale, compact);
                }
                float alpha = c == 0 && (valid == null || valid[p]) ? 1 : 0;
                if (offsets != null && offsets[p] != null && c >= 1 && c <= 3) {
                    alpha = offsets[p].get(c - 1) / spacing.get(c - 1);
                }
                put(coefficients, pixel + 3, alpha, compact);
            }
            for (int y = 0; y < resolution; y++) {
                for (int x = 0; x < resolution; x++) {
                    int pixel = ((p / columns * resolution + y) * columns * resolution
                            + p % columns * resolution + x) * 4;
                    int source = (y * resolution + x) * 2;
                    put(visibility, pixel, distances[p][source] / distanceScale, compact);
                    put(visibility, pixel + 1, distances[p][source + 1] / distanceScale / distanceScale, compact);
                    // Keep R/G for legacy readers. Independent standard deviation
                    // avoids catastrophic E[d*d]-E[d]^2 cancellation in half floats.
                    // Square root also preserves small normalized variances that
                    // would underflow when stored directly in an RGBA16F channel.
                    double mean = distances[p][source];
                    double variance = Math.max(0.0, (double) distances[p][source + 1] - mean * mean);
                    put(visibility, pixel + 2, (float) (Math.sqrt(variance) / distanceScale), compact);
                    put(visibility, pixel + 3, 1f, compact);
                }
            }
        }
        irradiance = texture(columns * 9, rows, coefficients, compact);
        moments = texture(columns * resolution, rows * resolution, visibility, compact);
        if (skySh != null) {
            ByteBuffer skyBytes = BufferUtils.createByteBuffer(coefficients.capacity());
            for (int p = 0; p < probes; p++) {
                for (int c = 0; c < 9; c++) {
                    int pixel = (p / columns * columns * 9 + p % columns * 9 + c) * 4;
                    for (int channel = 0; channel < 3; channel++) {
                        put(skyBytes, pixel + channel, skySh[p][c * 3 + channel], compact);
                    }
                }
            }
            skyVisibility = texture(columns * 9, rows, skyBytes, compact);
        }
    }

    /** True for free surface positions with spatial-bin neighbor lookup. */
    public boolean isSurfaceLayout() {
        return surfaceLayout;
    }

    // Bin heads and next links occupy reserved coefficient alpha channels 4/5.
    // Full-float storage preserves integer indices and arbitrary position offsets.
    void enableSurfaceLayout() {
        if (irradiance.getImage().getFormat() != Image.Format.RGBA32F) {
            throw new IllegalArgumentException("Surface indices require full precision");
        }
        surfaceLayout = true;
        int count = getGrid().getProbeCount();
        int[] heads = new int[count];
        int[] sizes = new int[count];
        java.util.Arrays.fill(heads, -1);
        ByteBuffer bytes = irradiance.getImage().getData(0);
        Vector3f point = new Vector3f();
        for (int i = 0; i < count; i++) {
            bytes.putFloat((probeComponent(i, 5) + 3) * 4, -1);
            if (!isProbeValid(i)) {
                continue;
            }
            getGrid().position(i, point);
            point.addLocal(getProbeOffset(i, new Vector3f())).subtractLocal(origin);
            int bin = GiSurfaceProbeLayout.bin(point, spacing, counts);
            if (bin < 0 || ++sizes[bin] > GiSurfaceProbeLayout.BIN_CAPACITY) {
                throw new IllegalArgumentException("Invalid surface probe bin or capacity");
            }
            bytes.putFloat((probeComponent(i, 5) + 3) * 4, heads[bin]);
            heads[bin] = i;
        }
        for (int i = 0; i < count; i++) {
            bytes.putFloat((probeComponent(i, 4) + 3) * 4, heads[i]);
        }
        irradiance.getImage().setUpdateNeeded();
    }

    static Texture2D texture(int width, int height, ByteBuffer bytes, boolean compact) {
        Texture2D texture = new Texture2D(new Image(compact ? Image.Format.RGBA16F : Image.Format.RGBA32F,
                width, height, bytes, ColorSpace.Linear));
        texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Nearest);
        texture.setWrap(Texture.WrapMode.EdgeClamp);
        return texture;
    }

    static void put(ByteBuffer target, int component, float value, boolean compact) {
        if (compact) {
            target.putShort(component * 2, com.jme3.math.FastMath.convertFloatToHalf(value));
        } else {
            target.putFloat(component * 4, value);
        }
    }

    static float component(Image image, int index) {
        return image.getFormat() == Image.Format.RGBA16F
                ? com.jme3.math.FastMath.convertHalfToFloat(image.getData(0).getShort(index * 2))
                : image.getData(0).getFloat(index * 4);
    }

    Texture2D irradiance() {
        return irradiance;
    }

    Texture2D moments() {
        return moments;
    }

    Texture2D skyVisibility() {
        return skyVisibility;
    }

    /**
     * @return whether this bake contains optional directional octahedral irradiance
     * @see com.jme3.post.WorldSettings#setOctahedralProbeIrradiance(boolean)
     */
    public boolean hasOctahedralIrradiance() {
        return octahedral != null;
    }

    Image selectedIrradiance(boolean useOctahedral) {
        return (useOctahedral && octahedral != null ? octahedral : irradiance).getImage();
    }

    void setOctahedral(float[][] probes) {
        Image sh = irradiance.getImage();
        int height = Math.multiplyExact(sh.getHeight(), OCT_RECORD_ROWS);
        boolean compact = sh.getFormat() == Image.Format.RGBA16F;
        int width = sh.getWidth();
        ByteBuffer pixels = BufferUtils.createByteBuffer(Math.multiplyExact(width * height, compact ? 8 : 16));
        int size = GiProbeBaker.OCT_SIZE;
        for (int probe = 0; probe < probes.length; probe++) {
            float[] samples = probes[probe];
            if (samples != null) {
                for (int y = 0; y < size; y++) {
                    int row = probe / columns * OCT_RECORD_ROWS + 1 + y;
                    int destination = (row * width + probe % columns * 9) * 4;
                    for (int x = 0; x < size; x++) {
                        for (int channel = 0; channel < 3; channel++) {
                            put(pixels, destination + x * 4 + channel,
                                    samples[(y * size + x) * 3 + channel] / irradianceScale, compact);
                        }
                    }
                }
            }
        }
        copyOctahedralMetadata(pixels, sh, compact);
        octahedral = texture(width, height, pixels, compact);
    }

    private static void copyOctahedralMetadata(ByteBuffer pixels, Image sh, boolean compact) {
        int components = sh.getWidth() * 4;
        for (int y = 0; y < sh.getHeight(); y++) {
            for (int channel = 3; channel < components; channel += 4) {
                put(pixels, y * OCT_RECORD_ROWS * components + channel,
                        component(sh, y * components + channel), compact);
            }
        }
    }

    // Allocate a packed destination once. Only one source brick is needed at a time.
    GiProbeData emptyGrid(GiProbeGrid grid, long budget) throws IOException {
        GiProbeData result = new GiProbeData();
        result.origin = grid.getOrigin();
        result.spacing = grid.getSpacing();
        result.counts = grid.getCounts();
        result.resolution = resolution;
        result.distanceScale = distanceScale;
        result.irradianceScale = irradianceScale;
        int probes = grid.getProbeCount();
        int cols = Math.min(probes, 1024 / Math.max(9, resolution));
        result.columns = cols;
        int rows = (probes + cols - 1) / cols;
        boolean compact = irradiance.getImage().getFormat() == Image.Format.RGBA16F;
        long samples = (long) cols * rows * (compact ? 8 : 16);
        long sh = 9 * samples;
        long visibility = (long) resolution * resolution * samples;
        if (visibility + sh * (1 + (hasSeparatedSky() ? 1 : 0)
                + (octahedral == null ? 0 : OCT_RECORD_ROWS)) > Math.min(budget, Integer.MAX_VALUE)) {
            throw new IOException("Full GI grid exceeds source budget");
        }
        result.irradiance = texture(cols * 9, rows, BufferUtils.createByteBuffer((int) sh), compact);
        result.moments = texture(cols * resolution, rows * resolution,
                BufferUtils.createByteBuffer((int) visibility), compact);
        if (hasSeparatedSky()) {
            result.skyVisibility = texture(cols * 9, rows, BufferUtils.createByteBuffer((int) sh), compact);
        }
        if (octahedral != null) {
            result.octahedral = texture(cols * 9, rows * OCT_RECORD_ROWS,
                    BufferUtils.createByteBuffer((int) sh * OCT_RECORD_ROWS), compact);
        }
        return result;
    }

    void copyInterior(GiProbeData brick, int x, int y, int z, int halo, int cells) throws IOException {
        GiProbeGrid from = brick.getGrid();
        GiProbeGrid to = getGrid();
        int left = Math.max(0, x - halo);
        int bottom = Math.max(0, y - halo);
        int front = Math.max(0, z - halo);
        int nx = (int) counts.x;
        int ny = (int) counts.y;
        int nz = (int) counts.z;
        Vector3f expected = new Vector3f(Math.min(nx, x + cells + halo + 1) - left,
                Math.min(ny, y + cells + halo + 1) - bottom, Math.min(nz, z + cells + halo + 1) - front);
        if (!expected.equals(from.getCounts()) || !spacing.equals(from.getSpacing())
                || !from.getOrigin().equals(origin.add(spacing.mult(new Vector3f(left, bottom, front))))
                || brick.surfaceLayout || resolution != brick.resolution || distanceScale != brick.distanceScale
                || irradianceScale != brick.irradianceScale || hasSeparatedSky() != brick.hasSeparatedSky()
                || (octahedral == null) != (brick.octahedral == null)
                || irradiance.getImage().getFormat() != brick.irradiance.getImage().getFormat()) {
            throw new IOException("Inconsistent GI brick at " + x + ", " + y + ", " + z);
        }
        // Shared endpoints belong to the next block except at the outer face.
        int endX = x + cells >= nx - 1 ? nx : x + cells;
        int endY = y + cells >= ny - 1 ? ny : y + cells;
        int endZ = z + cells >= nz - 1 ? nz : z + cells;
        for (int k = z; k < endZ; k++) {
            for (int j = y; j < endY; j++) {
                for (int i = x; i < endX; i++) {
                    int src = from.index(i - left, j - bottom, k - front);
                    int dst = to.index(i, j, k);
                    copyTile(brick.irradiance, src, irradiance, dst, 9, 1);
                    copyTile(brick.moments, src, moments, dst, resolution, resolution);
                    if (skyVisibility != null) {
                        copyTile(brick.skyVisibility, src, skyVisibility, dst, 9, 1);
                    }
                    if (octahedral != null) {
                        copyTile(brick.octahedral, src, octahedral, dst, 9, OCT_RECORD_ROWS);
                    }
                }
            }
        }
    }

    private static void copyTile(Texture2D src, int from, Texture2D dst, int to, int width, int height) {
        Image input = src.getImage();
        Image output = dst.getImage();
        int bytes = width * (input.getFormat().getBitsPerPixel() / 8);
        int sourceColumns = input.getWidth() / width;
        int targetColumns = output.getWidth() / width;
        ByteBuffer read = input.getData(0).duplicate();
        ByteBuffer write = output.getData(0).duplicate();
        for (int row = 0; row < height; row++) {
            int source = ((from / sourceColumns * height + row) * sourceColumns + from % sourceColumns) * bytes;
            int target = ((to / targetColumns * height + row) * targetColumns + to % targetColumns) * bytes;
            read.limit(source + bytes).position(source);
            write.position(target);
            write.put(read);
        }
    }

    // Repack original texels rather than reconstructing moments or SH. When
    // decimating, express the old physical position relative to the new grid.
    GiProbeData resample(int x0, int y0, int z0, int sx, int sy, int sz,
            int nx, int ny, int nz, int tileSize) {
        GiProbeData result = new GiProbeData();
        result.origin = origin.add(spacing.mult(new Vector3f(x0, y0, z0)));
        Vector3f step = new Vector3f((float) (sx - 1) / (nx - 1),
                (float) (sy - 1) / (ny - 1), (float) (sz - 1) / (nz - 1));
        result.spacing = spacing.mult(step);
        result.counts = new Vector3f(nx, ny, nz);
        result.resolution = tileSize;
        result.irradianceScale = irradianceScale;
        result.distanceScale = distanceScale;
        int probes = nx * ny * nz;
        int cols = Math.min(probes, 1024 / Math.max(9, tileSize));
        result.columns = cols;
        int rows = (probes + cols - 1) / cols;
        boolean compact = irradiance.getImage().getFormat() == Image.Format.RGBA16F;
        int pixelBytes = compact ? 8 : 16;
        ByteBuffer sh = BufferUtils.createByteBuffer(cols * 9 * rows * pixelBytes);
        ByteBuffer sky = hasSeparatedSky() ? BufferUtils.createByteBuffer(sh.capacity()) : null;
        ByteBuffer visibility = BufferUtils.createByteBuffer(cols * rows * tileSize * tileSize * pixelBytes);
        ByteBuffer oct = octahedral == null ? null
                : BufferUtils.createByteBuffer(Math.multiplyExact(sh.capacity(), OCT_RECORD_ROWS));
        GiProbeGrid sourceGrid = getGrid();
        boolean decimated = !step.equals(Vector3f.UNIT_XYZ);
        for (int p = 0; p < probes; p++) {
            float x = p % nx * step.x;
            float y = p / nx % ny * step.y;
            float z = p / (nx * ny) * step.z;
            int ix = Math.round(x);
            int iy = Math.round(y);
            int iz = Math.round(z);
            int from = sourceGrid.index(x0 + ix, y0 + iy, z0 + iz);
            int source = probeComponent(from, 0);
            int target = (p / cols * cols * 9 + p % cols * 9) * 4;
            for (int c = 0; c < 36; c++) {
                put(sh, target + c, component(irradiance.getImage(), source + c), compact);
                if (sky != null) {
                    put(sky, target + c, component(skyVisibility.getImage(), source + c), compact);
                }
            }
            if (decimated) {
                put(sh, target + 7, (component(irradiance.getImage(), source + 7) + ix - x) / step.x, compact);
                put(sh, target + 11, (component(irradiance.getImage(), source + 11) + iy - y) / step.y, compact);
                put(sh, target + 15, (component(irradiance.getImage(), source + 15) + iz - z) / step.z, compact);
            }
            if (oct != null) {
                Image image = octahedral.getImage();
                for (int row = 1; row < OCT_RECORD_ROWS; row++) {
                    int sourceRow = (from / columns * OCT_RECORD_ROWS + row) * image.getWidth() * 4
                            + from % columns * 36;
                    int destinationRow = (p / cols * OCT_RECORD_ROWS + row) * cols * 36 + p % cols * 36;
                    for (int c = 0; c < 36; c++) {
                        put(oct, destinationRow + c, component(image, sourceRow + c), compact);
                    }
                }
            }
            for (int v = 0; v < tileSize; v++) {
                int sv = (2 * v + 1) * resolution / (2 * tileSize);
                for (int u = 0; u < tileSize; u++) {
                    int su = (2 * u + 1) * resolution / (2 * tileSize);
                    int a = ((from / columns * resolution + sv) * columns * resolution
                            + from % columns * resolution + su) * 4;
                    int b = ((p / cols * tileSize + v) * cols * tileSize + p % cols * tileSize + u) * 4;
                    for (int c = 0; c < 4; c++) {
                        put(visibility, b + c, component(moments.getImage(), a + c), compact);
                    }
                }
            }
        }
        result.irradiance = texture(cols * 9, rows, sh, compact);
        if (oct != null) {
            copyOctahedralMetadata(oct, result.irradiance.getImage(), compact);
            result.octahedral = texture(cols * 9, rows * OCT_RECORD_ROWS, oct, compact);
        }
        result.moments = texture(cols * tileSize, rows * tileSize, visibility, compact);
        if (sky != null) {
            result.skyVisibility = texture(cols * 9, rows, sky, compact);
        }
        return result;
    }

    /** True for separated bounce radiance + sky visibility; old assets remain total lighting. */
    public boolean hasSeparatedSky() {
        return skyVisibility != null;
    }

    /** Irradiance composition contract; visibility contains no sky radiance. */
    public enum LightingContent {
        /** Total bake includes direct sky diffuse; suppress runtime sky in coverage. */
        TOTAL_IRRADIANCE,
        /** Surface radiance and a separate visibility field; add visible runtime sky once. */
        BOUNCED_IRRADIANCE_WITH_SKY_VISIBILITY
    }

    /**
     * Returns the existing format's semantics without converting any coefficients.
     * New bakes default to total irradiance, as do legacy data. Rebuild using
     * separateSky=true to opt into separate visibility. Query after bake/load on the owner thread.
     * <pre>{@code
     * // 第一步：载入或完成烘焙后检查格式。
     * GiProbeData.LightingContent content = data.getLightingContent();
     * // 第二步：使用 data.bind 或自动场景服务；合成方式由格式自动选择。
     * // 第三步：旧数据必须重新烘焙才能分离；不能修改标签假装完成转换。
     * }</pre>
     * @return explicit composition semantics
     */
    public LightingContent getLightingContent() {
        return hasSeparatedSky() ? LightingContent.BOUNCED_IRRADIANCE_WITH_SKY_VISIBILITY
                : LightingContent.TOTAL_IRRADIANCE;
    }

    int columns() {
        return columns;
    }

    int resolution() {
        return resolution;
    }

    float distanceScale() {
        return distanceScale;
    }

    float irradianceScale() {
        return irradianceScale;
    }

    /** Returns the uncompressed texture size. The driver or the bindless cache may allocate additional copies. */
    public long getTextureBytes() {
        return (long) irradiance.getImage().getData(0).capacity() + moments.getImage().getData(0).capacity()
                + (skyVisibility == null ? 0 : skyVisibility.getImage().getData(0).capacity())
                + (octahedral == null ? 0 : octahedral.getImage().getData(0).capacity());
    }

    private int probeComponent(int probe, int coefficient) {
        if (probe < 0 || probe >= getGrid().getProbeCount()) {
            throw new IndexOutOfBoundsException("Probe outside volume");
        }
        return (probe / columns * columns * 9 + probe % columns * 9 + coefficient) * 4;
    }

    /** Diagnostic validity flag; disabled probes never contribute to runtime interpolation. */
    public boolean isProbeValid(int probe) {
        return component(irradiance.getImage(), probeComponent(probe, 0) + 3) >= 0.5f;
    }

    /** Writes the baked offset in volume-local world units. For surface layouts
     * this is the free position minus its storage-slot lattice position; it is
     * not a bounded relocation vector and must not be drawn as one. */
    public Vector3f getProbeOffset(int probe, Vector3f store) {
        return store.set(component(irradiance.getImage(), probeComponent(probe, 1) + 3) * spacing.x,
                component(irradiance.getImage(), probeComponent(probe, 2) + 3) * spacing.y,
                component(irradiance.getImage(), probeComponent(probe, 3) + 3) * spacing.z);
    }

    /** CPU diagnostic SH evaluation without neighbor blending, matching the shader's SH convention. */
    public Vector3f evaluateProbeIrradiance(int probe, Vector3f normal, Vector3f store) {
        if (!Vector3f.isValidVector(normal) || normal.lengthSquared() < 1e-12f) {
            throw new IllegalArgumentException("Nonzero finite normal required");
        }
        store.set(0, 0, 0);
        if (!isProbeValid(probe)) {
            return store;
        }
        double[] basis = new double[9];
        GiProbeBaker.basis(normal.normalize(), basis);
        for (int c = 0; c < 9; c++) {
            int index = probeComponent(probe, c);
            store.x += component(irradiance.getImage(), index) * basis[c] * irradianceScale;
            store.y += component(irradiance.getImage(), index + 1) * basis[c] * irradianceScale;
            store.z += component(irradiance.getImage(), index + 2) * basis[c] * irradianceScale;
        }
        return store.set(Math.max(0, store.x), Math.max(0, store.y), Math.max(0, store.z));
    }

    /** Saves the streamed asset with separately compressed irradiance payloads. */
    public void saveCompressed(java.io.OutputStream output) throws IOException {
        // The caller owns the destination. Release the deflater per brick.
        java.io.FilterOutputStream destination = new java.io.FilterOutputStream(output) {
            @Override
            public void write(byte[] bytes, int offset, int count) throws IOException {
                out.write(bytes, offset, count);
            }

            @Override
            public void close() {
            }
        };
        if (octahedral == null) {
            try (java.util.zip.GZIPOutputStream gzip = new java.util.zip.GZIPOutputStream(destination)) {
                new com.jme3.export.binary.BinaryExporter().save(this, gzip);
            }
        } else {
            GiProbeData shared = new GiProbeData();
            shared.origin = origin;
            shared.spacing = spacing;
            shared.counts = counts;
            shared.irradiance = irradiance;
            shared.moments = moments;
            shared.skyVisibility = skyVisibility;
            shared.resolution = resolution;
            shared.columns = columns;
            shared.surfaceLayout = surfaceLayout;
            shared.distanceScale = distanceScale;
            shared.irradianceScale = irradianceScale;
            try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(destination)) {
                zip.putNextEntry(new java.util.zip.ZipEntry("probe-sh.j3o"));
                new com.jme3.export.binary.BinaryExporter().save(shared, zip);
                zip.closeEntry();
                zip.putNextEntry(new java.util.zip.ZipEntry("probe-octahedral.j3o"));
                new com.jme3.export.binary.BinaryExporter().save(octahedral, zip);
                zip.closeEntry();
            }
        }
    }

    /** Loads a compressed chunk on a worker; does not upload GPU resources or close the input. */
    public static GiProbeData loadCompressed(java.io.InputStream input) throws IOException {
        return loadCompressed(input, true);
    }

    static GiProbeData loadCompressed(java.io.InputStream input, boolean loadOctahedral) throws IOException {
        java.io.FilterInputStream source = new java.io.FilterInputStream(input) {
            @Override
            public void close() {
            }
        };
        var header = new java.io.PushbackInputStream(source, 2);
        byte[] signature = header.readNBytes(2);
        header.unread(signature);
        if (signature.length == 2 && signature[0] == 'P' && signature[1] == 'K') {
            try (var zip = new java.util.zip.ZipInputStream(header)) {
                var baseEntry = zip.getNextEntry();
                if (baseEntry == null || !"probe-sh.j3o".equals(baseEntry.getName())) {
                    throw new IOException("Missing shared and SH probe data");
                }
                var base = (GiProbeData) new com.jme3.export.binary.BinaryImporter().load(zip);
                if (loadOctahedral) {
                    try {
                        var octahedralEntry = zip.getNextEntry();
                        if (octahedralEntry == null || !"probe-octahedral.j3o".equals(octahedralEntry.getName())) {
                            throw new IOException("Missing octahedral probe data");
                        }
                        base.octahedral = (Texture2D) new com.jme3.export.binary.BinaryImporter().load(zip);
                        base.validateOctahedral();
                    } catch (IOException | RuntimeException failure) {
                        base.dispose();
                        throw failure;
                    }
                }
                return base;
            }
        }
        try (java.util.zip.GZIPInputStream gzip = new java.util.zip.GZIPInputStream(header)) {
            return (GiProbeData) new com.jme3.export.binary.BinaryImporter().load(gzip);
        }
    }

    private void validateOctahedral() throws IOException {
        validateTexture(octahedral, irradiance.getImage().getWidth(),
                irradiance.getImage().getHeight() * OCT_RECORD_ROWS);
        octahedral.getImage().getData(0).order(ByteOrder.nativeOrder());
    }

    /** Returns a new descriptor; its coordinates remain relative to the volume. */
    public GiProbeGrid getGrid() {
        return new GiProbeGrid(origin, spacing, (int) counts.x, (int) counts.y, (int) counts.z);
    }

    /** Binds this resident chunk. Save the returned handle to restore previous state. */
    public Binding bind(Material material, Vector3f worldOffset, float normalBias) {
        if (!Vector3f.isValidVector(worldOffset) || !Float.isFinite(normalBias) || normalBias < 0) {
            throw new IllegalArgumentException("Finite offset and nonnegative bias required");
        }
        return new Binding(material, worldOffset, normalBias);
    }

    /** Releases GPU image storage after all bindings are closed; CPU data is retained. */
    public void dispose() {
        irradiance.getImage().dispose();
        if (octahedral != null) {
            octahedral.getImage().dispose();
        }
        moments.getImage().dispose();
        if (skyVisibility != null) {
            skyVisibility.getImage().dispose();
        }
    }

    /** Render-thread restoration handle. Closing twice is harmless. */
    public final class Binding implements AutoCloseable {
        private final String[] names = {"GiIrradiance", "GiMoments", "GiOrigin", "GiSpacing",
            "GiCounts", "GiAtlas", "GiBias", "GiEnabled", "GiEncoding", MaterialParams.GI_VOLUME_COUNT, "GiSkyVisibility"};
        private final MatParam[] previous = new MatParam[names.length];
        private Material material;

        private Binding(Material material, Vector3f offset, float bias) {
            for (int i = 0; i < names.length; i++) {
                if (material.getMaterialDef().getMaterialParam(names[i]) == null) {
                    throw new IllegalArgumentException("Material does not declare GI parameter " + names[i]);
                }
                previous[i] = material.getParam(names[i]);
                if (previous[i] != null) {
                    previous[i] = previous[i].clone();
                }
            }
            this.material = material;
            material.setTexture("GiIrradiance", irradiance);
            material.setTexture("GiMoments", moments);
            material.setTexture("GiSkyVisibility", skyVisibility != null ? skyVisibility : irradiance);
            material.setVector3("GiOrigin", origin.add(offset));
            material.setVector3("GiSpacing", spacing.clone());
            material.setVector3("GiCounts", counts.clone());
            material.setVector4("GiAtlas", new Vector4f(columns, irradiance.getImage().getHeight(), resolution + (hasSeparatedSky() ? 0.5f : 0f) + (surfaceLayout ? 0.0625f : 0f), 1));
            material.setVector2("GiEncoding", new com.jme3.math.Vector2f(distanceScale, irradianceScale));
            material.setInt(MaterialParams.GI_VOLUME_COUNT, 0);
            material.setFloat("GiBias", bias);
            material.setBoolean("GiEnabled", true);
        }

        @Override
        public void close() {
            if (material == null) {
                return;
            }
            for (int i = 0; i < names.length; i++) {
                material.clearParam(names[i]);
                if (previous[i] != null) {
                    if (previous[i] instanceof com.jme3.material.MatParamTexture) {
                        material.setTexture(names[i], (Texture) previous[i].getValue());
                    } else {
                        material.setParam(names[i], previous[i].getVarType(), previous[i].getValue());
                    }
                }
            }
            material = null;
        }
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        OutputCapsule out = exporter.getCapsule(this);
        out.write(origin, "origin", null);
        out.write(spacing, "spacing", null);
        out.write(counts, "counts", null);
        out.write(irradiance, "irradiance", null);
        out.write(moments, "moments", null);
        out.write(skyVisibility, "skyVisibility", null);
        out.write(octahedral, "octahedralIrradiance", null);
        out.write(resolution, "resolution", 0);
        out.write(columns, "columns", 0);
        int expectedColumns = (int) Math.ceil(Math.sqrt(getGrid().getProbeCount()));
        int version = surfaceLayout ? 4 : columns != expectedColumns ? 5 : hasSeparatedSky() ? 3 : 2;
        out.write(version, "giFormatVersion", 0);
        out.write(distanceScale, "distanceScale", 1);
        out.write(irradianceScale, "irradianceScale", 1);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        InputCapsule in = importer.getCapsule(this);
        origin = (Vector3f) in.readSavable("origin", null);
        spacing = (Vector3f) in.readSavable("spacing", null);
        counts = (Vector3f) in.readSavable("counts", null);
        irradiance = (Texture2D) in.readSavable("irradiance", null);
        moments = (Texture2D) in.readSavable("moments", null);
        skyVisibility = (Texture2D) in.readSavable("skyVisibility", null);
        octahedral = (Texture2D) in.readSavable("octahedralIrradiance", null);
        resolution = in.readInt("resolution", 0);
        columns = in.readInt("columns", 0);
        int version = in.readInt("giFormatVersion", 0);
        if (version != 0 && version != 2 && version != 3 && version != 4 && version != 5) {
            throw new IOException("Unsupported GI chunk version " + version);
        }
        distanceScale = in.readFloat("distanceScale", 1);
        irradianceScale = in.readFloat("irradianceScale", 1);
        if (!Float.isFinite(distanceScale) || distanceScale <= 0
                || !Float.isFinite(irradianceScale) || irradianceScale <= 0) {
            throw new IOException("Invalid GI encoding scales");
        }
        if (origin == null || spacing == null || counts == null || irradiance == null
                || moments == null || resolution < 2 || columns < 1) {
            throw new IOException("Incomplete GI probe asset");
        }
        try {
            GiProbeGrid grid = getGrid();
            int expectedColumns = (int) Math.ceil(Math.sqrt(grid.getProbeCount()));
            if (!counts.equals(grid.getCounts()) || resolution > 64
                    || (version == 5 ? columns > Math.min(grid.getProbeCount(), 1024 / Math.max(9, resolution))
                            : columns != expectedColumns)
                    || grid.getProbeCount() > 65536) {
                throw new IOException("Invalid GI probe atlas layout");
            }
            int rows = (grid.getProbeCount() + columns - 1) / columns;
            validateTexture(irradiance, columns * 9, rows);
            if (octahedral != null) {
                validateOctahedral();
            }
            if (version == 3 || skyVisibility != null) {
                if (skyVisibility == null) {
                    throw new IOException("Missing separated sky visibility");
                }
                validateTexture(skyVisibility, columns * 9, rows);
                skyVisibility.getImage().getData(0).order(ByteOrder.nativeOrder());
            }
            validateTexture(moments, columns * resolution, rows * resolution);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid GI grid", exception);
        }
        // Serialized ByteBuffers carry native float data. BinaryImporter retains order.
        irradiance.getImage().getData(0).order(ByteOrder.nativeOrder());
        moments.getImage().getData(0).order(ByteOrder.nativeOrder());
        if (version == 4) {
            try {
                enableSurfaceLayout();
            } catch (IllegalArgumentException exception) {
                throw new IOException("Invalid surface probe layout", exception);
            }
        }
        if (version == 0) {
            if (irradiance.getImage().getFormat() != Image.Format.RGBA32F) {
                throw new IOException("Legacy GI assets require full-float irradiance");
            }
            // Legacy atlases reserved all alpha channels as zero and had no invalid probes.
            for (int p = 0; p < getGrid().getProbeCount(); p++) {
                irradiance.getImage().getData(0).putFloat((p / columns * columns * 9 + p % columns * 9) * 16 + 12, 1);
            }
        }
    }

    private static void validateTexture(Texture2D texture, int width, int height) throws IOException {
        Image image = texture.getImage();
        if (image == null || (image.getFormat() != Image.Format.RGBA32F && image.getFormat() != Image.Format.RGBA16F)
                || image.getWidth() != width || image.getHeight() != height
                || image.getData().size() != 1 || image.getData(0) == null
                || image.getData(0).capacity() != (long) width * height * (image.getFormat() == Image.Format.RGBA16F ? 8 : 16)) {
            throw new IOException("Invalid GI float atlas payload");
        }
        texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Nearest);
        texture.setWrap(Texture.WrapMode.EdgeClamp);
    }
}
