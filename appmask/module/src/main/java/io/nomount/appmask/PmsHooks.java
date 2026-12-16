package io.nomount.appmask;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.util.Log;

import com.v7878.vmtools.Hooks;

import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Hooks the package manager methods that have to learn about the hidden apps.
 *
 * <p>Everything here runs in system_server with the caller on the binder stack,
 * so {@link Binder#getCallingUid()} is the app being answered. Each hooker calls
 * itself once with the same arguments: the entry point of the hooker method has
 * been swapped with the target's, so that recursive call is the original
 * framework code, not a loop.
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
        // Installed lists: what "is this app installed" detectors read first.
        n += hook(pms, "getInstalledPackages", new Class<?>[]{int.class, int.class},
                "onInstalledPackages");
        n += hook(pms, "getInstalledApplications", new Class<?>[]{int.class, int.class},
                "onInstalledApplications");
        // Single-package lookups, in both flag widths.
        n += hook(pms, "getPackageInfo", new Class<?>[]{String.class, long.class, int.class},
                "onPackageInfoLong");
        n += hook(pms, "getPackageInfo", new Class<?>[]{String.class, int.class, int.class},
                "onPackageInfoInt");
        n += hook(pms, "getApplicationInfo", new Class<?>[]{String.class, long.class, int.class},
                "onApplicationInfoLong");
        n += hook(pms, "getApplicationInfo", new Class<?>[]{String.class, int.class, int.class},
                "onApplicationInfoInt");
        // Shared-uid resolution: Google Play services style detectors use it.
        n += hook(pms, "getPackagesForUid", new Class<?>[]{int.class}, "onPackagesForUid");
        return n;
    }

    private static int hook(Class<?> owner, String name, Class<?>[] params, String hookerName) {
        try {
            Method target = owner.getDeclaredMethod(name, params);
            Class<?>[] hookerParams = new Class<?>[params.length + 1];
            hookerParams[0] = Object.class;
            System.arraycopy(params, 0, hookerParams, 1, params.length);
            Method hooker = PmsHooks.class.getDeclaredMethod(hookerName, hookerParams);
            target.setAccessible(true);
            hooker.setAccessible(true);
            Hooks.hookSwap((Executable) target, Hooks.EntryPointType.CURRENT,
                    (Executable) hooker, Hooks.EntryPointType.DIRECT);
            Log.i(TAG, "hooked " + name + describe(params));
            return 1;
        } catch (NoSuchMethodException e) {
            // A different platform release; not an error.
            Log.i(TAG, "absent " + name + describe(params));
            return 0;
        } catch (Throwable t) {
            Log.e(TAG, "failed to hook " + name + describe(params), t);
            return 0;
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

    // ---------------------------------------------------------------- lists

    @SuppressWarnings({"unused", "InfiniteRecursion"})
    private static Object onInstalledPackages(Object thiz, int flags, int userId) {
        Object original = onInstalledPackages(thiz, flags, userId);
        return filterSlice(original);
    }

    @SuppressWarnings({"unused", "InfiniteRecursion"})
    private static Object onInstalledApplications(Object thiz, int flags, int userId) {
        Object original = onInstalledApplications(thiz, flags, userId);
        return filterSlice(original);
    }

    // -------------------------------------------------------------- singles

    @SuppressWarnings({"unused", "InfiniteRecursion"})
    private static PackageInfo onPackageInfoLong(Object thiz, String pkg, long flags, int userId) {
        return filterPackage(onPackageInfoLong(thiz, pkg, flags, userId), pkg);
    }

    @SuppressWarnings({"unused", "InfiniteRecursion"})
    private static PackageInfo onPackageInfoInt(Object thiz, String pkg, int flags, int userId) {
        return filterPackage(onPackageInfoInt(thiz, pkg, flags, userId), pkg);
    }

    @SuppressWarnings({"unused", "InfiniteRecursion"})
    private static ApplicationInfo onApplicationInfoLong(Object thiz, String pkg, long flags,
                                                         int userId) {
        return filterApplication(onApplicationInfoLong(thiz, pkg, flags, userId), pkg);
    }

    @SuppressWarnings({"unused", "InfiniteRecursion"})
    private static ApplicationInfo onApplicationInfoInt(Object thiz, String pkg, int flags,
                                                        int userId) {
        return filterApplication(onApplicationInfoInt(thiz, pkg, flags, userId), pkg);
    }

    // ------------------------------------------------------------------ uid

    @SuppressWarnings({"unused", "InfiniteRecursion"})
    private static String[] onPackagesForUid(Object thiz, int uid) {
        String[] original = onPackagesForUid(thiz, uid);
        if (original == null) {
            return null;
        }
        Set<String> callers = Callers.get().packages(Binder.getCallingUid());
        if (callers.isEmpty()) {
            return original;
        }
        List<String> kept = new ArrayList<>(original.length);
        boolean changed = false;
        for (String name : original) {
            if (Policy.get().hides(callers, name)) {
                changed = true;
            } else {
                kept.add(name);
            }
        }
        return changed ? kept.toArray(new String[0]) : original;
    }

    // ------------------------------------------------------------ filtering

    private static Object filterSlice(Object slice) {
        if (slice == null) {
            return null;
        }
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

    private static PackageInfo filterPackage(PackageInfo info, String pkg) {
        if (info == null || !hiddenFromCaller(pkg)) {
            return info;
        }
        return sneakyThrow(new PackageManager.NameNotFoundException(pkg));
    }

    private static ApplicationInfo filterApplication(ApplicationInfo info, String pkg) {
        if (info == null || !hiddenFromCaller(pkg)) {
            return info;
        }
        return sneakyThrow(new PackageManager.NameNotFoundException(pkg));
    }

    private static boolean hiddenFromCaller(String target) {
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
            Field f = item.getClass().getField("packageName");
            Object v = f.get(item);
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

    @SuppressWarnings("unchecked")
    private static <T, E extends Throwable> T sneakyThrow(Throwable t) throws E {
        throw (E) t;
    }
}
