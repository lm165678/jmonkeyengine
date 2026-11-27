package com.jme3.shadow;

import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.queue.GeometryList;
import com.jme3.renderer.queue.OpaqueComparator;
import com.jme3.renderer.queue.RenderQueue.ShadowMode;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ShadowUtilTest {
    @Test
    public void offscreenCasterPaddingKeepsWorldDepthIndependentOfShadowDistance() {
        float reference = fittedWorldDepth(20f, false);
        assertTrue(reference > 0f);
        for (float distance : new float[] {200f, 2000f}) {
            assertEquals("World-space depth padding must not grow with shadow distance",
                    reference, fittedWorldDepth(distance, false), .001f);
        }
    }

    @Test
    public void matchingCasterAndReceiverCountsKeepTheirExistingDepthFit() {
        float reference = fittedWorldDepth(20f, true);
        assertTrue(reference > 0f);
        for (float distance : new float[] {200f, 2000f}) {
            assertEquals(reference, fittedWorldDepth(distance, true), .001f);
        }
    }

    private static float fittedWorldDepth(float distance, boolean bothReceive) {
        Node scene = new Node();
        Geometry floor = new Geometry("floor", new Box(5f, .1f, 5f));
        floor.setShadowMode(ShadowMode.CastAndReceive);
        scene.attachChild(floor);
        Geometry blocker = new Geometry("blocker", new Box(.1f, 1f, .1f));
        blocker.setLocalTranslation(0f, 1.1f, 0f);
        blocker.setShadowMode(bothReceive ? ShadowMode.CastAndReceive : ShadowMode.Cast);
        scene.attachChild(blocker);
        scene.updateGeometricState();

        Camera view = new Camera(640, 480);
        view.setFrustumPerspective(45f, 640f / 480f, .01f, 500f);
        view.setLocation(new Vector3f(3f, 3f, 6f));
        view.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        ViewPort viewport = new ViewPort("shadow fit", view);
        viewport.attachScene(scene);
        GeometryList receivers = new GeometryList(new OpaqueComparator());
        receivers.add(floor);
        if (bothReceive) {
            receivers.add(blocker);
        }
        Vector3f[] points = new Vector3f[8];
        for (int i = 0; i < points.length; i++) {
            points[i] = new Vector3f();
        }
        ShadowUtil.updateFrustumPoints(view, .01f, 20f, 1f, points);

        Camera shadow = new Camera(1024, 1024);
        shadow.setParallelProjection(true);
        shadow.lookAtDirection(new Vector3f(-1f, -1f, -1f).normalizeLocal(), Vector3f.UNIT_Y);
        shadow.setFrustum(-distance, distance, -1f, 1f, 1f, -1f);
        GeometryList casters = new GeometryList(new OpaqueComparator());
        ShadowUtil.updateShadowCamera(viewport, receivers, shadow, points, casters, 1024f);
        assertEquals("Both casters overlap the fitted split", 2, casters.size());
        var matrix = shadow.getViewProjectionMatrix();
        return 2f / new Vector3f(matrix.m20, matrix.m21, matrix.m22).length();
    }
}
