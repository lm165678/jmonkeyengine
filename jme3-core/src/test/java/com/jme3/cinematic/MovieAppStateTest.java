package com.jme3.cinematic;

import com.jme3.anim.AnimClip;
import com.jme3.anim.AnimComposer;
import com.jme3.anim.AnimTrack;
import com.jme3.anim.TransformTrack;
import com.jme3.app.LegacyApplication;
import com.jme3.app.state.AppStateManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.collision.TerrainSurface;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.scene.Node;
import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class MovieAppStateTest {
    @Rule
    public final TemporaryFolder files = new TemporaryFolder();

    private static final String DOC = "version=1\nsource=Scenes/Game.j3o\nfps=4\nframes=4\n";
    private final Camera cam = new Camera(320, 180);
    private final Node scene = new Node("Game");
    private final Node actor = new Node("Actor");
    private final AppStateManager states = new AppStateManager(new LegacyApplication());

    public MovieAppStateTest() {
        scene.attachChild(actor);
        actor.setLocalTranslation(12, 3, 4);
        cam.setLocation(new Vector3f(5, 6, 7));
    }

    private static String track(int index, String kind, String target, String fields) {
        String prefix = "track." + index + ".";
        return prefix + "kind=" + kind + "\n" + prefix + "name=" + kind + "\n"
                + prefix + "target=" + target + "\n" + prefix + "parameter=\n"
                + prefix + "interpolation=LINEAR\n" + prefix + fields.replace("\n", "\n" + prefix) + "\n";
    }

    private static String motion() {
        return DOC + "tracks=2\n"
                + track(0, "TRANSFORM", "./0:Actor", "keys=2\nkey.0.frame=0\nkey.0.text=\n"
                        + "key.0.values=0,0,0,0,0,0,1,1,1,1\nkey.1.frame=3\nkey.1.text=\n"
                        + "key.1.values=3,0,0,0,0,0,1,1,1,1")
                + track(1, "CAMERA", ".", "keys=1\nkey.0.frame=0\nkey.0.text=\n"
                        + "key.0.values=1,2,3,0,0,0,1,0.1,100,0,45");
    }

    @Test
    public void loadSavedDocumentAndHandBackGameOnCompletion() throws Exception {
        Node doc = new Node("Movie Sequence");
        doc.setUserData("jme.movie.sequence.v1", motion());
        File file = files.newFile("shot.j3o");
        BinaryExporter.getInstance().save(doc, file);
        DesktopAssetManager assets = new DesktopAssetManager(true);
        assets.registerLocator(files.getRoot().getAbsolutePath(), FileLocator.class);
        MovieAppState shot = MovieAppState.load(assets, "shot.j3o", scene, cam);
        assertEquals("Scenes/Game.j3o", shot.getSourceAsset());
        AtomicBoolean movement = new AtomicBoolean(true);
        AtomicBoolean disabled = new AtomicBoolean(false);
        shot.suspend(movement::get, movement::set);
        shot.suspend(disabled::get, disabled::set);
        states.attach(shot);
        shot.play();
        assertFalse(movement.get());
        states.update(.5f);
        assertEquals(2, actor.getLocalTranslation().x, 1e-5f);
        assertEquals(new Vector3f(1, 2, 3), cam.getLocation());
        shot.pause();
        states.update(.5f);
        assertFalse(movement.get());
        shot.play();
        states.update(.5f);
        assertEquals(PlayState.Stopped, shot.getPlayState());
        assertTrue(movement.get());
        assertFalse(disabled.get());
        assertEquals(new Vector3f(12, 3, 4), actor.getLocalTranslation());
        assertEquals(new Vector3f(5, 6, 7), cam.getLocation());
    }

    @Test
    public void stopReplayDetachAndSeekRestoreEachEntryPose() {
        MovieAppState shot = MovieAppState.fromSequence(motion(), scene, cam);
        states.attach(shot);
        shot.play();
        states.update(.25f);
        shot.setTime(.75f);
        assertEquals(3, actor.getLocalTranslation().x, 0);
        shot.stop();
        assertEquals(12, actor.getLocalTranslation().x, 0);
        actor.setLocalTranslation(42, 0, 0);
        shot.play();
        states.update(.25f);
        assertEquals(1, actor.getLocalTranslation().x, 0);
        states.detach(shot);
        assertEquals(42, actor.getLocalTranslation().x, 0);
        assertEquals(new Vector3f(5, 6, 7), cam.getLocation());
    }

    @Test
    public void invalidBindingDoesNotTakeGameControl() {
        MovieAppState shot = MovieAppState.fromSequence(motion(), scene, cam);
        AtomicBoolean movement = new AtomicBoolean(true);
        shot.suspend(movement::get, movement::set);
        actor.setName("Changed");
        assertThrows(IllegalArgumentException.class, shot::play);
        assertTrue(movement.get());
        assertEquals(12, actor.getLocalTranslation().x, 0);
    }

    @Test
    public void clipRestoresTargetAndLeavesOtherComposersAlone() {
        AnimComposer composer = new AnimComposer();
        AnimComposer other = new AnimComposer();
        scene.addControl(other);
        actor.addControl(composer);
        Node bone = new Node("Hand");
        actor.attachChild(bone);
        AnimClip clip = new AnimClip("Wave");
        clip.setTracks(new AnimTrack<?>[]{new TransformTrack(bone, new float[]{0, 1},
                new Vector3f[]{new Vector3f(), new Vector3f(0, 4, 0)}, null, null)});
        composer.addAnimClip(clip);
        composer.setCurrentAction("Wave");
        composer.setTime(.3);
        String text = DOC + "tracks=1\n" + track(0, "CLIP", "./0:Actor",
                "keys=1\nkey.0.frame=0\nkey.0.text=Wave\nkey.0.values=0,1");
        MovieAppState shot = MovieAppState.fromSequence(text, scene, cam);
        shot.seekFrame(2, () -> false);
        assertFalse(composer.isEnabled());
        assertTrue(other.isEnabled());
        assertEquals(2, bone.getLocalTranslation().y, 1e-6f);
        shot.stop();
        assertEquals(0, bone.getLocalTranslation().y, 0);
        assertTrue(composer.isEnabled());
        assertEquals(.3, composer.getTime(), 1e-6);
    }

    private static class Ground extends Node implements TerrainSurface {
        Ground() {
            super("Ground");
        }

        @Override
        public float getHeight(Vector2f xz) {
            return xz.x < 3 ? xz.x : Float.NaN;
        }
    }

    @Test
    public void pathFailureRestoresTheCameraAndInput() {
        Ground ground = new Ground();
        ground.setLocalTranslation(0, 2, 0);
        scene.attachChild(ground);
        String text = DOC + "tracks=1\n" + track(0, "PATH", "./0:Actor",
                "keys=2\nkey.0.frame=0\nkey.0.text=\nkey.0.values=0\n"
                + "key.1.frame=3\nkey.1.text=\nkey.1.values=1\npath.curve=LINEAR\n"
                + "path.facing=TANGENT\npath.count=2\npath.0=0,0,0||\npath.1=3,0,0||\n"
                + "path.clearance=0.5\npath.terrain=./1:Ground");
        MovieAppState shot = MovieAppState.fromSequence(text, scene, cam);
        AtomicBoolean movement = new AtomicBoolean(true);
        shot.suspend(movement::get, movement::set);
        states.attach(shot);
        shot.play();
        states.update(.25f);
        assertEquals(3.5f, actor.getLocalTranslation().y, 1e-5f);
        assertThrows(IllegalArgumentException.class, () -> states.update(.5f));
        assertTrue(movement.get());
        assertEquals(PlayState.Stopped, shot.getPlayState());
        assertEquals(12, actor.getLocalTranslation().x, 0);
    }
}
