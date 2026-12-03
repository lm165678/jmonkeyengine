package com.jme3.bullet.world;

import com.jme3.bullet.BulletAppState;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.HeightfieldCollisionShape;
import com.jme3.bullet.control.AbstractPhysicsControl;
import com.jme3.bullet.control.BetterCharacterControl;
import com.jme3.bullet.control.CharacterControl;
import com.jme3.bullet.control.GhostControl;
import com.jme3.bullet.control.PhysicsControl;
import com.jme3.bullet.control.RigidBodyControl;
import com.jme3.bullet.control.VehicleControl;
import com.jme3.bullet.joints.PhysicsJoint;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.scene.vegetation.VegetationInstancedNode;
import com.jme3.scene.world.WorldContent;
import com.jme3.scene.world.WorldContentLifecycle;
import com.jme3.scene.world.WorldObject;
import com.jme3.terrain.geomipmap.TerrainQuad;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Optional JBullet collision readiness for streamed terrain and authored controls.
 * Heightfields cook on streaming workers; additions/removals use the physics queue.
 * Content enters the live scene only after addition completes. Uses an explicitly
 * attached sequential BulletAppState, also reused by ordinary scene services.
 * Parallel physics and custom PhysicsControl implementations require a dedicated
 * lifecycle adapter; they are rejected rather than silently bypassing readiness.
 * Existing control shapes, collision groups, enabled flags and joints are retained.
 * Controls must use world-space physics. Joints must remain inside one logical
 * payload; cross-object joints need a separate reference/pinning service.
 * <pre>{@code
 * // 第一步：先建立并保留应用的物理状态，默认顺序模式。
 * BulletAppState physics = new BulletAppState();
 * stateManager.attach(physics);
 * // 第二步：为世界建立流送与碰撞服务；true 为没有物理控制器的地形生成高度场。
 * WorldStreamingState streaming = new WorldStreamingState(world);
 * WorldPhysicsLifecycle collisions = new WorldPhysicsLifecycle(physics, true);
 * streaming.setContentLifecycle(collisions);
 * stateManager.attach(streaming);
 * // 第三步：角色传送前等待目标索引内容就绪；没有地面资产的空区域并不保证可行走。
 * boolean ready = streaming.isRegionReady(cellX, cellZ, cellX, cellZ);
 * // 第四步：先 detach 流送器，继续物理 tick，isDrained 后才 detach 物理状态。
 * stateManager.detach(streaming);
 * // 在后续更新中检查 collisions.isDrained()，不要阻塞物理线程。
 * }</pre>
 * Runtime-only heightfield bodies are not added as Spatial controls and are never
 * serialized into world payloads. Vegetation has no automatic per-instance bodies;
 * convert selected instances to ordinary objects and author their colliders.
 */
public final class WorldPhysicsLifecycle implements WorldContentLifecycle {
    private final BulletAppState physics;
    private final boolean generateTerrain;
    private final AtomicInteger preparedCount = new AtomicInteger();
    private final AtomicInteger pendingOperations = new AtomicInteger();

    public WorldPhysicsLifecycle(BulletAppState physics, boolean generateTerrain) {
        this.physics = java.util.Objects.requireNonNull(physics, "physics");
        this.generateTerrain = generateTerrain;
    }

    /** @return prepared payload leases, including retained prefetch data */
    public int getPreparedCount() {
        return preparedCount.get();
    }

    /** @return queued/in-progress physics additions or removals */
    public int getPendingOperationCount() {
        return pendingOperations.get();
    }

    /** @return true after every lease retired and every queued removal completed */
    public boolean isDrained() {
        return preparedCount.get() == 0 && pendingOperations.get() == 0;
    }

    @Override
    public Prepared prepare(WorldObject descriptor, WorldContent content) throws IOException {
        if (physics.getThreadingType() != BulletAppState.ThreadingType.SEQUENTIAL) {
            throw new IOException("WorldPhysicsLifecycle currently requires sequential BulletAppState");
        }
        content.updateGeometricState();
        List<Binding> controls = new ArrayList<>();
        List<TerrainBody> terrains = new ArrayList<>();
        collect(content, false, controls, terrains);
        Set<PhysicsRigidBody> bodies = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Binding binding : controls) {
            if (binding.control instanceof PhysicsRigidBody) {
                bodies.add((PhysicsRigidBody) binding.control);
            }
        }
        Set<PhysicsJoint> joints = Collections.newSetFromMap(new IdentityHashMap<>());
        for (PhysicsRigidBody body : bodies) {
            for (PhysicsJoint joint : body.getJoints()) {
                if (!bodies.contains(joint.getBodyA()) || joint.getBodyB() != null && !bodies.contains(joint.getBodyB())) {
                    throw new IOException("Cross-payload physics joints require a separate world reference service");
                }
                joints.add(joint);
            }
        }
        preparedCount.incrementAndGet();
        return new Lease(controls, terrains, new ArrayList<>(joints));
    }

    private void collect(Spatial spatial, boolean ancestorPhysics, List<Binding> controls, List<TerrainBody> terrains) throws IOException {
        if (spatial instanceof VegetationInstancedNode) {
            return;
        }
        boolean controlled = ancestorPhysics;
        for (int index = 0; index < spatial.getNumControls(); index++) {
            if (!(spatial.getControl(index) instanceof PhysicsControl)) {
                continue;
            }
            PhysicsControl control = (PhysicsControl) spatial.getControl(index);
            if (!supported(control) || usesLocalCoordinates(control)) {
                throw new IOException("World physics requires supported controls using world-space coordinates: " + control.getClass().getName());
            }
            if (control.getPhysicsSpace() != null) {
                throw new IOException("Detached world physics control already belongs to a physics space");
            }
            controls.add(new Binding(control, spatial));
            controlled = true;
        }
        if (spatial instanceof TerrainQuad && !controlled && generateTerrain) {
            TerrainQuad terrain = (TerrainQuad) spatial;
            float[] heights = terrain.getHeightMap().clone();
            for (float height : heights) {
                if (!Float.isFinite(height)) {
                    throw new IOException("Terrain collision cannot contain non-finite heights");
                }
            }
            HeightfieldCollisionShape shape = new HeightfieldCollisionShape(heights, terrain.getWorldScale().clone());
            PhysicsRigidBody body = new PhysicsRigidBody(shape, 0);
            body.setUserObject(terrain);
            terrains.add(new TerrainBody(terrain, body));
            controlled = true;
        }
        if (spatial instanceof Node) {
            for (Spatial child : ((Node) spatial).getChildren()) {
                collect(child, controlled, controls, terrains);
            }
        }
    }

    private static boolean supported(PhysicsControl control) {
        return control instanceof RigidBodyControl || control instanceof VehicleControl || control instanceof GhostControl
                || control instanceof CharacterControl || control instanceof BetterCharacterControl;
    }

    private static boolean usesLocalCoordinates(PhysicsControl control) {
        if (control instanceof RigidBodyControl) {
            return ((RigidBodyControl) control).isApplyPhysicsLocal();
        }
        if (control instanceof VehicleControl) {
            return ((VehicleControl) control).isApplyPhysicsLocal();
        }
        if (control instanceof GhostControl) {
            return ((GhostControl) control).isApplyPhysicsLocal();
        }
        if (control instanceof CharacterControl) {
            return ((CharacterControl) control).isApplyPhysicsLocal();
        }
        return control instanceof AbstractPhysicsControl && ((AbstractPhysicsControl) control).isApplyPhysicsLocal();
    }

    private final class Lease implements Prepared {
        private final List<Binding> controls;
        private final List<TerrainBody> terrains;
        private final List<PhysicsJoint> joints;
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile int generation;
        private PhysicsSpace space;
        private Future<?> admission;
        private final Set<PhysicsControl> registeredControls = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<PhysicsRigidBody> registeredTerrains = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<PhysicsJoint> registeredJoints = Collections.newSetFromMap(new IdentityHashMap<>());
        private final java.util.concurrent.ConcurrentLinkedQueue<Operation> operations = new java.util.concurrent.ConcurrentLinkedQueue<>();

        Lease(List<Binding> controls, List<TerrainBody> terrains, List<PhysicsJoint> joints) {
            this.controls = controls;
            this.terrains = terrains;
            this.joints = joints;
        }

        @Override
        public void activate(WorldContent content) throws IOException {
            if (closed.get()) {
                throw new IOException("World physics preparation has retired");
            }
            PhysicsSpace current = physics.getPhysicsSpace();
            if (current == null || space != null && space != current) {
                throw new IOException("Initialize and retain BulletAppState before world streaming");
            }
            space = current;
            List<Runnable> placements = new ArrayList<>();
            for (Binding binding : controls) {
                Vector3f location = binding.spatial.getWorldTranslation().clone();
                Quaternion rotation = binding.spatial.getWorldRotation().clone();
                placements.add(() -> place(binding.control, location, rotation));
            }
            for (TerrainBody terrain : terrains) {
                Vector3f location = terrain.spatial.getWorldTranslation().clone();
                Quaternion rotation = terrain.spatial.getWorldRotation().clone();
                Vector3f scale = terrain.spatial.getWorldScale().clone();
                if (scale.x <= 0 || scale.y <= 0 || scale.z <= 0) {
                    throw new IOException("Terrain collision requires positive world scale");
                }
                placements.add(() -> {
                    terrain.body.getCollisionShape().setScale(scale);
                    terrain.body.setPhysicsLocation(location);
                    terrain.body.setPhysicsRotation(rotation);
                });
            }
            int token = ++generation;
            admission = enqueue(() -> {
                if (closed.get() || generation != token) {
                    return;
                }
                for (Runnable placement : placements) {
                    placement.run();
                }
                for (Binding binding : controls) {
                    if (binding.control.getPhysicsSpace() != null && binding.control.getPhysicsSpace() != space) {
                        throw new IllegalStateException("World physics control was moved to a different physics space");
                    }
                    registeredControls.add(binding.control);
                    space.add(binding.control);
                }
                for (TerrainBody terrain : terrains) {
                    registeredTerrains.add(terrain.body);
                    space.add(terrain.body);
                }
                for (PhysicsJoint joint : joints) {
                    registeredJoints.add(joint);
                    space.add(joint);
                }
            });
        }

        private Future<?> enqueue(Runnable task) {
            Operation operation = new Operation();
            operations.add(operation);
            pendingOperations.incrementAndGet();
            try {
                Future<?> future = space.enqueue(() -> {
                    try {
                        task.run();
                    } finally {
                        complete(operation);
                    }
                    return null;
                });
                operation.future = future;
                return future;
            } catch (RuntimeException failure) {
                complete(operation);
                throw failure;
            }
        }

        private void complete(Operation operation) {
            if (operation.completed.compareAndSet(false, true)) {
                pendingOperations.decrementAndGet();
                operations.remove(operation);
            }
        }

        @Override
        public boolean isReady() throws IOException {
            if (admission == null || !admission.isDone()) {
                return false;
            }
            try {
                admission.get();
                return true;
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while checking world physics", failure);
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.CancellationException failure) {
                throw new IOException("World physics admission failed", failure);
            }
        }

        @Override
        public void deactivate() {
            generation++;
            if (space != null && space.getDynamicsWorld() == null) {
                for (Operation operation : operations) {
                    if (operation.future != null) {
                        operation.future.cancel(false);
                    }
                    complete(operation);
                }
                for (PhysicsControl control : registeredControls) {
                    if (control.getPhysicsSpace() == space) {
                        control.setPhysicsSpace(null);
                    }
                }
                registeredControls.clear();
                registeredTerrains.clear();
                registeredJoints.clear();
                return;
            }
            if (space != null) {
                enqueue(() -> {
                    for (PhysicsJoint joint : registeredJoints) {
                        space.remove(joint);
                    }
                    registeredJoints.clear();
                    for (PhysicsControl control : registeredControls) {
                        if (control.getPhysicsSpace() == space) {
                            space.remove(control);
                        }
                    }
                    registeredControls.clear();
                    for (PhysicsRigidBody terrain : registeredTerrains) {
                        space.remove(terrain);
                    }
                    registeredTerrains.clear();
                });
            }
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                preparedCount.decrementAndGet();
            }
        }
    }

    private static void place(PhysicsControl control, Vector3f location, Quaternion rotation) {
        if (control instanceof PhysicsRigidBody) {
            ((PhysicsRigidBody) control).setPhysicsLocation(location);
            ((PhysicsRigidBody) control).setPhysicsRotation(rotation);
        } else if (control instanceof GhostControl) {
            ((GhostControl) control).setPhysicsLocation(location);
            ((GhostControl) control).setPhysicsRotation(rotation);
        } else if (control instanceof CharacterControl) {
            ((CharacterControl) control).warp(location);
        } else if (control instanceof BetterCharacterControl) {
            ((BetterCharacterControl) control).warp(location);
        }
    }

    private static final class Binding {
        final PhysicsControl control;
        final Spatial spatial;

        Binding(PhysicsControl control, Spatial spatial) {
            this.control = control;
            this.spatial = spatial;
        }
    }

    private static final class Operation {
        final AtomicBoolean completed = new AtomicBoolean();
        volatile Future<?> future;
    }

    private static final class TerrainBody {
        final TerrainQuad spatial;
        final PhysicsRigidBody body;

        TerrainBody(TerrainQuad spatial, PhysicsRigidBody body) {
            this.spatial = spatial;
            this.body = body;
        }
    }
}
