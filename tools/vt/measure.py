"""Run one 1600x900 window. Use a disposable DDS copy and an existing engine native directory."""
import argparse
import csv
import hashlib
import math
import os
from pathlib import Path
import statistics
import subprocess

ROOT = Path(__file__).resolve().parents[2]


def series(directory, name):
    with (directory / ("render-" + name + ".csv")).open() as stream:
        return [float(row[1]) for row in list(csv.reader(stream))[1:]]


def summarize(directory, warmup):
    frames = series(directory, "frame")
    cpu = series(directory, "cpu-submit")
    gpu = series(directory, "gpu-render")
    if (directory / "render-present.csv").exists():
        present = [v / 1e6 for v in series(directory, "present")[warmup:warmup + len(frames)]]
    else:
        present = series(directory, "window-swap")
    if not all(len(data) == len(frames) for data in (cpu, gpu, present)):
        raise ValueError("Incomplete timing samples")
    print("Capture SHA256", hashlib.sha256((directory / "render.rgba").read_bytes()).hexdigest())
    print("phase frames FPS CPU50 GPU50 present50 frame95 frame99 max_ms")
    step = len(frames) // 3
    for name, a, b in [("all", 0, len(frames)), ("cold", 0, step),
                       ("turn", step, step * 2), ("teleport", step * 2, len(frames) - 65)]:
        batch = sorted(frames[a:b])
        p95 = batch[math.ceil(.95 * len(batch)) - 1]
        p99 = batch[math.ceil(.99 * len(batch)) - 1]
        times = [statistics.median(column[a:b]) for column in (cpu, gpu, present)]
        print(name, len(batch), round(1000 / statistics.mean(batch), 2),
              *(round(v, 4) for v in times + [p95, p99, max(batch)]))


def change(text, before, after):
    if text.count(before) != 1:
        raise RuntimeError("Benchmark source changed at " + before)
    return text.replace(before, after)


def prepare(directory, scene, prepass, hiz, depth_inputs=False):
    # Compile an isolated copy. No hooks or timing branches in the shipped renderer.
    job = (ROOT / "tools/rgi/RgiSceneBenchmark.java").read_text(encoding="utf-8")
    job = change(job, "private int frame;", """private int frame;
    private com.jme3.vt.VirtualTextures vt;
    private com.jme3.vt.VirtualTextures.Region region;
    private com.jme3.vt.RuntimePages pages;
    private Spatial modelRoot;
    private com.jme3.vt.TextureCatalog catalog;
    private boolean discovering;
    private long requestedAt;
    private boolean activationReported;
    private com.jme3.scene.Geometry surface;
    private com.jme3.material.Material original;""")
    job = change(job, 'Spatial scene = assetManager.loadModel(System.getProperty("scene", "Scenes/TestScene8.j3o"));',
                 """surface = jme3test.texture.TestVirtualTextures.fixture(assetManager, Path.of(System.getProperty("dds")));
        Spatial scene = surface;
        original = surface.getMaterial();
        String bucket = System.getProperty("alphaBucket");
        if (bucket != null) {
            surface.setQueueBucket(com.jme3.renderer.queue.RenderQueue.Bucket.valueOf(bucket));
            original.setTransparent(true);
            original.getAdditionalRenderState().setBlendMode(com.jme3.material.RenderState.BlendMode.Alpha);
            original.getAdditionalRenderState().setDepthWrite(false);
            original.setColor("BaseColor", new com.jme3.math.ColorRGBA(1f, 1f, 1f, .5f));
        }
        String lightKey = System.getProperty("lightKey");
        if (lightKey != null) {
            try {
                var path = Path.of(System.getProperty("assetRoot")).resolve(lightKey);
                var asset = new com.jme3.export.binary.BinaryImporter().load(path.toFile());
                var light = com.jme3.environment.gi.ProbeLightmapAsset.fromSaved(asset);
                var mesh = surface.getMesh();
                var uv = (java.nio.FloatBuffer) mesh.getBuffer(com.jme3.scene.VertexBuffer.Type.TexCoord).getData();
                mesh.setBuffer(com.jme3.scene.VertexBuffer.Type.TexCoord2, 2, uv.duplicate());
                surface.setMobility(com.jme3.scene.Mobility.Static);
                surface.updateGeometricState();
                surface.addControl(new com.jme3.environment.gi.ProbeLightmapControl(
                        lightKey, surface.getWorldTransform(), 100f));
                surface.setResidentProbeLightmap(light.getTexture(), light.hasSkyBand());
            } catch (java.io.IOException error) {
                throw new IllegalStateException(error);
            }
        }
        if (Boolean.getBoolean("mask")) {
            original.setFloat("AlphaDiscardThreshold", .25f);
        }""")
    start = "int motionFrame = wallWarmupDone ? frame : wallWarmupFrames;"
    if prepass:
        job = change(job, start, f"viewPort.setDepthPrePassMode(com.jme3.renderer.DepthPrePassMode.{prepass});\n        " + start)
    if hiz:
        job = change(job, start, """if (frame == 4) {
            ((com.jme3.renderer.gpuscene.GpuScenePipeline) renderManager.getPipeline(viewPort)).setOcclusionCulling(true);
        }
        """ + start)
    job = change(job, start, start + """
        int n = frame - WARMUP;
        boolean warm = Boolean.getBoolean("prewarm");
        if (n == 1 && vt != null && warm && !Boolean.getBoolean("fixedCamera")) {
            vt.clearFinePages();
        }
        if ((n == 1 || warm) && vt == null && Boolean.getBoolean("enable")) {
            long sessionBegin = System.nanoTime();
            requestedAt = sessionBegin;
            vt = new com.jme3.vt.VirtualTextures(assetManager, Integer.getInteger("poolSide"),
                    Integer.getInteger("uploads"), Boolean.getBoolean("compute"));
            vt.useBindless(Boolean.getBoolean("vtBindless"));
            vt.useSparseHits(Boolean.getBoolean("sparseHits"));
            if (warm) {
                vt.warmFallback(Math.min(8, WARMUP));
            }
            long discoveryBegin = System.nanoTime();
            try {
                if (Boolean.getBoolean("runtime")) {
                    var source = new com.jme3.scene.Geometry("Live surface", new com.jme3.scene.shape.Quad(32, 32));
                    source.setLocalTranslation(-16, 0, 16);
                    source.rotate(-com.jme3.math.FastMath.HALF_PI, 0, 0);
                    source.setMaterial(original);
                    source.updateGeometricState();
                    String coarse = System.getProperty("coarse");
                    pages = coarse == null ? new com.jme3.vt.RuntimePages(4096, 4096,
                            com.jme3.texture.Image.Format.valueOf(System.getProperty("codec")),
                            com.jme3.vt.RuntimePages.topDown(source, 32, 12))
                            : new com.jme3.vt.RuntimePages(com.jme3.vt.PagePack.open(Path.of(coarse)), 2,
                                    com.jme3.vt.RuntimePages.topDown(source, 32, 12));
                    vt.bind(surface, "ColorMap", pages, com.jme3.texture.image.ColorSpace.Linear);
                } else {
                    if (Boolean.getBoolean("asyncDiscovery")) {
                        vt.beginDiscovery(modelRoot, catalog);
                        discovering = true;
                    } else {
                        vt.discover(modelRoot == null ? surface : modelRoot, catalog != null ? catalog
                                : new com.jme3.vt.TextureCatalog(Path.of(System.getProperty("assetRoot"))));
                    }
                    if (!discovering && Boolean.getBoolean("virtualWorld")) {
                        var settings = com.jme3.vt.ProjectPagePacks.settings(Path.of(System.getProperty("assetRoot")));
                        vt.setLodBias(com.jme3.vt.ProjectPagePacks.lodBias(settings));
                        vt.configureTerrain(modelRoot, com.jme3.vt.ProjectPagePacks.pageSize(settings));
                    }
                }
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
            long attachBegin = System.nanoTime();
            if (!discovering) {
                vt.attach(viewPort);
            }
            long attached = System.nanoTime();
            System.out.println("VT_SETUP_MS construct=" + (discoveryBegin - sessionBegin) / 1e6
                    + " discover=" + (attachBegin - discoveryBegin) / 1e6
                    + " attach=" + (attached - attachBegin) / 1e6);
        }
        if (discovering) {
            long poll = System.nanoTime();
            if (vt.finishDiscovery()) {
                discovering = false;
                if (Boolean.getBoolean("virtualWorld")) {
                    try {
                        var settings = com.jme3.vt.ProjectPagePacks.settings(Path.of(System.getProperty("assetRoot")));
                        vt.setLodBias(com.jme3.vt.ProjectPagePacks.lodBias(settings));
                        vt.configureTerrain(modelRoot, com.jme3.vt.ProjectPagePacks.pageSize(settings));
                    } catch (java.io.IOException failure) {
                        throw new IllegalStateException(failure);
                    }
                }
                vt.attach(viewPort);
                System.out.println("VT_PREPARED_MS finish=" + (System.nanoTime() - poll) / 1e6
                        + " elapsed=" + (System.nanoTime() - requestedAt) / 1e6 + " attachedFrame=" + n);
            }
        }
        if (!activationReported && vt != null && vt.isActive()) {
            activationReported = true;
            System.out.println("VT_READY_MS elapsed=" + (System.nanoTime() - requestedAt) / 1e6
                    + " activeFrame=" + (n - 1));
        }
        if (pages != null && n == SAMPLES / 2) {
            vt.invalidate(pages, .4f, .4f, .55f, .55f);
        }
        if (vt != null && Boolean.getBoolean("cycle")) {
            if (n == 30) {
                region = vt.prefetch(surface, 1, .4f, .4f, .6f, .6f);
            }
            if (n == 95) {
                region.capture(() -> System.out.println("VT capture ready " + vt.statistics()));
                region.close();
            }
            if (n == 100 || n == 160) {
                vt.park();
                if (renderManager.isGpuSceneBindlessEnabled() != Boolean.getBoolean("gpuSceneBindless")) {
                    throw new AssertionError("Ordinary binding policy not restored");
                }
                if (surface.getMaterial() != original || viewPort.getProcessors().contains(vt)) {
                    throw new AssertionError("Session still bound when parked");
                }
            }
            if (n == 130 || n == 190) {
                vt.resume();
                if (surface.getMaterial() == original
                        || surface.getMaterial().isBindlessTextures() != Boolean.getBoolean("vtBindless")
                        || renderManager.isGpuSceneBindlessEnabled() != Boolean.getBoolean("gpuSceneBindless")) {
                    throw new AssertionError("Failed to resume");
                }
            }
        }
        if (vt != null && (n == 50 || n == SAMPLES / 3 || n == SAMPLES * 2 / 3 || n == SAMPLES)) {
            System.out.println("VT " + n + " " + vt.statistics());
            if (n == SAMPLES && System.getProperty("alphaBucket") != null
                    && (vt.uploadedPages() <= 1 || surface.getMaterial().getParam("VtMaskedPages") == null
                    || surface.getMaterial().getParamValue("BaseColorMap") != original.getParamValue("BaseColorMap"))) {
                throw new AssertionError("Expected streamed color with original alpha");
            }
            if (n == SAMPLES && (!vt.isActive() || vt.uploadedPages() == 0)) {
                throw new IllegalStateException("No active VT pages");
            }
            if (n == SAMPLES && (vt.failedPages() != 0
                    || (System.getProperty("lightKey") != null && vt.streamedLightmaps() != 1))) {
                throw new AssertionError(vt.statistics());
            }
            if (n == SAMPLES && Boolean.getBoolean("restore")) {
                viewPort.removeProcessor(vt);
                if (surface.getMaterial() != original
                        || renderManager.isGpuSceneBindlessEnabled() != Boolean.getBoolean("gpuSceneBindless")) {
                    throw new AssertionError("Original material lost");
                }
            }
        }
        float angle = n > SAMPLES / 3 && n <= SAMPLES * 2 / 3 ? (float) Math.sin(n * .27) * 1.03f : 0f;
        float offset = n > SAMPLES * 2 / 3 && n < SAMPLES - 65 ? ((n / 9) % 4 - 1.5f) * 7f : 0f;
        if (Boolean.getBoolean("fixedCamera")) {
            angle = 0f;
            offset = 0f;
        }
        cam.setLocation(new com.jme3.math.Vector3f(offset, 0, 6));
        cam.lookAtDirection(new com.jme3.math.Vector3f((float) Math.sin(angle), 0,
                -(float) Math.cos(angle)), com.jme3.math.Vector3f.UNIT_Y);""")
    job = change(job, "RgiSceneBenchmark app = new RgiSceneBenchmark();", """
        if (Boolean.getBoolean("enable") && !Boolean.getBoolean("runtime") && System.getProperty("modelKey") == null) {
            jme3test.texture.TestVirtualTextures.prepare(Path.of(System.getProperty("dds")));
            if (System.getProperty("lightKey") != null) {
                com.jme3.vt.PagePack.build(Path.of(System.getProperty("assetRoot")).resolve(System.getProperty("lightKey")));
            }
        }
        if (System.getProperty("coarse") != null) {
            com.jme3.vt.PagePack.build(Path.of(System.getProperty("coarse")));
        }
        RgiSceneBenchmark app = new RgiSceneBenchmark();""")
    if scene:
        start = job.index('surface = jme3test.texture.TestVirtualTextures.fixture')
        end = job.index('if (Boolean.getBoolean("diagnosticDisableAlphaDiscard"))', start)
        job = job[:start] + """Spatial scene = assetManager.loadModel(System.getProperty("modelKey"));
        modelRoot = scene;
        if (Boolean.getBoolean("freezeReports")) {
            scene.depthFirstTraversal(spatial -> {
                if (spatial instanceof com.jme3.scene.Geometry geometry) {
                    var material = geometry.getMaterial();
                    if (material.getMaterialDef().getMaterialParam("VtFeedbackFrames") != null) {
                        material.setInt("VtFeedbackFrames", WARMUP);
                    }
                }
            });
        }
        for (int sign : new int[]{-1, 1}) {
            var direction = new com.jme3.math.Vector3f(1, -.65f, sign).normalizeLocal();
            var fill = new com.jme3.light.DirectionalLight(direction);
            fill.setColor(com.jme3.math.ColorRGBA.White.mult(4f));
            scene.addLight(fill);
        }
        scene.addLight(new com.jme3.light.AmbientLight(com.jme3.math.ColorRGBA.White.mult(.35f)));
        renderManager.getShadowManager(viewPort).setEnabled(false);
        if (Boolean.getBoolean("enable")) {
            try {
                catalog = new com.jme3.vt.TextureCatalog(Path.of(System.getProperty("assetRoot")));
                if (Boolean.getBoolean("prevalidate")) {
                    long begin = System.nanoTime();
                    int assets = catalog.collect(scene).size();
                    System.out.println("VT_PREVALIDATE_MS " + (System.nanoTime() - begin) / 1e6
                            + " assets=" + assets);
                }
                if (Boolean.getBoolean("preparePacks")) {
                    for (var file : catalog.collect(scene)) {
                        com.jme3.vt.PagePack.build(file);
                    }
                }
            } catch (java.io.IOException error) {
                throw new IllegalStateException(error);
            }
        }
        """ + job[end:]
        # A Y-up atrium, traversed along its long X axis.
        start = job.index('cam.setLocation(new com.jme3.math.Vector3f(offset, 0, 6))')
        end = job.index('com.jme3.math.Vector3f.UNIT_Y);', start) + len('com.jme3.math.Vector3f.UNIT_Y);')
        job = job[:start] + """cam.setLocation(new com.jme3.math.Vector3f(
                offset == 0 ? -7 : offset, 1.7f, .35f));
        float heading = offset > 0 ? com.jme3.math.FastMath.PI + angle : angle;
        cam.lookAtDirection(new com.jme3.math.Vector3f((float) Math.cos(heading), .08f,
                (float) Math.sin(heading)), com.jme3.math.Vector3f.UNIT_Y);
        if (Boolean.getBoolean("virtualWorld")) {
            int sector = offset == 0 ? 0 : (n / 17) % 13 - 6;
            float x = 256f * sector;
            // Warm all seven material variants before the timed stream-only trial.
            float yaw = angle * 3f;
            if (n < -100 && Boolean.getBoolean("prewarmRoute")) {
                x = Math.floorMod(n / 35, 7) * 42f;
                yaw = (float) Math.sin(n * .27) * 3f;
            }
            cam.setLocation(new com.jme3.math.Vector3f(x, 35, x * .5f));
            cam.lookAtDirection(new com.jme3.math.Vector3f((float) Math.sin(yaw), -.55f,
                    -(float) Math.cos(yaw)), com.jme3.math.Vector3f.UNIT_Y);
        }""" + job[end:]
    if depth_inputs:
        start = job.index('surface = jme3test.texture.TestVirtualTextures.fixture')
        end = job.index('if (Boolean.getBoolean("diagnosticDisableAlphaDiscard"))', start)
        job = job[:start] + """Spatial scene = jme3test.texture.TestDepthMaterialInputs.createGrid(assetManager);
        renderManager.setTimer(new com.jme3.system.NanoTimer() {
            @Override
            public float getTimeInSeconds() {
                return frame / 60f;
            }
        });
        """ + job[end:]
    (directory / "RgiSceneBenchmark.java").write_text(job, encoding="utf-8")
    swap = (ROOT / "jme3-vulkan/src/main/java/com/jme3/renderer/vulkan/VulkanSwapchain.java").read_text(encoding="utf-8")
    call = "int result = vkQueuePresentKHR(queue, present);"
    swap = change(swap, call, "long startNanos = System.nanoTime();\n            " + call +
                  "\n            VtPresentTime.record(System.nanoTime() - startNanos);")
    swap += """
final class VtPresentTime {
    private static final long[] times = new long[Integer.getInteger("warmup") + Integer.getInteger("samples") + 64];
    private static int n;
    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try (java.io.PrintWriter out = new java.io.PrintWriter(System.getProperty("output") + "-present.csv")) {
                out.println("index,ns");
                for (int i = 0; i < n; i++) {
                    out.println(i + "," + times[i]);
                }
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
        }));
    }

    static void record(long elapsed) {
        times[n++] = elapsed;
    }
}
"""
    (directory / "VulkanSwapchain.java").write_text(swap, encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("backend", choices=["opengl", "vulkan"])
    parser.add_argument("dds", type=Path, help="DDS copy or a disposable Assets directory when using --scene")
    parser.add_argument("--scene", help="Model key for the Y-up atrium workload, e.g. Models/Sponza/Sponza.gltf")
    parser.add_argument("--prewarm-route", action="store_true",
                        help="Exercise terrain shader variants before timing the world route")
    parser.add_argument("--prevalidate", action="store_true",
                        help="Resolve DDS keys and validate manifest hashes before timing scene activation")
    parser.add_argument("--direct-io", action="store_true",
                        help="Use aligned, unbuffered reads of existing VT packs in the diagnostic JVM")
    parser.add_argument("--world", action="store_true",
                        help="Use TestVirtualWorld's 4 km camera route and saved RVT/AVT settings")
    parser.add_argument("--pool-side", type=int, default=16)
    parser.add_argument("--uploads", type=int, default=8)
    parser.add_argument("--prepare-packs", action="store_true", help="Build referenced packs during scene setup")
    parser.add_argument("--fixed", action="store_true", help="Hold the camera still and keep warmed pages")
    parser.add_argument("--freeze-reports", action="store_true",
                        help="After warmup, suppress fragment feedback on a fixed, resident scene for profiling")
    parser.add_argument("--passes", action="store_true",
                        help="Measure exclusive profiler segments separately from ordinary frame timings")
    parser.add_argument("natives", type=Path)
    parser.add_argument("--mode", choices=["off", "cpu", "compute"], default="compute")
    parser.add_argument("--model", default="Unshaded", choices=["Unshaded", "PBRLighting", "Lighting"])
    parser.add_argument("--path", default="Forward")
    parser.add_argument("--prepass", choices=["Disabled", "OccludersOnly", "OpaqueOnly", "MaskedOnly", "OpaqueAndMasked"])
    parser.add_argument("--hiz", action="store_true")
    parser.add_argument("--first-use", action="store_true")
    parser.add_argument("--async-discovery", action="store_true",
                        help="Measure file preparation while the ordinary scene keeps drawing")
    parser.add_argument("--mask", action="store_true")
    parser.add_argument("--depth-inputs", action="store_true",
                        help="Measure the sampled cutout and animated vertex grid in a 1600x900 window")
    parser.add_argument("--alpha-bucket", choices=["Transparent", "Translucent"],
                        help="Draw only a half-transparent PBR quad and verify fine-page feedback")
    parser.add_argument("--restore", action="store_true")
    parser.add_argument("--cycle", action="store_true")
    parser.add_argument("--bindless", action="store_true", help="Request bindless on the ordinary path")
    parser.add_argument("--vt-bindless", action="store_true", help="Request bindless for VT and GPU Scene")
    parser.add_argument("--sparse-hits", action="store_true", help="Refresh LRU at 1/32 instead of 1/8")
    parser.add_argument("--stack", action="store_true")
    parser.add_argument("--runtime", action="store_true")
    parser.add_argument("--codec", choices=["DXT1", "DXT5", "RGTC2"], default="DXT1")
    parser.add_argument("--coarse", type=Path)
    parser.add_argument("--lightmap", type=Path, help="Local ProbeLightmapAsset copy under the DDS directory")
    parser.add_argument("--warmup", type=int, default=600)
    parser.add_argument("--samples", type=int, default=2400)
    parser.add_argument("--cp", type=Path, default=ROOT / "build/vt-benchmark/classpath.txt")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    if args.world:
        args.scene = "World.j3o"
    if args.async_discovery and (not args.scene or args.mode == "off" or not args.first_use):
        parser.error("--async-discovery needs --first-use, --scene or --world and enabled VT")
    if args.prevalidate and (not args.scene or args.mode == "off" or args.prepare_packs):
        parser.error("--prevalidate needs a VT scene with existing page packs")
    if args.direct_io and (args.mode == "off" or args.prepare_packs or args.runtime):
        parser.error("--direct-io needs existing disk page packs and enabled VT")
    if args.depth_inputs and (args.scene or args.mode != "off" or args.hiz or args.lightmap or args.runtime
                              or args.alpha_bucket or args.coarse or args.stack or args.mask or args.cycle):
        parser.error("--depth-inputs needs --mode off without a scene, Hi-Z or quad-specific options")
    if args.scene and (args.stack or args.runtime or args.coarse or args.lightmap or args.cycle
                       or args.restore or args.mask or not args.dds.is_dir()):
        parser.error("--scene requires an Assets directory and no quad-specific options")
    if args.prepare_packs and not args.scene:
        parser.error("--prepare-packs requires --scene")
    if args.stack and args.model != "PBRLighting":
        parser.error("--stack needs --model PBRLighting, normal.dds and orm.dds")
    if args.alpha_bucket and (args.scene or args.model != "PBRLighting" or args.lightmap or args.stack or args.mask):
        parser.error("--alpha-bucket needs a single --model PBRLighting quad")
    if (args.runtime or args.coarse) and args.model != "Unshaded":
        parser.error("The runtime fixture uses Unshaded")
    if args.lightmap and args.model != "PBRLighting":
        parser.error("--lightmap needs --model PBRLighting")
    if args.samples < 300 or args.warmup < 1:
        parser.error("Use at least 300 samples and one warmup frame")
    if args.freeze_reports and (not args.fixed or not args.scene or args.mode != "compute"
                                or args.first_use or args.warmup < 300):
        parser.error("--freeze-reports needs --scene, --fixed, compute feedback and 300+ warmup frames")
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=False)
    prepare(out, args.scene, args.prepass, args.hiz, args.depth_inputs)
    cp = str(out) + os.pathsep + args.cp.read_text(encoding="utf-8").strip()
    sources = [out / "RgiSceneBenchmark.java", out / "VulkanSwapchain.java"]
    if args.direct_io:
        # Keep non-portable JDK file options out of the shipped runtime.
        original = ROOT / "jme3-virtual-texturing/src/main/java/com/jme3/vt/PagePack.java"
        pack = change(original.read_text(encoding="utf-8"), "FileChannel.open(path(source))",
                      "DirectPageReads.open(path(source))")
        (out / "PagePack.java").write_text(pack.replace("load(channel,", "DirectPageReads.load(channel,"),
                                           encoding="utf-8")
        sources.extend([out / "PagePack.java", ROOT / "tools/vt/DirectPageReads.java"])
    subprocess.run(["javac", "-proc:none", "-encoding", "UTF-8", "-cp", cp, "-d", str(out),
                    *map(str, sources)], check=True, cwd=ROOT)
    options = dict(display=True, fullscreen=False, width=1600, height=900,
                   gpuSceneBindless=args.bindless or args.vt_bindless, vtBindless=args.vt_bindless,
                   sparseHits=args.sparse_hits, freezeReports=args.freeze_reports,
                   backend=args.backend, nativeFolder=args.natives.resolve(), dds=args.dds.resolve(),
                   assetRoot=args.dds.resolve().parent, output=out / "render", samples=args.samples,
                   warmup=args.warmup, path=args.path, model=args.model, mask=args.mask, restore=args.restore,
                   poolSide=args.pool_side, uploads=args.uploads, diagnosticPassTiming=args.passes, fixedCamera=args.fixed,
                   windowTiming=args.backend == "opengl", enable=args.mode != "off", compute=args.mode == "compute",
                   prewarm=not args.first_use, cycle=args.cycle, stack=args.stack,
                   runtime=args.runtime or args.coarse is not None, codec=args.codec)
    if args.world:
        options.update(virtualWorld=True, prewarmRoute=args.prewarm_route)
    if args.depth_inputs:
        options.update(gpuScene=False, fixedCamera=True)
    if args.scene:
        options.update(assetRoot=args.dds.resolve(), modelKey=args.scene, preparePacks=args.prepare_packs,
                       prevalidate=args.prevalidate, asyncDiscovery=args.async_discovery)
    if args.coarse:
        options["coarse"] = args.coarse.resolve()
    if args.alpha_bucket:
        options["alphaBucket"] = args.alpha_bucket
    if args.lightmap:
        options["lightKey"] = args.lightmap.resolve().relative_to(args.dds.resolve().parent).as_posix()
    flags = [f"-D{k}={str(v).lower() if isinstance(v, bool) else v}" for k, v in options.items()]
    command = ["java", "--enable-native-access=ALL-UNNAMED", "-Xms1g", "-Xmx4g", *flags,
               "-cp", cp, "jme3tools.rgi.RgiSceneBenchmark"]
    # Keep console diagnostics out of synchronous writes to the benchmark
    # directory on the render thread, particularly on the statistics frames.
    result = subprocess.run(command, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    (out / "log.txt").write_bytes(result.stdout)
    if result.returncode:
        raise SystemExit(f"Renderer exited with {result.returncode}. See {out / 'log.txt'}")
    if args.freeze_reports:
        stats = [int(line.split("requests=")[-1].split()[0]) for line in (out / "log.txt").read_text(errors="replace").splitlines()
                 if line.startswith("VT ") and "requests=" in line]
        if len(stats) < 2 or stats[-2] != stats[-1]:
            raise SystemExit("Feedback still changing. Check VtFeedbackFrames and warmup.")
    if args.passes:
        with (out / "render-passes.csv").open() as stream:
            rows = list(csv.DictReader(stream))
        if not any(float(r["gpu_average_ms"]) > 0 for r in rows):
            raise SystemExit("No nonzero GPU times. Check timer query support")
        for r in sorted(rows, key=lambda row: -float(row["gpu_average_ms"])):
            if "/VT/" in r["path"] or float(r["gpu_average_ms"]) >= .01:
                print(r["path"], r["cpu_average_ms"], r["gpu_average_ms"])
    else:
        summarize(out, args.warmup)


if __name__ == "__main__":
    main()
