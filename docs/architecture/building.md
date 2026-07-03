# Building & distribution

**GitHub Actions builds the APKs — you normally don't build locally.**
There is no app-store and no server deploy; the apps are sideloaded via
`adb`, and CI just produces sideloadable artifacts.

## CI: `.github/workflows/build-apks.yml`

Runs on **every push to `main`**, on PRs to `main`, and on manual
`workflow_dispatch`. Concurrency is `cancel-in-progress` per ref, so a
newer push cancels an in-flight older build.

Steps: checkout → JDK 17 (temurin) → Gradle cache → then two assembles:

```
./gradlew :app-phone:assembleDebug --no-daemon   # phone APK
./gradlew :app:assembleDebug       --no-daemon   # TV APK
```

It builds the **debug** variant of both (debug is the signed,
sideloadable variant — it uses the committed `keystore/debug.keystore`;
release is minified/unsigned). The family-install convenience secrets
`DEFAULT_SERVER_URL` / `AUTO_LOGIN_USER` / `AUTO_LOGIN_PASS` are injected
from **repo secrets** as `buildConfigField`s (missing → empty → normal
login flow); they are never in source.

### Getting an APK off a build

The APKs are renamed to embed the short SHA and uploaded as **workflow
artifacts** (not a GitHub Release), 7-day retention:

- `khouch-phone-<sha>` → `khouch-phone-<short-sha>.apk`
- `khouch-tv-<sha>` → `khouch-tv-<short-sha>.apk`

To grab one: repo **Actions → the run for your commit → Artifacts**.
Uploads are `continue-on-error: true` — a storage-quota blip won't fail
the job (the assemble already proved it compiles; rebuild locally if a
specific artifact is missing). Then `adb install -r khouch-tv-<sha>.apk`
onto the target Android TV (over `adb connect <tv-ip>:5555`).

After a push to `main`, confirm the build with:
`gh run list --commit <sha>` (look for **Build APKs / success**).

## Building locally (fallback)

Only needed when CI is unavailable or you want a build before pushing:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:assembleDebug :app-phone:assembleDebug
# outputs:
#   app/build/outputs/apk/debug/app-debug.apk
#   app-phone/build/outputs/apk/debug/app-phone-debug.apk
```

To only type-check (faster than a full assemble):
`./gradlew :app:compileDebugKotlin :app-phone:compileDebugKotlin`.

**Gotcha — stale `:core` intermediates from another clone path.** If a
local assemble fails in `:app-phone:mergeLibDexDebug` with *"file
located outside the root directory"* and the path names a *different*
clone (e.g. `iptv-android-tv`, the public mirror), the `core/build`
intermediates carry absolute paths baked under that other root. Fix
with `./gradlew clean` then reassemble. (CI never hits this — it's a
fresh checkout.)

## Other workflow: `mirror-to-public.yml`

Mirrors a sanitized copy to the public repo (`iptv-android-tv`),
stripping `CLAUDE.md` + `scripts/smoke-emulators.sh`. Triggered on
tags, not on every push. Edit only this private repo; never push to the
public mirror directly.
