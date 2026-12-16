package io.nomount.appmask;

import android.util.Log;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which packages answer to a uid.
 *
 * <p>Asking the package manager from inside a package manager hook would be a
 * deadlock waiting for a bad day, so this reads {@code packages.list}, the same
 * table the platform keeps, and only trusts a refresh that parsed cleanly. A
 * failed read keeps the previous map: an empty map would silently stop hiding
 * everything, which looks exactly like the feature working.
 */
public final class Callers {
    private static final String TAG = "AppMask";
    private static final String FILE = "/data/system/packages.list";

    private static final Callers INSTANCE = new Callers();

    private final Map<Integer, Set<String>> byUid = new HashMap<>();
    private long stamp = -1L;

    private Callers() {
    }

    static Callers get() {
        return INSTANCE;
    }

    void load(boolean force) {
        File f = new File(FILE);
        long now = f.exists() ? f.lastModified() : 0L;
        if (!force && now == stamp) {
            return;
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            Log.e(TAG, "cannot read " + FILE, t);
            return;
        }
        Map<Integer, Set<String>> parsed = new HashMap<>();
        for (String line : lines) {
            // package uid debuggable path ...
            String[] parts = line.trim().split("\\s+");
            if (parts.length < 2) {
                continue;
            }
            try {
                int uid = Integer.parseInt(parts[1]);
                parsed.computeIfAbsent(uid, k -> new HashSet<>()).add(parts[0]);
            } catch (NumberFormatException ignored) {
                // A header or a truncated line; the rest of the table still counts.
            }
        }
        if (parsed.isEmpty()) {
            Log.w(TAG, "packages.list parsed empty; keeping the previous map");
            return;
        }
        synchronized (byUid) {
            byUid.clear();
            byUid.putAll(parsed);
            stamp = now;
        }
    }

    /**
     * @return the package names under {@code uid}; empty for the system, root
     *         and shell, which are never filtered.
     */
    Set<String> packages(int uid) {
        if (uid < 10000) {
            return Collections.emptySet();
        }
        load(false);
        synchronized (byUid) {
            Set<String> names = byUid.get(uid);
            return names == null ? Collections.emptySet() : names;
        }
    }
}
