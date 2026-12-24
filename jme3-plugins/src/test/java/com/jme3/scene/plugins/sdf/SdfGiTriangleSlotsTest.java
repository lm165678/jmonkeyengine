package com.jme3.scene.plugins.sdf;

import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public class SdfGiTriangleSlotsTest {
    @Test
    public void holesCoalesceWithoutCrossingPagesAndOnlyUnusedTailsAreCleared() {
        SdfGiTriangleSlots slots = new SdfGiTriangleSlots(10, 20);
        var first = slots.spans(3, 3).get(0);
        var second = slots.spans(6, 8);
        slots.release(second.get(0));
        slots.release(second.get(1));
        slots.release(first);
        var ranges = slots.allocate(9);
        assertEquals(2, ranges.size());
        assertEquals(3, ranges.get(0).offset);
        assertEquals(7, ranges.get(0).length);
        assertEquals(1, ranges.get(1).page);
        assertEquals(2, ranges.get(1).length);
        SdfGiTriangleInputs edits = new SdfGiTriangleInputs();
        slots.eraseUnused(first, edits);
        slots.eraseUnused(second.get(0), edits);
        slots.eraseUnused(second.get(1), edits);
        assertEquals(1, edits.rangeCount());
        assertEquals(2, edits.triangleCount());
        assertEquals(20, slots.end());
    }

    @Test(expected = IllegalArgumentException.class)
    public void doubleReleaseRejected() {
        SdfGiTriangleSlots slots = new SdfGiTriangleSlots(10, 10);
        var range = slots.spans(0, 10).get(0);
        slots.release(range);
        slots.release(range);
    }

    @Test
    public void fragmentedEditsNeverOverlapOrGrowPastPeakDemand() {
        Random random = new Random(2412);
        SdfGiTriangleSlots slots = new SdfGiTriangleSlots(37, 0);
        List<List<SdfGiTriangleSlots.Span>> owners = new ArrayList<>();
        BitSet active = new BitSet();
        int peak = 0;
        for (int i = 0; i < 5000; i++) {
            if (!owners.isEmpty() && random.nextBoolean()) {
                for (var range : owners.remove(random.nextInt(owners.size()))) {
                    slots.release(range);
                    int base = range.page * 37 + range.offset;
                    active.clear(base, base + range.length);
                }
            } else {
                int size = random.nextInt(90) + 1;
                int start = active.cardinality();
                var spans = slots.allocate(size);
                owners.add(spans);
                for (var range : spans) {
                    int base = range.page * 37 + range.offset;
                    assertTrue(range.offset + range.length <= 37);
                    assertTrue(active.get(base, base + range.length).isEmpty());
                    active.set(base, base + range.length);
                }
                assertEquals(start + size, active.cardinality());
            }
            peak = Math.max(peak, active.cardinality());
            assertEquals(peak, slots.end());
        }
    }

    @Test
    public void fixedWindowPublishesOnlyNetChanges() {
        Node root = new Node();
        Geometry a = new Geometry("a", new Box(1, 1, 1));
        Geometry b = new Geometry("b", a.getMesh());
        Geometry c = new Geometry("c", a.getMesh());
        root.attachChild(a);
        root.attachChild(b);
        root.updateGeometricState();
        try (SurfaceSceneIndex index = new SurfaceSceneIndex(root, 4, null)) {
            var selection = new SdfGiSelection(index.query(Vector3f.ZERO, 10), false, Vector3f.ZERO, 0);
            a.removeFromParent();
            root.attachChild(c);
            root.updateGeometricState();
            index.synchronize();
            assertTrue(selection.update(index, Vector3f.ZERO, 10));
            assertEquals(List.of(b, c), selection);
            assertEquals(List.of(a), selection.removed);
            assertEquals(List.of(c), selection.added);
            b.move(20, 0, 0);
            root.updateGeometricState();
            index.synchronize(true);
            assertTrue(selection.update(index, Vector3f.ZERO, 10));
            assertEquals(List.of(c), selection);
            assertEquals(List.of(b), selection.removed);
            assertTrue(selection.added.isEmpty());
            assertEquals(2, selection.revision);
        }
    }
}
