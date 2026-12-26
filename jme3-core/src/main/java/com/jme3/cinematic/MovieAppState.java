package com.jme3.cinematic;

import com.jme3.app.state.AppStateManager;
import com.jme3.asset.AssetManager;
import com.jme3.renderer.Camera;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * A native Cinematic that samples an SDK movie on an existing game scene.
 * The game owns its scene, camera, input and physics. Bind the original scene
 * root (the one saved in the SDK), even if it is a child of the game root.
 * The movie document only references that asset. No second scene is loaded.
 * <pre>{@code
 * // 第一步：在应用更新线程加载已保存的场景。已有场景可直接复用。
 * Spatial jungle = assetManager.loadModel("Scenes/JungleFoliage.j3o");
 * rootNode.attachChild(jungle);
 * // 第二步：加载独立的电影文档。场景节点的顺序和名称需与编辑时一致。
 * MovieAppState shot = MovieAppState.load(assetManager, "Movies/JungleRun.j3o", jungle, cam);
 * // 第三步：注册会与轨道争夺控制权的对象。只暂停指定对象，保留之前的开关值。
 * shot.suspend(flyCam::isEnabled, flyCam::setEnabled);
 * // 如果使用 CharacterControl，也可调用 shot.suspend(character::isEnabled, character::setEnabled)。
 * stateManager.attach(shot);
 * shot.play();
 * // 第四步：自然结束自动恢复。跳过时调用 shot.stop()，不再复用时调用 stateManager.detach(shot)。
 * }</pre>
 * Playback defaults to one play at the authored FPS. Like any Cinematic it
 * supports listeners, additional events, pause, resume and time in seconds.
 * Pause holds the pose. On completion, stop, failure or detach, the bound
 * transforms, animation state, camera and suspended controls return to their
 * pre-play values. Use a stop listener to apply a permanent gameplay change.
 * Unbound game systems continue updating. Keep the scene hierarchy stable
 * during a shot. All operations belong on the application update thread.
 * Store the original movie J3O, not a running instance of this state.
 */
public final class MovieAppState extends Cinematic {
    private static final String DATA = "jme.movie.sequence.v1";
    private final MovieSequence sequence;
    private final Spatial source;
    private final Camera camera;
    private final List<Runnable> suspend = new ArrayList<>();
    private final Deque<Runnable> resume = new ArrayDeque<>();
    private MoviePlayback playback;
    private boolean seeking;

    private MovieAppState(MovieSequence sequence, Spatial source, Camera camera) {
        super(source instanceof Node ? (Node) source : null, (float) sequence.frames / sequence.fps);
        this.sequence = sequence;
        this.source = Objects.requireNonNull(source, "source");
        this.camera = Objects.requireNonNull(camera, "camera");
    }

    /**
     * Read a movie saved with Cinematics. This does not change the game until play.
     * @param assets game asset manager
     * @param path movie document asset key, distinct from the source scene
     * @param source live root matching the movie's source
     * @param camera game camera
     * @return a stopped cinematic
     * @throws IllegalArgumentException for an ordinary scene or invalid sequence
     */
    public static MovieAppState load(AssetManager assets, String path, Spatial source, Camera camera) {
        Spatial document = assets.loadModel(path);
        String text = document.getUserData(DATA);
        if (text == null) {
            throw new IllegalArgumentException("Expected a Cinematics movie document: " + path);
        }
        return fromSequence(text, source, camera);
    }

    /**
     * Decode an in-memory SDK movie snapshot. Use {@link #load} for game assets.
     * @param text encoded v1 document
     * @param source source scene root
     * @param camera camera for the sequence
     * @return a stopped cinematic
     */
    public static MovieAppState fromSequence(String text, Spatial source, Camera camera) {
        try {
            return new MovieAppState(MovieSequence.decode(text), source, camera);
        } catch (IOException error) {
            throw new IllegalArgumentException("Invalid Cinematics movie", error);
        }
    }

    /** @return source scene asset key stored in the movie */
    public String getSourceAsset() {
        return sequence.source;
    }

    /**
     * Suspend a gameplay writer while this movie owns its targets. Register
     * before play. Enabled flags are sampled again on each play and restored
     * in reverse order. Use only setters that can be safely reversed.
     * @param enabled current enabled flag
     * @param setEnabled control or state setter
     */
    public void suspend(BooleanSupplier enabled, Consumer<Boolean> setEnabled) {
        if (playback != null) {
            throw new IllegalStateException("Register controls before playing");
        }
        Objects.requireNonNull(enabled);
        Objects.requireNonNull(setEnabled);
        suspend.add(() -> {
            if (enabled.getAsBoolean()) {
                resume.push(() -> setEnabled.accept(true));
                setEnabled.accept(false);
            }
        });
    }

    @Override
    public void onPlay() {
        super.onPlay();
        sample(frameAt(time), () -> false);
    }

    @Override
    public void onUpdate(float tpf) {
        try {
            super.onUpdate(tpf);
            if (playState == PlayState.Playing) {
                sample(frameAt(time), () -> false);
            }
        } catch (RuntimeException error) {
            stop();
            throw error;
        }
    }

    private int frameAt(float seconds) {
        return Math.min(sequence.frames - 1, Math.max(0, (int) (seconds * sequence.fps + 0.0001f)));
    }

    @Override
    public void setTime(float seconds) {
        if (!Float.isFinite(seconds) || seconds < 0 || seconds > initialDuration) {
            throw new IllegalArgumentException("Time outside movie");
        }
        // Cinematic.setTime temporarily calls onStop to rewind its event list.
        seeking = true;
        try {
            super.setTime(seconds);
            sample(frameAt(seconds), () -> false);
        } catch (RuntimeException error) {
            seeking = false;
            stop();
            throw error;
        } finally {
            seeking = false;
        }
    }

    /**
     * Fixed-frame sampling for an offline renderer without an AppStateManager.
     * Call on its update thread. Stop the movie before releasing the scene.
     * <pre>{@code
     * // 第一步：创建独立预览会话，按时间线帧编号采样。
     * MovieAppState preview = MovieAppState.fromSequence(text, scene, cam);
     * // 第二步：先采样，再进行正常的场景更新和绘制。释放场景前调用 stop。
     * preview.seekFrame(0, () -> false);
     * preview.stop();
     * }</pre>
     * @param frame zero-based frame
     * @param cancelled cancellation signal checked during graph replay
     */
    public void seekFrame(int frame, BooleanSupplier cancelled) {
        if (playState == PlayState.Playing || frame < 0 || frame >= sequence.frames) {
            throw new IllegalArgumentException("Seek a stopped or paused movie within its frame range");
        }
        sample(frame, cancelled);
        time = (float) frame / sequence.fps;
        playState = PlayState.Paused;
    }

    private void sample(int frame, BooleanSupplier cancelled) {
        try {
            if (playback == null) {
                playback = new MoviePlayback(sequence, source, camera);
                suspend.forEach(Runnable::run);
            }
            playback.seek(frame, cancelled);
        } catch (RuntimeException error) {
            release();
            throw error;
        }
    }

    @Override
    public void onStop() {
        try {
            super.onStop();
        } finally {
            if (!seeking) {
                release();
            }
        }
    }

    private void release() {
        MoviePlayback active = playback;
        playback = null;
        try {
            if (active != null) {
                active.close();
            }
        } finally {
            while (!resume.isEmpty()) {
                resume.pop().run();
            }
        }
    }

    @Override
    public void setEnabled(boolean enabled) {
        if (enabled) {
            play();
        } else if (playState != PlayState.Stopped) {
            stop();
        }
    }

    @Override
    public void stateDetached(AppStateManager manager) {
        if (playState != PlayState.Stopped || playback != null) {
            stop();
        }
    }

    @Override
    public void cleanup() {
        release();
        super.cleanup();
    }
}
