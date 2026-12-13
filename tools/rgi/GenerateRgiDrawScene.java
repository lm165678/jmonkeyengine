/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package jme3tools.rgi;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Quad;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Creates a deterministic CPU submission fixture without a graphics context.
 * All geometry shares one mesh/material but retains separate transforms and
 * ordinary Draw submissions. Run the existing parity harness with GPU Scene
 * disabled in both variants so automatic GPU batching cannot hide submission cost.
 * No user assets or SDK are changed. An existing output is never overwritten.
 *
 * <pre>{@code
 * // 第一步：用与引擎相同的依赖 classpath 编译此诊断工具。
 * javac -cp <engine-runtime-classpath> -d build/rgi-tools tools/rgi/GenerateRgiDrawScene.java
 * // 第二步：创建只属于验证目录的场景；默认 3200 个独立 Geometry。
 * java -cp <engine-runtime-classpath-and-rgi-tools> jme3tools.rgi.GenerateRgiDrawScene build/rgi-draw-assets/Scenes/DrawStress.j3o
 * // 第三步：将 build/rgi-draw-assets 用作 AssetRoot，两版本都传 -DisableGpuScene。
 * // tools/verify-rgi-parity.ps1 ... -Scenes Scenes/DrawStress.j3o -Paths Forward -DisableGpuScene
 * // 第四步：保留 J3O 哈希、实际 Draw 计数、像素和帧时间；不是只看 Geometry 数量。
 * }</pre>
 */
public final class GenerateRgiDrawScene {
    private GenerateRgiDrawScene() {
    }

    public static void main(String[] arguments) throws Exception {
        if (arguments.length < 1 || arguments.length > 2) {
            throw new IllegalArgumentException("Usage: GenerateRgiDrawScene output.j3o [drawCount]");
        }
        int count = arguments.length == 2 ? Integer.parseInt(arguments[1]) : 3200;
        if (count < 1 || count > 100_000) {
            throw new IllegalArgumentException("Draw count must be between 1 and 100000");
        }
        Path output = Path.of(arguments[0]).toAbsolutePath().normalize();
        if (Files.exists(output)) {
            throw new IllegalArgumentException("Refusing to overwrite an existing scene: " + output);
        }
        DesktopAssetManager assets = new DesktopAssetManager(true);
        Material material = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", new ColorRGBA(.35f, .65f, .9f, 1));
        material.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
        int columns = (int) Math.ceil(Math.sqrt(count * 2.0));
        int rows = (count + columns - 1) / columns;
        float stepX = 12f / columns;
        float stepY = 6f / rows;
        Quad mesh = new Quad(stepX * .7f, stepY * .7f);
        Node scene = new Node("RGI independent Draw baseline");
        scene.setUserData("rgi.diagnostic.expectedDraws", count);
        for (int index = 0; index < count; index++) {
            Geometry geometry = new Geometry("Draw " + index, mesh);
            geometry.setMaterial(material);
            geometry.setLocalTranslation(-6f + (index % columns) * stepX,
                    -3f + (index / columns) * stepY, 0);
            scene.attachChild(geometry);
        }
        scene.updateGeometricState();
        Files.createDirectories(output.getParent());
        try (java.io.OutputStream stream = Files.newOutputStream(output,
                java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)) {
            BinaryExporter.getInstance().save(scene, stream);
        }
        System.out.println("RGI_DRAW_SCENE count=" + count + " columns=" + columns
                + " rows=" + rows + " output=" + output);
    }
}
