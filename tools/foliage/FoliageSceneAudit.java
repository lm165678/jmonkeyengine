package jme3tools.foliage;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.AssetKey;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.environment.gi.ProbeLightmapControl;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import java.util.LinkedHashSet;
import java.util.Set;

/** Read-only Lightmap reference audit; never saves or rebakes the source scene. */
public final class FoliageSceneAudit {
    private static int geometry;
    private static int controls;
    private static int bound;
    private static final Set<String> paths = new LinkedHashSet<>();

    public static void main(String[] args) {
        System.load(java.nio.file.Path.of(System.getProperty("nativeFolder"), "bulletjme-x86_64.dll")
                .toAbsolutePath().toString());
        DesktopAssetManager assets = new DesktopAssetManager(true);
        assets.registerLocator(args[0], FileLocator.class);
        for (String scene : args[1].split(",")) {
            geometry = 0;
            controls = 0;
            bound = 0;
            paths.clear();
            inspect(assets.loadModel(scene));
            int missing = 0;
            for (String path : paths) {
                if (assets.locateAsset(new AssetKey<>(path)) == null) {
                    missing++;
                    System.out.println("MISSING " + path);
                }
            }
            System.out.println("AUDIT " + scene + " geometries=" + geometry + " lightmapControls="
                    + controls + " boundGiLightmaps=" + bound + " references=" + paths.size() + " missing=" + missing);
        }
    }

    private static void inspect(Spatial spatial) {
        ProbeLightmapControl lightmap = spatial.getControl(ProbeLightmapControl.class);
        if (lightmap != null) {
            controls++;
            paths.add(lightmap.getAssetPath());
            if (lightmap.getDirectionalAssetPath() != null) {
                paths.add(lightmap.getDirectionalAssetPath());
            }
        }
        if (spatial instanceof Geometry) {
            geometry++;
            if (((Geometry) spatial).getMaterial().getTextureParam("GiStaticLightmap") != null) {
                bound++;
            }
        }
        if (spatial instanceof Node) {
            for (Spatial child : ((Node) spatial).getChildren()) {
                inspect(child);
            }
        }
    }
}
