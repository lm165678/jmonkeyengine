package com.jme3.scene.threadwarden;

import com.jme3.scene.Node;
import com.jme3.scene.Spatial;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Thread warden keeps track of mutations to the scene graph and ensures that they are only done on the main thread.
 * IF the parent node is marked as being reserved for the main thread (which basically means it's connected to the
 * root node)
 * <p>
 *     Only has an effect if asserts are on
 * </p>
 */
@SuppressWarnings("SameReturnValue")
public class SceneGraphThreadWarden {

    private static final Logger logger = Logger.getLogger(SceneGraphThreadWarden.class.getName());
    
    /**
     * If THREAD_WARDEN_ENABLED is true AND asserts are on the checks are made.
     * This parameter is here to allow asserts to run without thread warden checks (by setting this parameter to false)
     */
    public static boolean THREAD_WARDEN_ENABLED = !Boolean.getBoolean("nothreadwarden");

    public static boolean ASSERTS_ENABLED = false;

    static{
        //noinspection AssertWithSideEffects
        assert ASSERTS_ENABLED = true;
    }

    public static final Map<Spatial, Thread> spatialsThatAreMainThreadReserved = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Marks the given node as being reserved for the main thread.
     * Additionally, sets the current thread as the main thread (if it hasn't already been set)
     * @param rootNode the root node of the scene graph. This is used to determine if a spatial is a child of the root node.
     *                 (Can add multiple "root" nodes, e.g. gui nodes or overlay nodes)
     */
    public static boolean setup(Node rootNode){
        if(checksDisabled()){
            return true;
        }
        Thread thisThread = Thread.currentThread();
        Thread existingRestriction = spatialsThatAreMainThreadReserved.get(rootNode);
        if(existingRestriction != null && existingRestriction != thisThread ){
            throw new IllegalStateException("The node is already restricted to " + existingRestriction.getName() + " but now it's being restricted to " + Thread.currentThread().getName());
        }
        setTreeRestricted(rootNode, thisThread);
        return true; // return true so can be a "side effect" of an assert
    }

    /**
     * Transfers a quiescent reserved tree at an explicit application startup
     * ownership boundary. Only its current owner may transfer it. Stop all tree
     * access first, then safely publish it to the new owner; this method neither
     * synchronizes arbitrary scene mutations nor moves native rendering resources.
     * With checks disabled this is a no-op, matching {@link #setup(Node)}.
     *
     * <pre>{@code
     * // 第一步：当前所属线程完成初始化，并停止访问该场景树。
     * // 第二步：新线程尚未开始使用树时转交检查器所属关系。
     * SceneGraphThreadWarden.transferOwnership(rootNode, gameThread);
     * // 第三步：通过 Thread.start 或有序队列安全发布树。
     * gameThread.start();
     * // 第四步：之后场景修改归 gameThread；图形上下文仍归设备线程。
     * }</pre>
     * @param rootNode reserved tree whose mutations have stopped
     * @param nextOwner destination application thread, not null
     * @return true for use in assertions
     */
    public static boolean transferOwnership(Node rootNode, Thread nextOwner) {
        java.util.Objects.requireNonNull(rootNode, "rootNode");
        java.util.Objects.requireNonNull(nextOwner, "nextOwner");
        if (checksDisabled()) {
            return true;
        }
        Thread previous = Thread.currentThread();
        if (spatialsThatAreMainThreadReserved.get(rootNode) != previous) {
            throw new IllegalStateException("Only the reserved tree's current owner may transfer it");
        }
        validateTransfer(rootNode, previous);
        setTreeRestricted(rootNode, nextOwner);
        return true;
    }

    private static void validateTransfer(Spatial spatial, Thread previous) {
        Thread owner = spatialsThatAreMainThreadReserved.get(spatial);
        if (owner != null && owner != previous) {
            throw new IllegalStateException("A child belongs to a different application thread");
        }
        if (spatial instanceof Node) {
            for (Spatial child : ((Node) spatial).getChildren()) {
                validateTransfer(child, previous);
            }
        }
    }

    /**
     * Disables the thread warden checks (even when other asserts are on).
     * <p>
     * Alternatively can be disabled by adding the -Dnothreadwarden=true parameter
     * </p>
     */
    public static void disableChecks(){
        THREAD_WARDEN_ENABLED = false;
    }

    /**
     * Runs through the entire tree and sets the restriction state of all nodes below the given node
     * @param spatial the node (and children) to set the restriction state of
     */
    private static void setTreeRestricted(Spatial spatial, Thread threadRestriction){
        spatialsThatAreMainThreadReserved.put(spatial, threadRestriction);
        if(spatial instanceof Node){
            for(Spatial child : ((Node) spatial).getChildren()){
                setTreeRestricted(child, threadRestriction);
            }
        }
    }

    /**
     * Releases this tree from being only allowed to be mutated on the main thread
     * @param spatial the node (and children) to release the restriction state of.
     */
    private static void setTreeNotRestricted(Spatial spatial){
        spatialsThatAreMainThreadReserved.remove(spatial);
        if(spatial instanceof Node){
            for(Spatial child : ((Node) spatial).getChildren()){
                setTreeNotRestricted(child);
            }
        }
    }

    @SuppressWarnings("SameReturnValue")
    public static boolean updateRequirement(Spatial spatial, Node newParent){
        if(checksDisabled()){
            return true;
        }

        boolean shouldNowBeRestricted = newParent !=null && spatialsThatAreMainThreadReserved.containsKey(newParent);
        boolean wasPreviouslyRestricted = spatialsThatAreMainThreadReserved.containsKey(spatial);

        if(shouldNowBeRestricted || wasPreviouslyRestricted ){
            assertOnCorrectThread(spatial);
        }

        if(shouldNowBeRestricted == wasPreviouslyRestricted){
            return true;
        }
        if(shouldNowBeRestricted){
            setTreeRestricted(spatial, Thread.currentThread());
        }else{
            setTreeNotRestricted(spatial);
        }

        return true; // return true so can be a "side effect" of an assert
    }

    /**
     * This is a full reset over all options and all threads
     */
    public static boolean reset(){
        spatialsThatAreMainThreadReserved.clear();
        THREAD_WARDEN_ENABLED = !Boolean.getBoolean("nothreadwarden");
        return true; // return true so can be a "side effect" of an assert
    }

    private static boolean checksDisabled(){
       return !THREAD_WARDEN_ENABLED || !ASSERTS_ENABLED;
    }

    @SuppressWarnings("SameReturnValue")
    public static boolean assertOnCorrectThread(Spatial spatial){
        if(checksDisabled()){
            return true;
        }
        Thread restrictingThread = spatialsThatAreMainThreadReserved.get(spatial);
        if(restrictingThread!=null){
            if(Thread.currentThread() != restrictingThread){
                // log as well as throw an exception because we are running in a thread, if we are in an executor service the exception
                // might not make itself known until `get` is called on the future (and JME might crash before that happens).
                String message = "The spatial " + spatial + " was mutated on a thread other than the main thread, was mutated on " + Thread.currentThread().getName();
                IllegalThreadSceneGraphMutation ex = new IllegalThreadSceneGraphMutation(message);
                logger.log(Level.WARNING, message, ex);

                throw ex;
            }
        }
        return true; // return true so can be a "side effect" of an assert
    }

    public static String getTurnOnAssertsPrompt(){
        if(ASSERTS_ENABLED){
            return "";
        } else{
            return "To get more accurate debug consider turning on asserts. This will allow JME to do additional checks which *may* find the source of the problem. To do so, add -ea to the JVM arguments.";
        }
    }

}

