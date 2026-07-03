# Modules & build topology

One Gradle project, three modules, two installable APKs.

`settings.gradle.kts`:

```kotlin
rootProject.name = "Khouch Potato"
include(":core")
include(":app")        // TV (Compose for TV)
include(":app-phone")  // Phone (standard Compose + Material3)
```

## The three modules

| Module | Plugin | Namespace | App id | Installable? | UI stack |
|---|---|---|---|---|---|
| `:core` | `com.android.library` | `com.khouch.core` | — | no (library) | none — data only |
| `:app` | `com.android.application` | `com.khouch.tv` | `com.khouch.tv` | **yes (TV APK)** | `androidx.tv.material3` (D-pad) |
| `:app-phone` | `com.android.application` | `com.khouch.phone` | `com.khouch.phone` | **yes (phone APK)** | `androidx.compose.material3` (touch) |

All three: `minSdk 26`, `targetSdk 34`. Both apps use the same media
stack (`androidx.media3` 1.4.1, ExoPlayer + HLS + UI + session).

## Dependency graph

```
        :core  (com.khouch.core — Retrofit api, repository, models, prefs, cookies)
          ▲
          │ implementation(project(":core"))
          │
     :app-phone                         :app  (TV)
   (com.khouch.phone)              (com.khouch.tv)
   NO data layer of its own        OWN copy of the data layer:
   — uses :core for everything       com.khouch.tv.data.{api,model,repo,
                                      auth,prefs,profile}
```

- **`:app-phone` → `:core`.** The phone app has no `data/` package of
  its own; it consumes `:core`'s `KhouchApi`, `KhouchRepository`,
  `Models.kt`, `UserPrefs`, `PersistentCookieJar`, etc.
- **`:app` (TV) → nothing.** No `project(...)` dependency. It carries
  its own `com.khouch.tv.data.*` — a full, near-identical copy of the
  same data layer.

## `:core` is a *partial* extraction

The history this implies: the TV app was built first with its data
layer inline under `com.khouch.tv.data`. When the phone app was added,
that data layer was copied into a new `:core` module and the phone app
built on top of it — but **the TV app was never migrated onto `:core`**.
Result: two copies of the same code.

Side-by-side, the duplicated files are:

```
:app  com.khouch.tv.data.api.KhouchApi          ≈  :core com.khouch.core.data.api.KhouchApi
:app  com.khouch.tv.data.api.ApiFactory         ≈  :core …ApiFactory
:app  com.khouch.tv.data.api.AuthEvents         ≈  :core …AuthEvents
:app  com.khouch.tv.data.auth.PersistentCookieJar ≈ :core …PersistentCookieJar
:app  com.khouch.tv.data.model.Models           ≈  :core …Models
:app  com.khouch.tv.data.prefs.UserPrefs        ≈  :core …UserPrefs
:app  com.khouch.tv.data.profile.Portraits      ≈  :core …Portraits
:app  com.khouch.tv.data.repo.KhouchRepository  ≈  :core …KhouchRepository
```

(`:core` additionally has `data/downloads/*` — `DownloadsRepo`,
`DownloadEntry` — used by the phone app's Downloads screen.)

### Practical consequence

Any change to the data layer — a new endpoint on `KhouchApi`, a new
`Models.kt` field, a repository method, a cookie/auth tweak — has to be
made **twice**: once in `com.khouch.tv.data.*` (`:app`) and once in
`com.khouch.core.data.*` (`:core`). Editing only `:core` updates the
phone app and silently leaves the TV app behind (and vice-versa). The
two are kept in sync by hand today; there is no compiler link between
them.

This is the single biggest structural gotcha in the repo and the most
likely place for TV/phone drift to creep in.

### If you ever consolidate

Migrating `:app` onto `:core` (delete `com.khouch.tv.data`, add
`implementation(project(":core"))`, repoint imports from
`com.khouch.tv.data.*` to `com.khouch.core.data.*`) would collapse the
duplication and make the data layer genuinely single-source for both
apps. It's the obvious cleanup, but it's a real refactor (every TV
screen imports the TV-namespaced models) — noted here as the intended
end-state, not something done.

## What's deliberately NOT shared

The two apps' **UI** is separate on purpose and should stay that way:

- `:app` uses **Compose for TV** (`androidx.tv.material3`) with a
  focus/D-pad interaction model. (`:app` also pulls in plain
  `material3` for the one widget tv-material lacks — a
  `CircularProgressIndicator`.)
- `:app-phone` uses **standard Material3** with touch.

Same screens conceptually (guide, search, detail, player, settings)
but different component libraries and input models, so the composables
are not shareable. Sharing happens below the UI (`:core`), not in it.
