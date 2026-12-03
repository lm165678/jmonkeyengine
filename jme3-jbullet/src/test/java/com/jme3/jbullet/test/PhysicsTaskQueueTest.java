package com.jme3.jbullet.test;

import com.jme3.bullet.PhysicsSpace;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Queue completion is required for streamed collision readiness and retirement. */
public class PhysicsTaskQueueTest {
    @Test
    public void destroyingTheSpaceCancelsWorkThatCanNoLongerExecute() {
        PhysicsSpace space = new PhysicsSpace();
        Future<?> pending = space.enqueue(() -> null);
        space.destroy();
        assertTrue(pending.isCancelled(), "Destroy left a queued future permanently pending");
    }

    @Test
    public void aSingleQueuedTaskRunsOnTheNextPhysicsTick() {
        PhysicsSpace space = new PhysicsSpace();
        try {
            List<Integer> called = new ArrayList<>();
            Future<?> task = space.enqueue(() -> called.add(1));
            space.update(1f / 60, 0);
            assertTrue(task.isDone(), "The first task was discarded instead of invoked");
            assertEquals(List.of(1), called);
        } finally {
            space.destroy();
        }
    }

    @Test
    public void queuedTasksKeepFifoOrderAndDoNotRunTwice() {
        PhysicsSpace space = new PhysicsSpace();
        try {
            List<Integer> called = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                final int id = i;
                space.enqueue(() -> called.add(id));
            }
            space.update(1f / 60, 0);
            space.update(1f / 60, 0);
            assertEquals(List.of(0, 1, 2, 3, 4, 5, 6, 7), called);
        } finally {
            space.destroy();
        }
    }

    @Test
    public void aCancelledTailDoesNotDereferenceAnEmptyQueueOrLoseOtherTasks() {
        PhysicsSpace space = new PhysicsSpace();
        try {
            List<Integer> called = new ArrayList<>();
            space.enqueue(() -> called.add(1));
            Future<?> cancelled = space.enqueue(() -> called.add(2));
            cancelled.cancel(false);
            assertDoesNotThrow(() -> space.update(1f / 60, 0));
            assertEquals(List.of(1), called);
        } finally {
            space.destroy();
        }
    }
}
