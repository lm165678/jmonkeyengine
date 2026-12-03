package com.jme3.terrain.geomipmap;

import com.jme3.math.Vector3f;
import com.jme3.scene.VertexBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reconciles duplicate vertices on root tile boundaries after ordinary normal updates. */
final class TerrainEdgeNormals {
    private TerrainEdgeNormals() {
    }

    static Prepared prepare(List<TerrainQuad> tiles) {
        if (tiles.isEmpty()) {
            return new Prepared(Collections.emptyList());
        }
        TerrainQuad first = tiles.get(0);
        double originX = first.getWorldTranslation().x;
        double originZ = first.getWorldTranslation().z;
        double spacingX = first.getWorldScale().x;
        double spacingZ = first.getWorldScale().z;
        Map<Point, Seam> seams = new HashMap<>();
        for (TerrainQuad tile : tiles) {
            int n = tile.getTerrainSize() - 1;
            double minX = tile.getWorldTranslation().x - n * spacingX * .5;
            double minZ = tile.getWorldTranslation().z - n * spacingZ * .5;
            tile.depthFirstTraversal(spatial -> {
                if (!(spatial instanceof TerrainPatch)) {
                    return;
                }
                TerrainPatch patch = (TerrainPatch) spatial;
                FloatBuffer positions = patch.getMesh().getFloatBuffer(VertexBuffer.Type.Position);
                int size = (int) Math.round(Math.sqrt(patch.getVertexCount()));
                double x0 = patch.getWorldTranslation().x + positions.get(0) * spacingX;
                double z0 = patch.getWorldTranslation().z + positions.get(2) * spacingZ;
                int tileX = (int) Math.round((x0 - minX) / spacingX);
                int tileZ = (int) Math.round((z0 - minZ) / spacingZ);
                if (tileX == 0 || tileX + size - 1 == n) {
                    int column = tileX == 0 ? 0 : size - 1;
                    for (int row = 0; row < size; row++) {
                        add(seams, patch, row * size + column, positions, originX, originZ, spacingX, spacingZ);
                    }
                }
                if (tileZ == 0 || tileZ + size - 1 == n) {
                    int row = tileZ == 0 ? 0 : size - 1;
                    for (int column = 0; column < size; column++) {
                        if ((tileX == 0 && column == 0) || (tileX + size - 1 == n && column == size - 1)) {
                            continue;
                        }
                        add(seams, patch, row * size + column, positions, originX, originZ, spacingX, spacingZ);
                    }
                }
            });
        }
        return new Prepared(new ArrayList<>(seams.values()));
    }

    static void stitch(List<TerrainQuad> tiles) {
        prepare(tiles).apply();
    }

    /** Derived boundary topology; rebuilt only after tile membership/transform changes. */
    static final class Prepared {
        private final List<Seam> seams;
        private final Set<VertexBuffer> changed = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Vector3f tangent = new Vector3f();
        private final Vector3f binormal = new Vector3f();

        Prepared(List<Seam> seams) {
            this.seams = seams;
        }

        void apply() {
            for (Seam seam : seams) {
                seam.normal.set(0, 0, 0);
                seam.tangent.set(0, 0, 0);
                seam.binormal.set(0, 0, 0);
                seam.minimumY = Float.POSITIVE_INFINITY;
                seam.maximumY = Float.NEGATIVE_INFINITY;
                for (Reference reference : seam.references) {
                    TerrainPatch patch = reference.patch;
                    int index = reference.index;
                    FloatBuffer positions = patch.getMesh().getFloatBuffer(VertexBuffer.Type.Position);
                    float y = patch.getWorldTranslation().y + positions.get(index * 3 + 1) * patch.getWorldScale().y;
                    seam.minimumY = Math.min(seam.minimumY, y);
                    seam.maximumY = Math.max(seam.maximumY, y);
                    addVector(patch, VertexBuffer.Type.Normal, index, seam.normal);
                    addVector(patch, VertexBuffer.Type.Tangent, index, seam.tangent);
                    addVector(patch, VertexBuffer.Type.Binormal, index, seam.binormal);
                }
            }
            for (Seam seam : seams) {
                if (seam.maximumY - seam.minimumY > .001f) {
                    throw new IllegalArgumentException("Streamed terrain boundary heights do not match");
                }
            }
            changed.clear();
            for (Seam seam : seams) {
                if (seam.references.size() < 2) {
                    continue;
                }
                Vector3f normal = seam.normal.normalizeLocal();
                float projection = seam.tangent.dot(normal);
                tangent.set(seam.tangent).subtractLocal(normal.x * projection, normal.y * projection, normal.z * projection).normalizeLocal();
                normal.cross(tangent, binormal).normalizeLocal();
                if (binormal.dot(seam.binormal) < 0) {
                    binormal.negateLocal();
                }
                for (Reference reference : seam.references) {
                    put(reference.patch, VertexBuffer.Type.Normal, reference.index, normal, changed);
                    put(reference.patch, VertexBuffer.Type.Tangent, reference.index, tangent, changed);
                    put(reference.patch, VertexBuffer.Type.Binormal, reference.index, binormal, changed);
                }
            }
            for (VertexBuffer buffer : changed) {
                buffer.setUpdateNeeded();
            }
        }
    }

    private static void add(Map<Point, Seam> seams, TerrainPatch patch, int index, FloatBuffer positions,
            double originX, double originZ, double spacingX, double spacingZ) {
        double x = patch.getWorldTranslation().x + positions.get(index * 3) * spacingX;
        double z = patch.getWorldTranslation().z + positions.get(index * 3 + 2) * spacingZ;
        Point point = new Point(Math.round((x - originX) / spacingX), Math.round((z - originZ) / spacingZ));
        Seam seam = seams.computeIfAbsent(point, unused -> new Seam());
        seam.references.add(new Reference(patch, index));
    }

    private static void addVector(TerrainPatch patch, VertexBuffer.Type type, int index, Vector3f sum) {
        VertexBuffer buffer = patch.getMesh().getBuffer(type);
        if (buffer != null) {
            FloatBuffer values = (FloatBuffer) buffer.getData();
            int offset = index * buffer.getNumComponents();
            sum.addLocal(values.get(offset), values.get(offset + 1), values.get(offset + 2));
        }
    }

    private static void put(TerrainPatch patch, VertexBuffer.Type type, int index, Vector3f value, Set<VertexBuffer> changed) {
        VertexBuffer buffer = patch.getMesh().getBuffer(type);
        if (buffer != null) {
            FloatBuffer values = (FloatBuffer) buffer.getData();
            int offset = index * buffer.getNumComponents();
            values.put(offset, value.x);
            values.put(offset + 1, value.y);
            values.put(offset + 2, value.z);
            changed.add(buffer);
        }
    }

    private static final class Seam {
        final List<Reference> references = new ArrayList<>();
        final Vector3f normal = new Vector3f();
        final Vector3f tangent = new Vector3f();
        final Vector3f binormal = new Vector3f();
        float minimumY = Float.POSITIVE_INFINITY;
        float maximumY = Float.NEGATIVE_INFINITY;
    }

    private static final class Reference {
        final TerrainPatch patch;
        final int index;

        Reference(TerrainPatch patch, int index) {
            this.patch = patch;
            this.index = index;
        }
    }

    private static final class Point {
        final long x;
        final long z;

        Point(long x, long z) {
            this.x = x;
            this.z = z;
        }

        @Override
        public int hashCode() {
            return Long.hashCode(x) * 31 + Long.hashCode(z);
        }

        @Override
        public boolean equals(Object value) {
            return value instanceof Point && ((Point) value).x == x && ((Point) value).z == z;
        }
    }
}
