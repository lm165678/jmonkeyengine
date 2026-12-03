package com.jme3.scene.world;

import com.jme3.export.JmeExporter;
import com.jme3.scene.Node;
import java.io.IOException;

/** Runtime-only child, filtered by WorldNode and never an independently saved asset. */
final class WorldRuntimeNode extends Node {
    WorldRuntimeNode() {
        super("World loaded content");
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        throw new IOException("World runtime content must be saved through its owning world session");
    }
}
