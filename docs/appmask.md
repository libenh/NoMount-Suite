# AppMask — hiding installed apps from other apps

AppMask is the half of the suite that answers the question *"can another app see
that this one is installed?"*. It is a feature of NoMount, shipped inside the
same zip: there is no second module to flash and nothing to enable in a manager.

## Why it is not built on the mount engine

Prism rewrites VFS lookups, which is why no mount ever shows up in `/proc/mounts`.
Installed packages are not answered from the filesystem, though: an app asks the
platform's package manager over binder and gets a list back. A kernel module can
hide files; it cannot rewrite that reply.

So AppMask does the one thing the rest of the suite avoids: it puts code inside
`system_server`. A small dex plus a loader stub ride along in the module zip,
Zygisk injects them into system_server, and the package-manager methods that
enumerate or resolve packages are wrapped. Nothing is hidden from the kernel's
point of view, and the module zip still contains no mount.

## Cost, stated plainly

- **Zygisk is required.** No Zygisk, no AppMask. The rest of the suite keeps
  working; the WebUI reports AppMask as unavailable.
- **It is detectable.** Code injected into system_server leaves traces a
  determined detector can look for. The mount hiding this project is known for
  does not extend to it.
- **It only covers Java-side package queries.** A detector reading `pm` output
  in a root shell, or parsing `/data/system/packages.list` itself, is outside
  what this can answer.

## Configuration

The policy is edited through the WebUI, stored root-only at
`/data/adb/nomount/appmask/policy`, and mirrored at boot to
`/data/system/nomount_appmask/policy` where system_server can read it. One
directive per line; `#` starts a comment:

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

## Where it lives

- `appmask/` — the Gradle project. Built by `.github/workflows/appmask.yml`,
  which is the only job that installs a JDK and the Android SDK.
- `module/appmask-sync.sh` — mirrors the policy into `/data/system`.
- The built `classes.dex`, `zygisk/arm64-v8a.so` and the `entrypoint=` line are
  merged into the suite zip by the main build.

## Status

The hook set is deliberately small and unproven: the package manager's internal
signatures have never been compiled against a real device from this repository.
First boot with AppMask enabled should be treated as a test, and
`logcat -s AppMask` should show one `hooked ...` line per method that matched.
