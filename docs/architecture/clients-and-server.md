# Clients & server

Khouch has **three client surfaces** and **one server**. The server is
the single source of truth; the clients are thin renderers over the
same `/api/*` contract.

## The three clients

| Surface | Codebase | Stack | Notes |
|---|---|---|---|
| **web** | `iptv-webui-private/public/` (`app.js`, `index.html`, `style.css`) | vanilla JS, no build step | also the place where any IPTV feature usually lands first; runs in a phone browser too |
| **TV** | this repo, `:app` (`com.khouch.tv`) | Kotlin + Compose for TV + ExoPlayer | sideloaded via `adb`, no Play Store |
| **phone** | this repo, `:app-phone` (`com.khouch.phone`) | Kotlin + Material3 Compose + ExoPlayer | built from the *same repo* as the TV app |

The server itself lives in `iptv-webui-private` — it is **both** the
backend (Node + Express, `server.js`) **and** the web client. So
"iptv-webui" is two things at once: the server everyone calls, and the
web UI.

## One server, one contract

```
  web (app.js) ─┐
  TV  (:app)  ──┼──HTTPS──►  iptv-webui server.js
  phone(:app-phone)┘            /api/bootstrap, /api/index/*, /api/home/*,
                                /api/search/*, /api/stream/*, /api/user-state, …
                                  │
                                  └──► Xtream-Codes panel (upstream IPTV)
```

- Auth is **one cookie session** (`khouch_session` + `khouch_profile`)
  shared by all clients. On Android it's captured by an OkHttp
  `CookieJar` persisted to DataStore; in the browser it's a normal
  cookie.
- Because state (favorites, my-list, recents, progress, filter) lives
  **server-side** per profile, it syncs across all three surfaces
  automatically — favorite something on the phone, the star shows up on
  the web and TV.
- The API response shapes are a hard contract pinned by
  `iptv-webui-private/tests/api-contract.test.js`; CI fails the build
  if a shape regresses. Listed consumers: web `app.js`, the Android
  apps (`:app` + `:app-phone`), and the Home Assistant `iptv.yaml`
  REST sensor.

## What lives where (the client/server split)

The governing rule (from both repos' CLAUDE.md): **prefer server-side
logic** so every client gets it for free.

| Concern | Owner | Examples |
|---|---|---|
| Data + rules | **server** | filter tags, `filterConfig` chip catalog, kids-cert tiers, home rails, search results, EPG, favorites read/write |
| Client-agnostic Kotlin logic | **`:core`** (phone) / duplicated in `:app` (TV) | `KhouchRepository`, models, API interface, cookie/auth |
| Rendering | **per client** | layout, focus (D-pad vs touch), animation, which widget shows where |

So three layers of "shared": the **server** is shared by all three
clients; **`:core`** is shared by phone (and *should* be by TV — see
`modules.md`); the **UI** is never shared.

## Why this matters for parity

A user-facing feature is usually:

1. data/rules — already shared via the server, so "free" on all
   clients once the server has it; **plus**
2. a bit of UI — which is **not** shared and has to be built once per
   surface (3×: web JS, TV Compose, phone Compose).

That second part is where the three surfaces drift: the capability
exists everywhere (server + repo support it) but the widget only got
built on one or two surfaces. Keeping parity is therefore mostly about
remembering to build the per-client UI on **all** applicable surfaces —
a process/checklist problem, not an architecture problem, because the
hard part (shared data + rules) is already centralized.
