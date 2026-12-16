package io.nomount.appmask;

import android.util.Log;

import top.canyie.pine.Pine;
import top.canyie.pine.PineConfig;

/**
 * Entry point called by the ZygoteLoader runtime after the module has been
 * injected into a process. The module declares {@code android} as its only
 * target, so in practice this runs exactly once, inside system_server, before
 * the package manager starts answering queries.
 *
 * <p>Nothing here may throw: a failed install has to leave the device with a
 * completely stock package manager rather than a half-hooked one.
 */
public final class Main {
    static final String TAG = "AppMask";

    /**
     * Where the suite places Pine's native library: a path system_server can
     * read. The module's own /data/adb directory is not, and system_server has
     * no APK lib directory to load it from.
     */
    private static final String LIB_DIR = "/data/system/nomount_appmask/jni";

    private Main() {
    }

    @SuppressWarnings("unused")
    public static void main() {
        try {
            Log.i(TAG, "injected into pid " + android.os.Process.myPid());

            Policy.get().load(true);
            Callers.get().load(true);

            String lib = LIB_DIR + (android.os.Process.is64Bit()
                    ? "/arm64-v8a/libpine.so" : "/armeabi-v7a/libpine.so");
            PineConfig.libLoader = () -> System.load(lib);

            // Loads libpine.so and prepares the runtime hook engine. If this
            // throws, the rest of the suite still boots; only hiding is lost.
            Pine.ensureInitialized();

            int hooked = PmsHooks.install();
            Log.i(TAG, "installed " + hooked + " hook(s)");
        } catch (Throwable t) {
            // The framework is allowed to continue without us. A log line is the
            // whole error budget: the suite's WebUI reads the module log on boot.
            Log.e(TAG, "initialisation failed", t);
        }
    }
}
