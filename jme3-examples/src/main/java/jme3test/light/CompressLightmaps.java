package jme3test.light;

import com.jme3.environment.gi.LightmapImage;
import com.jme3.environment.gi.ProbeLightmapAsset;
import com.jme3.export.Savable;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.vt.PagePack;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Offline migration of an existing lightmap directory. No GPU or keyboard
 * input is required. Run on the examples runtime classpath, for instance
 * {@code java jme3test.light.CompressLightmaps assets/GI/Lightmaps out/Lightmaps}.
 * Each output is reloaded and compared before the directory is published.
 * Existing VT sidecars are rebuilt with their previous page size. A stale
 * sidecar fails the conversion instead of guessing project settings.
 * <pre>{@code
 * // 第一步：关闭烘焙任务，在独立目录运行，不覆盖输入或已有输出。
 * CompressLightmaps.main(new String[]{"assets/GI/Lightmaps", "out/Lightmaps"});
 * // 第二步：检查 VERIFIED 总数，把输出目录作为新版应用的 GI/Lightmaps。
 * // 第三步：回到旧引擎时使用原始目录，旧版无法读取新压缩格式。
 * // 没有 VT 包时不自动开启 VT。需要时在工作线程另外生成。
 * PagePack.build(Path.of("out/Lightmaps/floor.j3o"), 128);
 * }</pre>
 */
public final class CompressLightmaps {
    private CompressLightmaps() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            throw new IllegalArgumentException("Expected input lightmap folder and a new output folder");
        }
        Path input = Path.of(args[0]).toRealPath();
        Path output = Path.of(args[1]).toAbsolutePath().normalize();
        if (!Files.isDirectory(input) || Files.exists(output) || output.startsWith(input)) {
            throw new IOException("Choose a new destination outside the lightmap folder");
        }
        Files.createDirectories(output.getParent());
        if (output.getParent().toRealPath().startsWith(input)) {
            throw new IOException("Destination resolves to the input tree");
        }
        Path stage = Files.createTempDirectory(output.getParent(), ".lightmaps-");
        System.out.println("Staging in " + stage);
        int count = 0;
        try (var files = Files.walk(input)) {
            for (Path file : files.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> p.toString().toLowerCase(Locale.ROOT).endsWith(".j3o")).collect(Collectors.toList())) {
                Path target = stage.resolve(input.relativize(file));
                Files.createDirectories(target.getParent());
                convert(file, target);
                count++;
            }
        }
        if (count == 0) {
            throw new IOException("No lightmap assets in " + input);
        }
        Files.move(stage, output);
        System.out.println("VERIFIED " + count + " lightmaps in " + output);
    }

    private static void convert(Path file, Path target) throws IOException {
        Savable saved = new BinaryImporter().load(file.toFile());
        ProbeLightmapAsset old = ProbeLightmapAsset.fromSaved(saved);
        Savable encoded = saved instanceof Texture2D ? LightmapImage.forStorage((Texture2D) saved) : saved;
        new BinaryExporter().save(encoded, target.toFile());
        ProbeLightmapAsset result = ProbeLightmapAsset.fromSaved(new BinaryImporter().load(target.toFile()));
        if (old.hasSkyBand() != result.hasSkyBand()
                || old.usesDirectionalDirectBands() != result.usesDirectionalDirectBands()
                || !Arrays.equals(old.getDirectShadowIds(), result.getDirectShadowIds())
                || !matches(old.getTexture(), result.getTexture())
                || !matches(old.getDirectTexture(), result.getDirectTexture())) {
            throw new IOException("Lightmap verification failed for " + file);
        }
        if (Files.exists(PagePack.path(file))) {
            try (PagePack pack = PagePack.open(file)) {
                int size = pack.layout().pageSize;
                PagePack.build(target, size);
                if (PagePack.build(target, size)) {
                    throw new IOException("New page pack failed validation for " + file);
                }
            }
        }
        System.out.println(file + " " + Files.size(file) + " -> " + Files.size(target));
    }

    private static boolean matches(Texture2D source, Texture2D result) {
        if (source == null || result == null) {
            return source == result;
        }
        Image a = source.getImage();
        Image b = result.getImage();
        return b instanceof LightmapImage && a.getWidth() == b.getWidth() && a.getHeight() == b.getHeight()
                && Arrays.equals(a.getMipMapSizes(), b.getMipMapSizes())
                && a.getData(0).duplicate().rewind().equals(b.getData(0).duplicate().rewind());
    }
}
