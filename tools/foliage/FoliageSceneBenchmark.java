package jme3tools.foliage;

/** Enables the scene's optional native physics types before read-only rendering. */
public final class FoliageSceneBenchmark {
    public static void main(String[] args) throws Exception {
        System.load(java.nio.file.Path.of(System.getProperty("nativeFolder"), "bulletjme-x86_64.dll")
                .toAbsolutePath().toString());
        jme3tools.rgi.RgiSceneBenchmark.main(args);
    }
}
