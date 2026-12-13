package jme3tools.rgi;

/** Legacy diagnostic entry; the runnable verification now lives in jme3-examples. */
public final class RgiSdsmCheck {
    public static void main(String[] args) throws Exception {
        if (System.getProperty("nativeFolder") == null) {
            System.setProperty("nativeFolder", "build/rgi-execution-20261204/natives");
        }
        jme3test.renderer.TestRGISdsm.main(args);
    }
}
