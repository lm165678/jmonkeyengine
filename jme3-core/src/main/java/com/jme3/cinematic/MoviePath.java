package com.jme3.cinematic;

import com.jme3.math.Vector3f;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Properties;

/** Route data and progress keys read from a movie document. */
final class MoviePath {
    static final String CAMERA = "@camera";
    static final int MAX_POINTS = 4096;

    enum Curve {
        LINEAR, CATMULL_ROM, BEZIER
    }

    enum Facing {
        KEEP, TANGENT, LOOK_AT
    }

    enum Ease {
        LINEAR, EASE_IN, EASE_OUT, SMOOTH
    }

    /** Bézier handles are offsets from the anchor. Null requests an automatic handle. */
    static final class Point {
        final Vector3f position;
        final Vector3f incoming;
        final Vector3f outgoing;

        Point(Vector3f position, Vector3f incoming, Vector3f outgoing) {
            this.position = Objects.requireNonNull(position);
            this.incoming = incoming;
            this.outgoing = outgoing;
        }
    }

    final List<Point> points = new ArrayList<>();
    Curve curve = Curve.CATMULL_ROM;
    Facing facing = Facing.TANGENT;
    /** Empty means free 3D movement. With a terrain, Y is replaced by surface height plus clearance. */
    String terrain = "";
    float clearance;
    /** Scene target and vertical aim offset for camera LOOK_AT. */
    String lookAt = "";
    float lookHeight;
    /** Local heading correction in degrees for models authored facing away from +Z. */
    float yaw;

    void validate(MovieSequence.Track track) {
        if (points.size() > MAX_POINTS || curve == null || facing == null
                || !Float.isFinite(clearance) || !Float.isFinite(lookHeight) || !Float.isFinite(yaw)) {
            throw new IllegalArgumentException("Invalid path options or more than " + MAX_POINTS + " points");
        }
        boolean camera = CAMERA.equals(track.target);
        if ((!camera && !scenePath(track.target)) || !track.parameter.isEmpty()
                || (facing == Facing.LOOK_AT && (!camera || !scenePath(lookAt)))) {
            throw new IllegalArgumentException("Select a path target and a valid camera look-at node");
        }
        if (!terrain.isEmpty() && (!scenePath(terrain) || terrain.equals(track.target)
                || terrain.startsWith(track.target + "/"))) {
            throw new IllegalArgumentException("Choose terrain outside the moving object's hierarchy");
        }
        for (Point p : points) {
            if (!Vector3f.isValidVector(p.position) || (p.incoming != null && !Vector3f.isValidVector(p.incoming))
                    || (p.outgoing != null && !Vector3f.isValidVector(p.outgoing))) {
                throw new IllegalArgumentException("Path coordinates must be finite");
            }
        }
    }

    private static boolean scenePath(String path) {
        return path.equals(".") || path.startsWith("./");
    }

    static void validateKey(MovieSequence.Key key) {
        if (key.values[0] < 0 || key.values[0] > 1) {
            throw new IllegalArgumentException("Path progress must be between 0 and 100%");
        }
        easing(key);
    }

    static Ease easing(MovieSequence.Key key) {
        return key.text.isEmpty() ? Ease.LINEAR : Ease.valueOf(key.text);
    }

    static float progress(MovieSequence.Track track, int frame) {
        var entry = track.keys.floorEntry(frame);
        if (entry == null) {
            return 0;
        }
        var key = entry.getValue();
        var next = track.keys.higherEntry(frame);
        if (next == null || track.interpolation == MovieSequence.Interpolation.STEP) {
            return key.values[0];
        }
        float u = (float) (frame - key.frame) / (next.getKey() - key.frame);
        float weight;
        switch (easing(key)) {
            case EASE_IN:
                weight = u * u;
                break;
            case EASE_OUT:
                weight = u * (2 - u);
                break;
            case SMOOTH:
                weight = u * u * (3 - 2 * u);
                break;
            default:
                weight = u;
        }
        return key.values[0] + weight * (next.getValue().values[0] - key.values[0]);
    }

    void read(Properties props, String prefix) {
        curve = Curve.valueOf(props.getProperty(prefix + "curve"));
        facing = Facing.valueOf(props.getProperty(prefix + "facing"));
        terrain = props.getProperty(prefix + "terrain", "");
        clearance = Float.parseFloat(props.getProperty(prefix + "clearance", "0"));
        lookAt = props.getProperty(prefix + "lookAt", "");
        lookHeight = Float.parseFloat(props.getProperty(prefix + "lookHeight", "0"));
        yaw = Float.parseFloat(props.getProperty(prefix + "yaw", "0"));
        int count = Integer.parseInt(props.getProperty(prefix + "count"));
        if (count < 0 || count > MAX_POINTS) {
            throw new IllegalArgumentException("Invalid path point count");
        }
        for (int i = 0; i < count; i++) {
            String[] fields = props.getProperty(prefix + i).split("[|]", -1);
            if (fields.length != 3) {
                throw new IllegalArgumentException("Invalid path anchor");
            }
            points.add(new Point(parse(fields[0]), parse(fields[1]), parse(fields[2])));
        }
    }

    private static Vector3f parse(String text) {
        if (text.isEmpty()) {
            return null;
        }
        String[] xyz = text.split(",", -1);
        if (xyz.length != 3) {
            throw new IllegalArgumentException("Invalid vector");
        }
        return new Vector3f(Float.parseFloat(xyz[0]), Float.parseFloat(xyz[1]), Float.parseFloat(xyz[2]));
    }
}
