# AppMask — hiding installed apps from other apps

AppMask is the half of the suite that answers *"can another app see that this one
is installed?"*. It is meant to ship inside the NoMount zip as a feature, not as
a second module to flash.

## Why the mount engine cannot do this

Prism rewrites VFS lookups, which is why no mount ever shows up in
`/proc/mounts`. Installed packages are not answered from the filesystem, though:
an app asks the platform's package manager over binder and gets a list back. A
kernel module can hide files; it cannot rewrite that reply.

AppMask therefore does the one thing the rest of the suite avoids: it puts code
inside `system_server`. A dex and a small loader stub ride along in the module
zip, Zygisk injects them into system_server, and the package-manager methods that
enumerate or resolve packages are wrapped.

## Cost, stated plainly

- **Zygisk is required.** No Zygisk, no AppMask. The rest of the suite keeps
  working; the WebUI reports AppMask as unavailable.
- **It is detectable.** Code injected into system_server leaves traces a
  determined detector can look for. The mount hiding this project is known for
  does not extend to it.
- **It only covers Java-side package queries.** A detector reading `pm` output
  from a root shell, or parsing `/data/system/packages.list` itself, is outside
  what this can answer.

## How the pieces fit

| Piece | Where it lives | Why |
| :-- | :-- | :-- |
| `Policy` | `appmask/module/src/.../Policy.java` | parses the hidden-app list and decides per caller |
| `Callers` | `.../Callers.java` | maps the calling uid to package names from `packages.list` |
| `PmsHooks` | `.../PmsHooks.java` | wraps the package manager methods with Pine |
| `Main` | `.../Main.java` | entry point; loads Pine's library, installs the hooks |
| stub | `zygisk/arm64-v8a.so` | Zygisk entry that loads the dex |
| `libpine.so` | `jni/<abi>/libpine.so` | Pine's hook engine, loaded by absolute path |

Pine publishes to Maven Central (`top.canyie.pine:core`), so the build does not
depend on a jitpack queue that may have expired. Its library cannot ride in the
APK: system_server has no app lib directory. `module/appmask-sync.sh` mirrors it
to `/data/system/nomount_appmask/jni/`, which system_server can read, and
`Main` points `PineConfig.libLoader` at that absolute path.

## Configuration

The **App hide** page is the front end: add apps to hide, choose whether every app
is filtered or only a named list, add never-hide exceptions, then Save and apply.
The page writes the root-only file and runs the mirror script, so a change takes
effect without a reboot.

Stored root-only at `/data/adb/nomount/appmask/policy`,
mirrored by `module/appmask-sync.sh` to
`/data/system/nomount_appmask/policy`. One directive per line; `#` starts a
comment:

```
hide    com.example.secret        # invisible to scoped callers
hide    com.bank.*                # trailing * is a prefix match
scope   com.example.detector      # only these callers are filtered
exclude com.example.trusted       # these callers see everything
```

- An empty `scope` filters every caller, which is the shipped behaviour.
- An app is never hidden from itself.
- The system user, the launcher, Settings and the permission controller are
  excluded in code: hiding an app from the UI that uninstalls it is a support
  burden, not a feature.

## What is hooked

`PackageManagerService`, inside system_server, so direct `IPackageManager`
callers are covered too:

| Method | Effect |
| :-- | :-- |
| `getInstalledPackages` | hidden entries dropped from the slice |
| `getInstalledApplications` | same |
| `getPackageInfo` | `NameNotFoundException`, as if never installed |
| `getApplicationInfo` | same |
| `getPackagesForUid` | hidden names dropped |

Signatures differ across platform releases (flags are `int` on some builds and
`long` on others). Every candidate is tried on its own and a miss is logged, so
a partial match still hides what it can instead of failing the whole install.

## Build

`appmask/` is its own Gradle project; `.github/workflows/appmask.yml` is the only
job that installs a JDK and the Android SDK. It emits a module zip containing
`classes.dex`, `zygisk/<abi>.so` (the loader stub) and `jni/<abi>/libpine.so`.

The suite's own build has **not** been wired to merge that zip yet: today the
AppMask job produces a standalone module. Merging it means teaching
`scripts/package.sh` to stage `classes.dex`, `zygisk/` and `jni/` from
`module/appmask/` and append the `entrypoint=` line to `module.prop`.

## Status

The component compiles and packages in CI. Nothing here has run on a device yet:
the hook signatures have never been exercised against a real package manager, and
whether system_server may `dlopen` a library from `/data/system` is unproven.
First boot with AppMask enabled is a test, and `logcat -s AppMask` should show
one `injected into pid` line followed by one line per hooked or absent method.
