package io.nomount.appmask;

import android.content.pm.PackageManager;
import android.os.Binder;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import top.canyie.pine.Pine;
import top.canyie.pine.callback.MethodHook;

/**
 * Hooks the package manager methods that have to learn about the hidden apps.
 *
 * <p>Everything here runs in system_server with the caller on the binder stack,
 * so {@link Binder#getCallingUid()} is the app being answered.
 *
 * <p>Signatures differ between platform releases (flags are {@code int} on some
 * builds and {@code long} on others, and a method may be absent entirely). Every
 * candidate is tried independently and a miss is logged rather than fatal, so a
 * partial match still hides what it can.
 */
public final class PmsHooks {
    private static final String TAG = "AppMask";
    private static final String PMS = "com.android.server.pm.PackageManagerService";
    private static final String SLICE = "android.content.pm.ParceledListSlice";

    private PmsHooks() {
    }

    static int install() {
        Class<?> pms;
        try {
            pms = Class.forName(PMS);
        } catch (Throwable t) {
            Log.e(TAG, "package manager class not found", t);
            return 0;
        }

        int n = 0;
        n += hookList(pms, "getInstalledPackages", new Class<?>[]{int.class, int.class});
        n += hookList(pms, "getInstalledApplications", new Class<?>[]{int.class, int.class});
        n += hookSingle(pms, "getPackageInfo", new Class<?>[]{String.class, long.class, int.class});
        n += hookSingle(pms, "getPackageInfo", new Class<?>[]{String.class, int.class, int.class});
        n += hookSingle(pms, "getApplicationInfo",
                new Class<?>[]{String.class, long.class, int.class});
        n += hookSingle(pms, "getApplicationInfo",
                new Class<?>[]{String.class, int.class, int.class});
        n += hookUid(pms);
        return n;
    }

    /** Installed-list queries: filter the slice on the way out. */
    private static int hookList(Class<?> owner, String name, Class<?>[] params) {
        Method target = find(owner, name, params);
        if (target == null) {
            return 0;
        }
        try {
            Pine.hook(target, new MethodHook() {
                @Override
                public void afterCall(Pine.CallFrame frame) {
                    try {
                        if (frame.hasThrowable()) {
                            return;
                        }
                        Object result = frame.getResult();
                        if (result == null) {
                            return;
                        }
                        Object filtered = filterSlice(result);
                        if (filtered != result) {
                            frame.setResult(filtered);
                        }
                    } catch (Throwable t) {
                        Log.e(TAG, "filtering " + name + " failed", t);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            Log.e(TAG, "cannot hook " + name, t);
            return 0;
        }
    }

    /** Single-package lookups: answer as if the package were never installed. */
    private static int hookSingle(Class<?> owner, String name, Class<?>[] params) {
        Method target = find(owner, name, params);
        if (target == null) {
            return 0;
        }
        try {
            Pine.hook(target, new MethodHook() {
                @Override
                public void beforeCall(Pine.CallFrame frame) {
                    Object first = frame.args != null && frame.args.length > 0 ? frame.args[0] : null;
                    if (!(first instanceof String pkg) || !hiddenFromCaller(pkg)) {
                        return;
                    }
                    frame.setThrowable(new PackageManager.NameNotFoundException(pkg));
                }
            });
            return 1;
        } catch (Throwable t) {
            Log.e(TAG, "cannot hook " + name, t);
            return 0;
        }
    }

    /** Shared-uid resolution: drop the hidden names from the answer. */
    private static int hookUid(Class<?> owner) {
        Method target = find(owner, "getPackagesForUid", new Class<?>[]{int.class});
        if (target == null) {
            return 0;
        }
        try {
            Pine.hook(target, new MethodHook() {
                @Override
                public void afterCall(Pine.CallFrame frame) {
                    if (frame.hasThrowable()) {
                        return;
                    }
                    Object result = frame.getResult();
                    if (!(result instanceof String[] names)) {
                        return;
                    }
                    String[] kept = filterNames(names);
                    if (kept != names) {
                        frame.setResult(kept);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            Log.e(TAG, "cannot hook getPackagesForUid", t);
            return 0;
        }
    }

    private static Method find(Class<?> owner, String name, Class<?>[] params) {
        try {
            Method m = owner.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException e) {
            // A different platform release; not an error.
            Log.i(TAG, "absent " + name + describe(params));
            return null;
        }
    }

    private static String describe(Class<?>[] params) {
        StringBuilder b = new StringBuilder("(");
        for (int i = 0; i < params.length; i++) {
            if (i > 0) {
                b.append(',');
            }
            b.append(params[i].getSimpleName());
        }
        return b.append(')').toString();
    }

    // ------------------------------------------------------------ filtering

    /**
     * Re-checks both files by mtime. The WebUI writes the policy and runs the
     * mirror script, and this is what makes that take effect without a reboot:
     * one stat per package query, no read unless the file changed.
     */
    private static void refresh() {
        Policy.get().load(false);
        Callers.get().load(false);
    }

    private static Object filterSlice(Object slice) {
        refresh();
        Set<String> callers = Callers.get().packages(Binder.getCallingUid());
        if (callers.isEmpty() || Policy.get().isEmpty()) {
            return slice;
        }
        try {
            Object raw = slice.getClass().getMethod("getList").invoke(slice);
            if (!(raw instanceof List<?> list)) {
                return slice;
            }
            List<Object> kept = new ArrayList<>(list.size());
            boolean changed = false;
            for (Object item : list) {
                String name = packageNameOf(item);
                if (name != null && Policy.get().hides(callers, name)) {
                    changed = true;
                } else {
                    kept.add(item);
                }
            }
            if (!changed) {
                return slice;
            }
            Class<?> cls = Class.forName(SLICE);
            return cls.getConstructor(List.class).newInstance(kept);
        } catch (Throwable t) {
            Log.e(TAG, "list filter failed", t);
            return slice;
        }
    }

    private static String[] filterNames(String[] names) {
        refresh();
        Set<String> callers = Callers.get().packages(Binder.getCallingUid());
        if (callers.isEmpty()) {
            return names;
        }
        List<String> kept = new ArrayList<>(names.length);
        boolean changed = false;
        for (String name : names) {
            if (Policy.get().hides(callers, name)) {
                changed = true;
            } else {
                kept.add(name);
            }
        }
        return changed ? kept.toArray(new String[0]) : names;
    }

    private static boolean hiddenFromCaller(String target) {
        refresh();
        if (target == null || Policy.get().isEmpty()) {
            return false;
        }
        Set<String> callers = Callers.get().packages(Binder.getCallingUid());
        return !callers.isEmpty() && Policy.get().hides(callers, target);
    }

    private static String packageNameOf(Object item) {
        if (item == null) {
            return null;
        }
        try {
            Object v = item.getClass().getField("packageName").get(item);
            return v instanceof String s ? s : null;
        } catch (NoSuchFieldException e) {
            // ResolveInfo keeps the package inside its component.
        } catch (Throwable t) {
            Log.e(TAG, "cannot read packageName", t);
        }
        for (String field : new String[]{"activityInfo", "serviceInfo", "providerInfo"}) {
            try {
                Object component = item.getClass().getField(field).get(item);
                if (component != null) {
                    Object v = component.getClass().getField("packageName").get(component);
                    if (v instanceof String s) {
                        return s;
                    }
                }
            } catch (Throwable ignored) {
                // Not that component type.
            }
        }
        return null;
    }
}
