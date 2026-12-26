package com.jme3.cinematic;

import com.jme3.anim.*;
import com.jme3.anim.graph.*;
import com.jme3.anim.util.HasLocalTransform;
import com.jme3.math.*;
import com.jme3.renderer.Camera;
import com.jme3.scene.*;
import java.util.*;

/**
 * A play interval owns only its bound channels. Never clone or walk the entire game world.
 */
final class MoviePlayback implements AutoCloseable {

    private final MovieSequence sequence;

    private final Camera camera;

    private final Camera cameraRest;

    private final Map<HasLocalTransform, Transform> rest = new IdentityHashMap<>();

    private final Map<Geometry, float[]> morphs = new IdentityHashMap<>();

    private final Map<String, Spatial> targets = new LinkedHashMap<>();

    private final Map<AnimComposer, AnimationGraphPlayer> players = new IdentityHashMap<>();

    private final Map<MovieSequence.Track, PathSampler> paths = new LinkedHashMap<>();

    private final Map<AnimComposer, Boolean> enabled = new IdentityHashMap<>();
    private final Map<AnimComposer, AnimationGraph> graphs = new IdentityHashMap<>();
    private final Set<SkinningControl> skins = Collections.newSetFromMap(new IdentityHashMap<>());

    private int current = -1;

    MoviePlayback(MovieSequence sequence, Spatial scene, Camera camera) {
        this.sequence = sequence;
        this.camera = camera;
        boolean usesCamera = false;
        for (MovieSequence.Track track : sequence.tracks) {
            if (track.kind == MovieSequence.Kind.CAMERA
                    || (track.path != null && MoviePath.CAMERA.equals(track.target))) {
                usesCamera = true;
            } else {
                targets.computeIfAbsent(track.target, key -> resolve(scene, key));
            }
            if (track.path != null && track.path.facing == MoviePath.Facing.LOOK_AT) {
                targets.computeIfAbsent(track.path.lookAt, key -> resolve(scene, key));
            }
        }
        cameraRest = usesCamera ? Objects.requireNonNull(camera, "Camera track needs a camera").clone() : null;
        // Parent routes precede their children. A tracking camera always sees this frame's pose.
        sequence.tracks.stream().filter(track -> track.path != null)
                .sorted(Comparator.comparingInt((MovieSequence.Track track) ->
                        track.target.equals(MoviePath.CAMERA) ? Integer.MAX_VALUE : track.target.length()))
                .forEach(track -> {
                    paths.put(track, new PathSampler(track.path, scene));
                });
        for (MovieSequence.Track track : sequence.tracks) {
            if (track.kind != MovieSequence.Kind.CAMERA && !MoviePath.CAMERA.equals(track.target)) {
                Spatial target = target(track.target);
                rest.putIfAbsent(target, target.getLocalTransform().clone());
                if (track.kind != MovieSequence.Kind.TRANSFORM && track.path == null) {
                    AnimComposer composer = target.getControl(AnimComposer.class);
                    if (composer == null) {
                        throw new IllegalArgumentException("Track target has no AnimComposer: " + track.target);
                    }
                    if (!enabled.containsKey(composer)) {
                        capture(target, composer);
                    }
                    if (track.kind == MovieSequence.Kind.CLIP) {
                        for (MovieSequence.Key key : track.keys.values()) {
                            if (!composer.hasAnimClip(key.text)) {
                                throw new IllegalArgumentException("Missing clip: " + key.text);
                            }
                        }
                    } else {
                        String definition = target.getUserData(AnimationGraph.USER_DATA);
                        if (definition == null) {
                            throw new IllegalArgumentException("Parameter tracks require a saved animation graph");
                        }
                        AnimationGraph graph = graphs.computeIfAbsent(composer, c -> AnimationGraph.decode(definition));
                        graph.validate(composer);
                        AnimationGraph.Type type = track.kind == MovieSequence.Kind.FLOAT ? AnimationGraph.Type.FLOAT : track.kind == MovieSequence.Kind.TRIGGER ? AnimationGraph.Type.TRIGGER : AnimationGraph.Type.BOOLEAN;
                        if (graph.parameters.stream().noneMatch(p -> p.name.equals(track.parameter) && p.type == type)) {
                            throw new IllegalArgumentException("Missing/wrong parameter type: " + track.parameter);
                        }
                    }
                }
            }
        }
        // Only take ownership after every track has passed validation.
        enabled.keySet().forEach(composer -> composer.setEnabled(false));
    }

    private void capture(Spatial owner, AnimComposer composer) {
        enabled.put(composer, composer.isEnabled());
        SkinningControl skin = owner.getControl(SkinningControl.class);
        if (skin != null) {
            skins.add(skin);
        }
        for (String clip : composer.getAnimClipsNames()) {
            for (AnimTrack<?> track : composer.getAnimClip(clip).getTracks()) {
                if (track instanceof TransformTrack) {
                    HasLocalTransform object = ((TransformTrack) track).getTarget();
                    rest.putIfAbsent(object, object.getLocalTransform().clone());
                } else if (track instanceof MorphTrack) {
                    Geometry geometry = ((MorphTrack) track).getTarget();
                    morphs.putIfAbsent(geometry, geometry.getMorphState().clone());
                }
            }
        }
    }

    private static String childPath(String parent, int index, String name) {
        return parent + "/" + index + ":" + (name == null ? "" : name.replace("%", "%25").replace("/", "%2F"));
    }

    static Spatial resolve(Spatial root, String path) {
        if (path.equals(".")) {
            return root;
        }
        if (!path.startsWith("./")) {
            throw new IllegalArgumentException("Invalid scene target " + path);
        }
        Spatial current = root;
        String built = ".";
        for (String part : path.substring(2).split("/")) {
            int colon = part.indexOf(':');
            if (colon < 1 || !(current instanceof Node)) {
                throw new IllegalArgumentException("Missing scene target " + path);
            }
            Node node = (Node) current;
            int index = Integer.parseInt(part.substring(0, colon));
            if (index < 0 || index >= node.getQuantity()) {
                throw new IllegalArgumentException("Scene hierarchy changed: " + path);
            }
            current = node.getChild(index);
            built = childPath(built, index, current.getName());
        }
        if (!built.equals(path)) {
            throw new IllegalArgumentException("Scene hierarchy changed: " + path);
        }
        return current;
    }

    private Spatial target(String path) {
        Spatial target = targets.get(path);
        if (target == null) {
            throw new IllegalArgumentException("Scene hierarchy changed; missing target " + path);
        }
        return target;
    }

    void seek(int frame, java.util.function.BooleanSupplier cancelled) {
        if (frame < 0 || frame >= sequence.frames) {
            throw new IllegalArgumentException("Frame outside sequence");
        }
        if (frame < current || current < 0) {
            reset();
        }
        if (frame == current) {
            return;
        }
        if (players.isEmpty()) {
            apply(frame);
            current = frame;
            return;
        }
        for (int next = current + 1; next <= frame; next++) {
            if ((next & 63) == 0 && cancelled.getAsBoolean()) {
                throw new java.util.concurrent.CancellationException("Movie seek cancelled");
            }
            apply(next);
            current = next;
        }
    }

    private void restore() {
        players.values().forEach(AnimationGraphPlayer::close);
        players.clear();
        rest.forEach(HasLocalTransform::setLocalTransform);
        morphs.forEach(Geometry::setMorphState);
        if (cameraRest != null) {
            int width = camera.getWidth();
            int height = camera.getHeight();
            camera.copyFrom(cameraRest);
            if (camera.getWidth() != width || camera.getHeight() != height) {
                camera.resize(width, height, true);
            }
        }
        skins.forEach(skin -> skin.getArmature().update());
    }

    private void reset() {
        if (current >= 0) {
            restore();
        }
        // A game may have its own live AnimationGraphPlayer. Never close that player.
        graphs.forEach((composer, graph) ->
                players.put(composer, AnimationGraphPlayer.forCinematic(graph, composer)));
        current = -1;
    }

    private void apply(int frame) {
        for (MovieSequence.Track track : sequence.tracks) {
            if (track.path != null) {
                continue;
            }
            Map.Entry<Integer, MovieSequence.Key> entry = track.keys.floorEntry(frame);
            if (entry == null) {
                continue;
            }
            MovieSequence.Key key = entry.getValue();
            Map.Entry<Integer, MovieSequence.Key> upper = track.keys.higherEntry(key.frame);
            float weight = upper == null || track.interpolation == MovieSequence.Interpolation.STEP || "CUT".equals(upper.getValue().text) ? 0 : (float) (frame - key.frame) / (upper.getKey() - key.frame);
            float[] value = key.values.clone();
            if (upper != null && weight > 0 && track.kind != MovieSequence.Kind.CLIP && track.kind != MovieSequence.Kind.BOOLEAN && track.kind != MovieSequence.Kind.TRIGGER) {
                for (int i = 0; i < value.length; i++) {
                    value[i] += (upper.getValue().values[i] - value[i]) * weight;
                }
                if (track.kind == MovieSequence.Kind.CAMERA || track.kind == MovieSequence.Kind.TRANSFORM) {
                    Quaternion a = rotation(key.values);
                    a.slerp(rotation(upper.getValue().values), weight);
                    value[3] = a.getX();
                    value[4] = a.getY();
                    value[5] = a.getZ();
                    value[6] = a.getW();
                }
            }
            switch (track.kind) {
                case CAMERA:
                    camera.setLocation(new Vector3f(value[0], value[1], value[2]));
                    camera.setRotation(rotation(value));
                    camera.setFrustumPerspective(value[10], (float) camera.getWidth() / camera.getHeight(), value[7], value[8]);
                    break;
                case TRANSFORM:
                    target(track.target).setLocalTransform(new Transform(new Vector3f(value[0], value[1], value[2]), rotation(value), new Vector3f(value[7], value[8], value[9])));
                    break;
                case FLOAT:
                    players.get(target(track.target).getControl(AnimComposer.class)).setFloat(track.parameter, value[0]);
                    break;
                case BOOLEAN:
                    players.get(target(track.target).getControl(AnimComposer.class)).setBoolean(track.parameter, value[0] != 0);
                    break;
                case TRIGGER:
                    if (frame == key.frame) {
                        players.get(target(track.target).getControl(AnimComposer.class)).trigger(track.parameter);
                    }
                    break;
                case CLIP:
                    AnimClip clip = target(track.target).getControl(AnimComposer.class).getAnimClip(key.text);
                    double time = key.values[0] + (double) (frame - key.frame) / sequence.fps * key.values[1];
                    time = Math.min(time, clip.getLength());
                    for (AnimTrack<?> animation : clip.getTracks()) {
                        if (animation instanceof TransformTrack) {
                            TransformTrack transform = (TransformTrack) animation;
                            Transform pose = transform.getTarget().getLocalTransform().clone();
                            transform.getDataAtTime(time, pose);
                            transform.getTarget().setLocalTransform(pose);
                        } else if (animation instanceof MorphTrack) {
                            MorphTrack morph = (MorphTrack) animation;
                            float[] pose = morph.getTarget().getMorphState().clone();
                            morph.getDataAtTime(time, pose);
                            morph.getTarget().setMorphState(pose);
                        }
                    }
                    break;
            }
        }
        for (AnimationGraphPlayer player : players.values()) {
            player.interpolate((double) frame / sequence.fps);
        }
        for (var route : paths.entrySet()) {
            applyPath(route.getKey(), route.getValue(), frame);
        }
        skins.forEach(skin -> skin.getArmature().update());
    }

    private void applyPath(MovieSequence.Track track, PathSampler sampler, int frame) {
        MoviePath path = track.path;
        if (path.points.isEmpty() || (!track.keys.isEmpty() && frame < track.keys.firstKey())) {
            return;
        }
        float progress = MoviePath.progress(track, frame);
        Vector3f position = sampler.position(progress);
        boolean shot = MoviePath.CAMERA.equals(track.target);
        Spatial actor = shot ? null : target(track.target);
        Node parent = shot ? null : actor.getParent();
        if (shot) {
            camera.setLocation(position);
        } else {
            actor.setLocalTranslation(parent == null ? position : parent.worldToLocal(position, null));
        }
        if (path.facing == MoviePath.Facing.KEEP) {
            return;
        }
        Vector3f direction = path.facing == MoviePath.Facing.LOOK_AT
                ? target(path.lookAt).getWorldTranslation().add(0, path.lookHeight, 0).subtractLocal(position)
                : sampler.tangent(progress);
        if (!shot && !path.terrain.isEmpty()) {
            direction.y = 0;
        }
        if (direction.lengthSquared() < 1e-10f) {
            // A stationary point or coincident aim must not depend on the previous seek.
            if (shot) {
                camera.setRotation(cameraRest.getRotation());
            } else {
                actor.setLocalRotation(rest.get(actor).getRotation());
            }
            return;
        }
        direction.normalizeLocal();
        Vector3f up = Math.abs(direction.y) > .9999f ? Vector3f.UNIT_Z : Vector3f.UNIT_Y;
        if (shot) {
            camera.lookAtDirection(direction, up);
        } else {
            Quaternion rotation = new Quaternion().lookAt(direction, up);
            if (path.yaw != 0) {
                rotation.multLocal(new Quaternion().fromAngleAxis(path.yaw * FastMath.DEG_TO_RAD, Vector3f.UNIT_Y));
            }
            actor.setLocalRotation(parent == null ? rotation : parent.getWorldRotation().inverse().multLocal(rotation));
        }
    }

    private static Quaternion rotation(float[] value) {
        return new Quaternion(value[3], value[4], value[5], value[6]).normalizeLocal();
    }

    @Override
    public void close() {
        try {
            restore();
        } finally {
            enabled.forEach(AnimComposer::setEnabled);
        }
    }
}
