# Architecture notes

Durable structural facts about how this repo is organized — the things
you have to reverse-engineer from `settings.gradle.kts` and the build
files before any change makes sense. Not feature/bug notes; just "how
the pieces fit."

- [`modules.md`](modules.md) — one repo, three Gradle modules, **two
  installable apps** (TV + phone), and the `:core` module that's only
  *partially* shared.
- [`clients-and-server.md`](clients-and-server.md) — the three client
  surfaces (web / TV / phone), the one server they all talk to, and
  what is vs isn't shared between them.
- [`building.md`](building.md) — **GitHub Actions builds the APKs on
  every push to main** (debug variant, uploaded as workflow artifacts);
  local build is a fallback. No store, no deploy — sideload via `adb`.

## The two facts that surprise you first

1. **This repo builds two apps, not one.** `settings.gradle.kts`
   includes `:app` (Android **TV**, Compose for TV) and `:app-phone`
   (**phone**, standard Material3), plus a `:core` library. The
   top-level `CLAUDE.md` still describes the repo as a single "Native
   Android TV client" — that predates the phone app and is now
   incomplete.

2. **`:core` is shared by the phone app but NOT the TV app.** The
   phone app (`:app-phone`) depends on `:core`. The TV app (`:app`)
   does **not** — it carries its own full copy of the data layer
   (`com.khouch.tv.data.*`) that is a near-duplicate of
   `com.khouch.core.data.*`. So the "shared brain" is only shared
   core↔phone; the TV app is a parallel copy. A data-layer change
   (e.g. to `KhouchRepository`) must be made in **both** places.
