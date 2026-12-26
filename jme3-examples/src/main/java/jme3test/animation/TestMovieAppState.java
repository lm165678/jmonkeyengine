package jme3test.animation;

import com.jme3.app.FlyCamAppState;
import com.jme3.app.SimpleApplication;
import com.jme3.app.state.AppState;
import com.jme3.cinematic.MovieAppState;
import com.jme3.cinematic.PlayState;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import java.util.Arrays;

/**
 * Play an SDK-format movie in the live game, then return control to the player.
 * Launch jme3test.animation.TestMovieAppState with OpenGL 3.3 or Vulkan 1.0.
 * Space starts or skips, P pauses or resumes. The game camera is available
 * outside the shot. The small built-in document requires no external assets.
 * Run with --verify (optionally --vulkan) for a deterministic offscreen check.
 * <pre>{@code
 * // 第一步：在 SDK 中保存源场景，再把电影序列另存为 Movies/Run.j3o。
 * // 第二步：在 simpleInitApp 中复用游戏里的场景根节点，保持原有层级。
 * MovieAppState shot = MovieAppState.load(assetManager, "Movies/Run.j3o", gameScene, cam);
 * // 第三步：暂停会修改摄像机或角色的控制器，已有的禁用状态会保留。
 * shot.suspend(flyCam::isEnabled, flyCam::setEnabled);
 * stateManager.attach(shot);
 * shot.play();
 * // 第四步：剧情结束自动交还控制。跳过时调用 shot.stop()，卸载时调用 stateManager.detach(shot)。
 * }</pre>
 * Verification command from a jme3-examples runtime classpath:
 * java -cp "$CP" jme3test.animation.TestMovieAppState --verify --vulkan
 */
public final class TestMovieAppState extends SimpleApplication implements ActionListener {
    private static final String MOVIE = "version=1\nsource=Scenes/Game.j3o\nfps=30\nframes=120\ntracks=2\n"
            + "track.0.name=Actor\ntrack.0.kind=PATH\ntrack.0.target=./0:Actor\ntrack.0.parameter=\n"
            + "track.0.interpolation=LINEAR\ntrack.0.path.curve=CATMULL_ROM\ntrack.0.path.facing=TANGENT\n"
            + "track.0.path.count=3\ntrack.0.path.0=-3,0,0||\ntrack.0.path.1=0,0,-2||\ntrack.0.path.2=3,0,0||\n"
            + "track.0.keys=2\ntrack.0.key.0.frame=0\ntrack.0.key.0.values=0\ntrack.0.key.0.text=SMOOTH\n"
            + "track.0.key.1.frame=119\ntrack.0.key.1.values=1\ntrack.0.key.1.text=\n"
            + "track.1.name=Follow\ntrack.1.kind=PATH\ntrack.1.target=@camera\ntrack.1.parameter=\n"
            + "track.1.interpolation=LINEAR\ntrack.1.keys=0\ntrack.1.path.curve=LINEAR\n"
            + "track.1.path.count=1\ntrack.1.path.0=0,2,5||\ntrack.1.path.facing=LOOK_AT\n"
            + "track.1.path.lookAt=./0:Actor\n";

    private final Node scene = new Node("Game");
    private MovieAppState shot;
    private Geometry actor;
    private final boolean verify;
    private boolean controlled = true;
    private int frames;

    private TestMovieAppState(boolean verify) {
        super(verify ? new AppState[0] : new AppState[]{new FlyCamAppState()});
        this.verify = verify;
    }

    public static void main(String[] args) {
        TestMovieAppState app = new TestMovieAppState(Arrays.asList(args).contains("--verify"));
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(Arrays.asList(args).contains("--vulkan")
                ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL33);
        settings.setResolution(960, 540);
        settings.setAudioRenderer(null);
        settings.setUseInput(!app.verify);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(app.verify ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
    }

    @Override
    public void simpleInitApp() {
        rootNode.attachChild(scene);
        actor = box("Actor", .35f, .65f, .35f, ColorRGBA.Orange);
        box("Ground", 6, .1f, 5, ColorRGBA.DarkGray).setLocalTranslation(0, -.75f, 0);
        cam.setLocation(new Vector3f(0, 3, 10));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        shot = MovieAppState.fromSequence(MOVIE, scene, cam);
        stateManager.attach(shot);
        shot.suspend(() -> controlled, enabled -> controlled = enabled);
        if (verify) {
            shot.play();
        } else {
            shot.suspend(flyCam::isEnabled, flyCam::setEnabled);
            inputManager.addMapping("PlayOrSkip", new KeyTrigger(KeyInput.KEY_SPACE));
            inputManager.addMapping("Pause", new KeyTrigger(KeyInput.KEY_P));
            inputManager.addListener(this, "PlayOrSkip", "Pause");
        }
    }

    private Geometry box(String name, float x, float y, float z, ColorRGBA color) {
        Geometry geometry = new Geometry(name, new Box(x, y, z));
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", color);
        geometry.setMaterial(material);
        scene.attachChild(geometry);
        return geometry;
    }

    @Override
    public void onAction(String name, boolean pressed, float tpf) {
        if (!pressed) {
            return;
        }
        if ("PlayOrSkip".equals(name)) {
            if (shot.getPlayState() == PlayState.Stopped) {
                shot.play();
            } else {
                shot.stop();
            }
        } else if (shot.getPlayState() == PlayState.Playing) {
            shot.pause();
        } else if (shot.getPlayState() == PlayState.Paused) {
            shot.play();
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (!verify) {
            return;
        }
        if (++frames == 3) {
            shot.setTime(2);
            if (controlled || actor.getLocalTranslation().z > -1.9f || cam.getLocation().z != 5) {
                throw new AssertionError("Movie did not take control");
            }
            shot.stop();
            checkGame();
            shot.play();
            shot.setTime(3.95f);
        } else if (frames > 3 && shot.getPlayState() == PlayState.Stopped) {
            checkGame();
            stateManager.detach(shot);
            System.out.println("MOVIE_GAME_HANDOFF_PASS");
            stop();
        } else if (frames > 2000) {
            throw new AssertionError("Movie did not finish");
        }
    }

    private void checkGame() {
        if (!controlled || !actor.getLocalTranslation().equals(Vector3f.ZERO) || cam.getLocation().z != 10) {
            throw new AssertionError("Game pose was not restored");
        }
    }
}
