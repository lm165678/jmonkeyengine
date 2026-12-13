package jme3tools.rgi;

import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.system.JmeDesktopSystem;
import com.jme3.system.JmeSystem;
import com.jme3.system.NativeLibraryLoader;
import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;

/** Original-main diagnostic: select backend, preserve requested context type, never fake a window. */
public final class RgiOriginalMain {
    public static void main(String[] args) throws Exception {
        if (args.length < 2 || !(args[0].equals("opengl") || args[0].equals("vulkan"))) {
            throw new IllegalArgumentException("Expected backend and original main class");
        }
        boolean vulkan = args[0].equals("vulkan");
        String natives = System.getProperty("com.jme3.NativeLibraryExtractionFolder");
        if (natives != null) {
            NativeLibraryLoader.setCustomExtractionFolder(natives);
            NativeLibraryLoader.setExtractNativeLibraries(false);
            System.setProperty("org.lwjgl.librarypath", natives);
        }
        JmeSystem.setSystemDelegate(new JmeDesktopSystem() {
            @Override
            public boolean showSettingsDialog(AppSettings settings, boolean loadFromRegistry) {
                return true;
            }

            @Override
            public JmeContext newContext(AppSettings original, JmeContext.Type requested) {
                AppSettings selected = new AppSettings(false);
                selected.copyFrom(original);
                // This comparison selects desktop OpenGL explicitly; the engine default may be ANGLE.
                selected.setRenderer(AppSettings.LWJGL_OPENGL45);
                selected.setAudioRenderer(null);
                selected.setRgiBypass(true);
                if (vulkan) {
                    selected.setRenderer(AppSettings.VULKAN_10);
                }
                JmeContext context = super.newContext(selected, requested);
                System.out.println("ORIGINAL_MAIN_CONTEXT requested=" + requested + " actual=" + context.getType()
                        + " implementation=" + context.getClass().getName());
                if (vulkan && requested != context.getType()) {
                    throw new UnsupportedOperationException("Vulkan context type unavailable: requested="
                            + requested + " actual=" + context.getType());
                }
                return context;
            }
        });
        JmeSystem.setErrorMessageHandler(message -> System.err.println("ORIGINAL_MAIN_ERROR " + message));
        try {
            Class.forName(args[1]).getMethod("main", String[].class)
                    .invoke(null, (Object) Arrays.copyOfRange(args, 2, args.length));
            System.out.println("ORIGINAL_MAIN_RETURNED " + args[1]);
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw new IllegalStateException(cause);
        }
    }
}
