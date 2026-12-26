package com.jme3.cinematic;

import java.io.IOException;
import java.io.StringReader;
import java.util.*;

/** Decoder for the SDK v1 properties embedded in an ordinary scene Node. */
final class MovieSequence {

    enum Kind {

        CAMERA,
        TRANSFORM,
        FLOAT,
        BOOLEAN,
        TRIGGER,
        CLIP,
        /** World-space waypoints and time keys with normalized distance. See {@link MoviePath}. */
        PATH
    }

    enum Interpolation {

        LINEAR, STEP
    }

    String source = "";

    int fps = 24;

    int frames = 240;

    final List<Track> tracks = new ArrayList<>();

    static final class Key {

        final int frame;

        final float[] values;

        final String text;

        Key(int frame, float[] values, String text) {
            this.frame = frame;
            this.values = values.clone();
            this.text = Objects.requireNonNull(text);
        }
    }

    static final class Track {

        String name;

        final Kind kind;

        final String target;

        final String parameter;

        /** Only present on a PATH track. Geometry is independent of the progress keys. */
        final MoviePath path;

        Interpolation interpolation = Interpolation.LINEAR;

        final NavigableMap<Integer, Key> keys = new TreeMap<>();

        Track(String name, Kind kind, String target, String parameter) {
            this.name = name;
            this.kind = Objects.requireNonNull(kind);
            this.path = kind == Kind.PATH ? new MoviePath() : null;
            this.target = Objects.requireNonNull(target);
            this.parameter = Objects.requireNonNull(parameter);
        }

    }

    void validate() {
        if (source.isBlank() || fps < 1 || fps > 240 || frames < 1 || frames > 10000000 || tracks.size() > 256) {
            throw new IllegalArgumentException("Choose a source scene, FPS 1..240 and a valid frame count.");
        }
        Set<String> bindings = new HashSet<>();
        for (Track track : tracks) {
            if (track.name == null || track.name.isBlank() || track.keys.size() > 100000) {
                throw new IllegalArgumentException("Invalid track name or too many keys");
            }
            if ((track.kind == Kind.FLOAT || track.kind == Kind.BOOLEAN || track.kind == Kind.TRIGGER)
                    && track.parameter.isBlank()) {
                throw new IllegalArgumentException("Choose an existing animation graph parameter");
            }
            if (track.path != null) {
                track.path.validate(track);
            }
            String binding;
            switch (track.kind) {
                case CAMERA:
                    binding = "CAMERA";
                    break;
                case TRANSFORM:
                case PATH:
                    binding = "POSITION:" + track.target;
                    break;
                default:
                    binding = track.kind + ":" + track.target + ":" + track.parameter;
            }
            if (!bindings.add(binding)) {
                throw new IllegalArgumentException("Duplicate binding: " + binding);
            }
            for (Key key : track.keys.values()) {
                int count = track.kind == Kind.CAMERA ? 11 : track.kind == Kind.TRANSFORM ? 10 : track.kind == Kind.CLIP ? 2 : 1;
                if (key.frame < 0 || key.frame >= frames || key.values.length != count) {
                    throw new IllegalArgumentException("Invalid key frame or value count: " + track.name);
                }
                for (float value : key.values) {
                    if (!Float.isFinite(value)) {
                        throw new IllegalArgumentException("Non-finite key: " + track.name);
                    }
                }
                if (track.path != null) {
                    MoviePath.validateKey(key);
                }
                if ((track.kind == Kind.CAMERA || track.kind == Kind.TRANSFORM) && key.values[3] * key.values[3] + key.values[4] * key.values[4] + key.values[5] * key.values[5] + key.values[6] * key.values[6] < 0.000001f) {
                    throw new IllegalArgumentException("Quaternion must be nonzero");
                }
                if (track.kind == Kind.CAMERA && (key.values[10] <= 0 || key.values[10] >= 179)) {
                    throw new IllegalArgumentException("Camera FOV must be between 0 and 179");
                }
                if (track.kind == Kind.CAMERA && (key.values[7] <= 0 || key.values[8] <= key.values[7])) {
                    throw new IllegalArgumentException("Camera clipping requires 0 < near < far");
                }
                if (track.kind == Kind.CLIP && (key.text.isBlank() || key.values[0] < 0 || key.values[1] < 0)) {
                    throw new IllegalArgumentException("Clip requires a name, nonnegative offset and speed");
                }
                if (track.kind == Kind.BOOLEAN && key.values[0] != 0 && key.values[0] != 1) {
                    throw new IllegalArgumentException("Boolean value must be 0 or 1");
                }
            }
        }
        for (Track track : tracks) {
            if (track.kind == Kind.CLIP && tracks.stream().anyMatch(other -> other.target.equals(track.target) && (other.kind == Kind.FLOAT || other.kind == Kind.BOOLEAN || other.kind == Kind.TRIGGER))) {
                throw new IllegalArgumentException("Use either a clip track or graph parameter tracks on the same Composer");
            }
        }
    }

    static MovieSequence decode(String text) throws IOException {
        Properties properties = new Properties();
        try {
            properties.load(new StringReader(text));
            if (!"1".equals(properties.getProperty("version"))) {
                throw new IllegalArgumentException("Unsupported movie sequence version");
            }
            MovieSequence result = new MovieSequence();
            result.source = properties.getProperty("source", "");
            result.fps = Integer.parseInt(properties.getProperty("fps"));
            result.frames = Integer.parseInt(properties.getProperty("frames"));
            int count = count(properties, "tracks", 256);
            for (int i = 0; i < count; i++) {
                String prefix = "track." + i + ".";
                Track track = new Track(properties.getProperty(prefix + "name"), Kind.valueOf(properties.getProperty(prefix + "kind")), properties.getProperty(prefix + "target"), properties.getProperty(prefix + "parameter"));
                track.interpolation = Interpolation.valueOf(properties.getProperty(prefix + "interpolation"));
                if (track.path != null) {
                    track.path.read(properties, prefix + "path.");
                }
                int keys = count(properties, prefix + "keys", 100000);
                for (int j = 0; j < keys; j++) {
                    String field = prefix + "key." + j + ".";
                    String[] values = properties.getProperty(field + "values").split(",");
                    float[] parsed = new float[values.length];
                    for (int k = 0; k < values.length; k++) {
                        parsed[k] = Float.parseFloat(values[k]);
                    }
                    Key key = new Key(Integer.parseInt(properties.getProperty(field + "frame")), parsed, properties.getProperty(field + "text"));
                    if (track.keys.put(key.frame, key) != null) {
                        throw new IllegalArgumentException("Duplicate key frame");
                    }
                }
                result.tracks.add(track);
            }
            result.validate();
            return result;
        } catch (RuntimeException error) {
            throw new IOException("Invalid movie sequence: " + error.getMessage(), error);
        }
    }

    private static int count(Properties properties, String key, int maximum) {
        int value = Integer.parseInt(properties.getProperty(key));
        if (value < 0 || value > maximum) {
            throw new IllegalArgumentException("Invalid count " + key);
        }
        return value;
    }

}
