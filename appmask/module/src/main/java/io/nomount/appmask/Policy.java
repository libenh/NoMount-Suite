package io.nomount.appmask;

import android.util.Log;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The hidden-app policy, mirrored by the module from
 * {@code /data/adb/nomount/appmask/} to a root-owned file that only the system
 * user can read. Apps never get to read the list they are being filtered by:
 * that would hand a detector the answer it is looking for.
 *
 * <p>Format, one directive per line, {@code #} starts a comment:
 * <pre>
 *   hide    com.example.secret      # never visible to scoped callers
 *   hide    com.bank.*              # a trailing * is a prefix match
 *   scope   com.example.detector    # only these callers are filtered
 *   exclude com.example.trusted     # these callers see everything
 * </pre>
 *
 * <p>An empty {@code scope} means every caller is filtered, which is what the
 * suite ships. Entries are only ever added by the module itself, so a malformed
 * line is a bug that must be visible, not silently skipped.
 */
public final class Policy {
    private static final String TAG = "AppMask";
    private static final String DIR = "/data/system/nomount_appmask";
    private static final String FILE = DIR + "/policy";

    /**
     * Packages that must keep a complete package list whatever the policy says:
     * the system user answers the queries, the launcher draws the app list, and
     * Settings has to be able to uninstall what the operator hid.
     */
    private static final String[] BUILT_IN_EXCLUDES = {
            "android",
            "com.android.systemui",
            "com.android.settings",
            "com.android.launcher",
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
    };

    private final Set<String> hide = new HashSet<>();
    private final Set<String> scope = new HashSet<>();
    private final Set<String> exclude = new HashSet<>();

    private long stamp;
    private static final Policy INSTANCE = new Policy();

    private Policy() {
    }

    static Policy get() {
        return INSTANCE;
    }

    /**
     * Reloads when the mirrored file changed. Called from the entry point and
     * lazily from the hooks, so a list edited through the WebUI takes effect
     * without a reboot.
     */
    void load(boolean force) {
        File f = new File(FILE);
        long now = f.exists() ? f.lastModified() : 0L;
        if (!force && now == stamp) {
            return;
        }
        stamp = now;
        hide.clear();
        scope.clear();
        exclude.clear();
        if (now == 0L) {
            return;
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            Log.e(TAG, "cannot read " + FILE, t);
            return;
        }
        for (String raw : lines) {
            String line = raw;
            int hash = line.indexOf('#');
            if (hash >= 0) {
                line = line.substring(0, hash);
            }
            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }
            int space = line.indexOf(' ');
            if (space < 0) {
                Log.w(TAG, "ignoring malformed policy line: " + raw);
                continue;
            }
            String directive = line.substring(0, space);
            String value = line.substring(space + 1).trim();
            if (value.isEmpty()) {
                continue;
            }
            switch (directive) {
                case "hide" -> hide.add(value);
                case "scope" -> scope.add(value);
                case "exclude" -> exclude.add(value);
                default -> Log.w(TAG, "ignoring unknown directive: " + directive);
            }
        }
    }

    boolean isEmpty() {
        return hide.isEmpty();
    }

    /**
     * Whether {@code target} has to be invisible to a caller.
     *
     * @param callers every package installed under the calling uid; an app may
     *                share a uid with its own plugins.
     */
    boolean hides(Set<String> callers, String target) {
        if (target == null || hide.isEmpty()) {
            return false;
        }
        boolean listed = matches(hide, target);
        if (!listed) {
            return false;
        }
        for (String caller : callers) {
            if (caller.equals(target)) {
                // An app is never hidden from itself; doing so breaks its own
                // startup, which is the one failure mode a user cannot debug.
                return false;
            }
            if (isBuiltInExcluded(caller) || matches(exclude, caller)) {
                return false;
            }
        }
        if (scope.isEmpty()) {
            return true;
        }
        for (String caller : callers) {
            if (matches(scope, caller)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBuiltInExcluded(String pkg) {
        for (String p : BUILT_IN_EXCLUDES) {
            if (p.equals(pkg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matches(Set<String> entries, String pkg) {
        if (entries.contains(pkg)) {
            return true;
        }
        for (String e : entries) {
            if (e.endsWith("*") && pkg.startsWith(e.substring(0, e.length() - 1))) {
                return true;
            }
        }
        return false;
    }

    Set<String> hiddenPackages() {
        return Collections.unmodifiableSet(hide);
    }
}
