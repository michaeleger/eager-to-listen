# Changelog — Eager to Listen

All notable changes to the **Eager to Listen** podcast player are documented in this file.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## [0.9.5-alpha] - Unreleased (Build 14)

### 🧭 Picked for you: suggestions that learn, on your phone (Android)
- **New at the top of Discover:** pick a few topics (or type your own) and get one episode at a time from shows you don't follow yet, with the reason it was picked. If you already follow shows, matching topics are ticked for you.
- **👍 or 👎 teaches it.** After a 👎 you can say what was off: the topic, the show or the length. *Already heard*, *Skip* and *Follow show* are there too, and the same 👍 / 👎 appears in the player. Finishing a suggested episode, or leaving it early, counts a little when you say nothing.
- **Nothing to set up and nothing sent.** Your topics, ratings and what is learned from them stay on the phone: no account, no server, left out of Drive sync and of Android's cloud backup. *Forget my topics and ratings* deletes all of it.
- **Play without following.** Suggestions can be played, or added as *Play next*, without the show joining your list or your other devices.
- **Easy on everyone's servers.** Shows are looked up in the Podcast Index list that ships with the app, so a suggestion makes no Podcast Index or Apple request. The app then reads up to six of those shows' own feeds at a time, only when suggestions are in use.

### 🧭 Eager to Discover: the same idea as a feed, for any podcast app
- **New companion tool in [`/discover`](./discover/README.md):** a private RSS feed that suggests one episode at a time and learns from your ratings. It runs in your own Google account and works with any podcast app.
- **Android: 👍 / 👎 in the player** for episodes from a suggestion feed, with an optional "What was off?" (topic, show or length). Ratings given offline are sent later. Every other episode looks the same as before.
- **Optional: Teach my suggestion feed as I listen** (Settings, off by default, shown once you have rated a suggestion feed) reports when you finish one of its episodes or leave early, and only to a suggestion feed you have already rated yourself.

### 🐛 Fixed
- **Android: play controls no longer fall off the bottom of the player on small phones.** The artwork now shrinks to fit.

---

## [0.9.4-alpha] - 2026-11-25 (Build 13)

**Note on version numbers:** `0.9.3-alpha` (Build 12) was an internal test build and was **skipped publicly** — this release goes directly from **`0.9.2-alpha` (Build 11)** to **`0.9.4-alpha` (Build 13)** and includes all of `0.9.3`'s playback and Android Auto recovery improvements.

📲 **Download:** signed APKs (19.1 MB) and release notes are on the app page, [eagertobehealthy.com/eager-to-listen](https://eagertobehealthy.com/eager-to-listen). Already on `0.9.2`? Install `0.9.4` right over the top — your shows, queue, bookmarks, and settings stay put.

### 🔎 Show search & built-in Podcast Index catalog
- **Built-in 25,000-show Podcast Index catalog (instant & offline):** The app now ships with a compact partial copy of the top 25,000 active shows from PodcastIndex.org bundled at build time (automatically refreshed at build time whenever the snapshot is more than 21 days old — never downloaded from your phone or PC). Common searches and category browsing work instantly with zero load on PodcastIndex.org's donation-funded servers.
- **3-tier search with Apple Podcasts fallback:** Searches check your **bundled local Podcast Index catalog** first, then the **live Podcast Index API** (if you added your free key in Settings), and finally **Apple Podcasts** as a fallback if neither finds a match.
- **Optional Apple Podcasts fallback toggle** (Settings → Podcast Index, on by default): Apple's directory is a closed service; turn this off and the app never contacts Apple. Same setting and 3-tier search on the desktop.
- Dead feeds marked by Podcast Index are filtered out, and results display the latest episode date and source.

### ➕ Adding shows & RSS deep links
- **Open podcast and RSS links directly in the app:** Tapping `feed://`, `podcast://`, `pcast://`, or `itpc://` links, RSS/Atom links (`application/rss+xml`, `application/atom+xml`), or downloaded feed files opens **Add show**.
- **Share or paste any show link:** Use Android's **Share → Add show to Eager to Listen** or paste into Discover for RSS feeds, Apple Podcasts links, "Subscribe on Android" links, Overcast links, or a show's own web page. *(Unverified third-party web-domain link claims were removed from the Android manifest to resolve Google Play Console deep-link verification errors.)*
- **Preview before subscribing:** Add show displays artwork, episode count, and latest episode date with priority **P2** preselected (change it or tap Subscribe). If you already follow the show it says so, and a show you previously unfollowed comes back with its history intact.

### ⚡ Faster sync (phone and desktop)
- **Sync only does the work that's needed.** Before each sync the app checks whether anything changed, on this device or in the Drive folder, since the last one. Nothing changed: it stops there ("Already up to date") without downloading or uploading. Only this device changed: it uploads without downloading first. The folder changed: the full sync as before, but it only uploads again if this device has something the folder doesn't.
- The bookmark archive is left alone when only listening progress changed.
- The Sync button always does the full sync, and so does the first automatic sync after 6 hours, as a safety net.
- **Android: merging is much quicker with a big history.** Episodes are compared in a few batches and saved in one step, instead of one database lookup and one save per episode.

### 🚗 Playback & Android Auto recovery (includes all skipped 0.9.3 work)
- **Immediate advance past completed episodes on Android Auto:** Pressing Play or resuming checks SQLite state first and moves straight to the next playable queue episode if the previously loaded episode was already played or dismissed.
- **Rides out tunnels and dead zones:** With no internet connection at all, the player waits for the signal to return (up to ~8½ minutes) instead of skipping through your queue. When online, a broken stream retries twice quickly (`1.5s`, `3.0s`) and temporarily skips to the next playable episode without permanently marking it unplayable.
- **Streaming no longer stalls with the screen off:** The player holds wake and Wi-Fi locks during active playback.
- **Good downloads are protected:** Background cleanup never deletes the currently loaded episode. Phone calls and Bluetooth switches retry audio output instead of deleting your download; only genuinely missing, truncated, or unreadable files are removed and seamlessly streamed from your saved timestamp.
- **Preserved timestamps at 98% completion:** Marking an episode played at 98% keeps your real timestamp instead of resetting to `0:00` or moving sync time backward.
- **Playback errors included in email reports (with private feed keys redacted):** Source errors, playback errors, and recovery actions are included in feedback/crash reports while stripping private access keys from premium feed URLs.

### 🛠️ Fixes from the November 10 code audit (Android, desktop & repo)
- **One sync at a time:** Leaving the app, the 12-hour background update, and the Sync button no longer collide or overwrite each other.
- **Sync stops instead of overwriting what it can't read:** If the sync file in Drive is damaged or half-uploaded, nothing is overwritten and you're told to try again; unreadable conflict copies are kept instead of deleted.
- **Download fixes:** Episodes with very long URLs now download cleanly; interrupted downloads only resume when the server file hasn't changed (preventing broken dynamic-ad splices); Wi-Fi captive-portal login pages are never saved as audio files.
- A show can only redirect itself to a valid `http`/`https` feed address; feed hosts now see the real app version.
- **Desktop links open again:** Support Show, Episode page, and Podcast Index sign-up links now open properly in your browser.
- **Repo cleanup:** Updated web prototype dependencies (0 vulnerabilities), removed Capacitor leftovers, hardened the local feed proxy, and cleaned up stray copy.

### 📦 Open source and F-Droid
- **Eager to Listen is now free software under the GNU GPL v3.0** (see `LICENSE`) and prepared for F-Droid.
- Build cleanup for F-Droid: removed an unused Google build plugin and Google-encrypted dependency metadata from APK/AAB builds.

### 🔄 Sync
- **A queue item you remove stays removed on your other devices.** Removing a pinned episode (Play Next / Add to queue) on one device no longer brings it back on the next sync; re-pinning later still wins.
- The sync file adds `manualQueueRemoved` in a backward-compatible way so `0.9.2` can still read newer sync files.

### 💡 Creator Inspiration Studio (bookmarks)
- **Backed up to Drive, permanently.** Every sync appends bookmarks to `eagertolisten_bookmarks.jsonl` in your Google Drive sync folder (show, episode, episode page link, audio link, jump link, timestamp, transcript excerpt, and note). Nothing is ever removed; cleared bookmarks are marked, not deleted.
- **Share all, then clear.** "Share all" exports your bookmarks as Markdown grouped by show and episode, and offers to clear only the items already confirmed in the Drive archive.
- **"Export Best Of" removed:** Replaced by Share all.
- **Save Idea catches what you just heard:** Bookmarks start 15 seconds before your tap with an empty note (capture source goes in tags).
- **Easier to find:** Added a Bookmarks chip right on the Queue screen (in addition to Settings).
- **Edits and deletes sync properly:** Newer note edits win and cleared/deleted bookmarks stay gone.
- Database version 8 (episode page links, bookmark edit times). Upgrades in place from `0.9.2`.

### 🖥 Desktop (Linux & Windows) — new, alpha
- **Eager to Listen for the desktop** (`desktop/`): a native Tauri app sharing the same queue engine, rules, bookmarks, and Google Drive sync folder as your phone (via `rclone` or a local folder).
- **Same Curated Airwaves (Radio U) engine**, anti-binge limits, news window, Hot List / Unplayed / Played tabs, and playback recovery as Android.
- **Same built-in 25,000-show Podcast Index catalog & 3-tier search waterfall** (local bundled catalog → live Podcast Index API → optional Apple Podcasts fallback).
- **Settings → Playback problems** lists recent errors and recovery actions with one-click copy (private feed keys redacted).

---

## [0.9.3-alpha] - 2026-11-05 *(Internal test build — skipped publicly, rolled into 0.9.4-alpha)*

### 🚗 Android Auto Playback & Source Error Recovery
- **Immediate advance past completed episodes**: Pressing Play or resuming on Android Auto now checks SQLite state first and immediately advances to the next playable queue episode if the previously loaded episode was already marked played or dismissed.
- **Preserved timestamps at 98% completion**: Marking a loaded episode played at 98% now preserves the listener's real timestamp (`markEpisodeCompletedKeepPosition`) instead of overwriting `playbackPositionSeconds` with `durationSeconds` (which reset to `0:00` when RSS duration was missing or sought to 100% EOF).
- **Protected active download files & automatic streaming fallback**: Background download cleanup no longer deletes the local `.mp3` file of the episode currently loaded in the player. If any `file://` download is missing, truncated, or corrupt, the player immediately deletes the bad file and switches to streaming at the saved timestamp.
- **Fast recovery without stalling or permanent dismissal**: Reduced network source-error retries from 20 (~8.5 minutes) to 2 quick retries (`1.5s`, `3.0s`) before temporarily skipping the unreachable episode for the current drive and advancing to the next playable queue item. Episodes are never permanently marked `UNPLAYABLE` in the database.
- **Source & playback errors included in emailable reports**: Recorded source errors, playback errors, local-file fallbacks, and recovery actions are persisted and automatically included in **Send Alpha Feedback Email** and **Email Crash & Playback Error Report**.

---

## [0.9.2-alpha] - 2026-11-02

Fixes and features from the first round of 0.9.1 tester reports. Thank you to everyone who sent them in.

📲 **Download:** signed APKs and release notes are on the app page, [eagertobehealthy.com/eager-to-listen](https://eagertobehealthy.com/eager-to-listen).

**Updating from a test build (one time only):** 0.9.2 is the first signed release. If you installed an earlier test build, go to **Settings → Export Backup**, uninstall the old app, install 0.9.2, then **Settings → Restore Backup**. Future updates install right over the top.

### 🚗 Car & Headset Controls
- **Steering-wheel Next/Previous jump within the episode again (regression fix)**: 0.9.1 mapped car and headset Next/Previous to skipping whole episodes, so a stray press on the wheel dropped the episode you were listening to. They now jump forward/back by your skip times (default +90s / -15s).
- **New setting: Settings → Player Controls → "Car / headset Next & Previous buttons"**: **Jump** (default) or **Skip episode**. It covers the steering wheel, Bluetooth headsets, Android Auto and the lock screen. The on-screen skip-episode buttons and Android Auto's "Skip episode" button always change episodes.
- **Android Auto "Up next" shows the whole queue**: starting an episode from Android Auto's browse list used to load just that one episode. "Up next" now refills with the next 10 queued episodes, across all shows, whenever the playing episode changes.

### ▶️ Player
- **Controls no longer hide under the status bar, camera cut-out or navigation bar**: the collapse arrow, speed control and Bookmark button are reachable on edge-to-edge phones (e.g. Pixel 10 Pro XL) in portrait.
- **Back gesture closes the player**: system Back collapses Now Playing to the mini player instead of leaving the app.
- **Adjustable skip times**: rewind and forward can each be set to 10, 15, 30, 45, 60 or 90 seconds (defaults stay 15s back / 90s forward). The on-screen buttons, mini player, Android Auto buttons and car/headset jumps all follow the setting.
- **Readable skip labels**: the seconds sit under the rewind/forward icons at a larger size instead of on top of them.
- **Hide the "Save Idea / Bookmark" button** if you don't use it: Settings → Player Controls.
- **Playing a saved bookmark starts at the bookmark** (Creator Inspiration Studio), including bookmarks in the first couple of seconds.

### 🎙 Podcasts & Supporting Shows
- **Easier way back to the podcast list**: a show's page has an "All Podcasts" back button at the top. Tapping the Podcasts tab again also closes an open show, and tapping the show name on Now Playing jumps to that show's page.
- **Support Show is easier to find**: shows with a donate link get a ♥ button on their row in the podcast list, and "Support Show" is the filled, primary button on the show page and Now Playing.
- **Boost hidden until it works**: the Lightning ⚡ Boost buttons and the wallet setup in Settings are hidden for now, since boosts can't be sent yet. Support Show is unaffected.
- **Tidier episode rows**: Download and Remove from queue moved into the ⋮ menu, and "downloaded" shows once as a small ✓ icon, so titles and tags no longer get squeezed.
- **No more duplicate shows**: subscribing to or importing a show you already have no longer creates a second copy (every episode twice, played status split between them). A show counts as the same when its feed address matches (ignoring http vs https, capitalization and a trailing slash, and including the original address of a feed that has moved) or when the feed's Podcasting 2.0 `<podcast:guid>` matches. Subscribing to a show you already follow under a new address says so and switches it to the new address.
- **Discover's "Subscribed" badge** recognizes a feed even when the directory lists it with http vs https, different capitalization or a trailing slash.

### ✅ Played Status
- **Mark as played / unplayed** from the ⋮ menu on any episode, in the Queue tabs and in a podcast's episode list.
- **Mark this & older as played / Mark this & newer as played** for a podcast, with a confirmation first, for catching up after an import.
- **"Finished" is recorded once**: near the end of an episode the app used to re-run the finish work every 10 seconds (queue rebuild, deleting the downloaded file while it was still playing). It now marks the episode played once and leaves the file and queue rebuild until playback actually moves on, including when you pause, get interrupted or buffer near the end.
- **Jumping to another episode can't un-play the one you left.**
- **No more replaying a just-finished episode** when the next show is a News feed.

### 📥 Import From Other Apps (Settings → Import)
- **Podcast Addict full-backup import fixed** (checked against a real backup): the importer was opening the backup's settings file instead of its database, so full-backup imports failed. It also imported every show Podcast Addict had ever seen (1,960 instead of the 5 actually subscribed in the sample), made every show Priority 1, read durations like "32:12" as 32 seconds (which marked any started episode as played) and misread resume points. It now brings over only real subscriptions, renamed show titles, per-show speeds, played status and resume points.
- **Import from AntennaPod**: AntennaPod's "Database export" (.db) brings over your followed shows, played episodes, resume points, per-show speed and skip intro / ending.
- **Import from Podverse**: Podverse's "Export OPML" file imports your subscriptions, including files Podverse's exporter wrote with broken quotes. OPML from any other app gets the same safety net. (Podverse doesn't export listening history.)
- **Imports merge into shows you already have**: played status and resume points carry over to shows you'd subscribed to first (the furthest resume point wins), per-show speed and skip intro / outro fill in where you hadn't changed them, a show you'd removed is subscribed again, and a show listed twice in one file is imported once.
- **Imports refresh right away**, so OPML-imported shows don't sit empty until a manual refresh.
- Imported plays keep their original play dates, so imported shows don't all look "just heard" to the queue's fair-rotation rules.

### 📁 Local Folder Shows ("Virtual Feeds")
- **Settings → Import → "Add a Folder of Audio Files as a Show"** turns a folder of MP3s (or M4A, AAC, OGG, Opus, WAV, FLAC) on your phone into a show, for archived episodes that no longer have a feed.
- Each file plays as an episode in filename order ("Ep 2" before "Ep 10"), using the file's own title tag when it has one.
- Copy more files in and refresh the show to pick them up. Files you remove are hidden and dropped from the queue, and come back if you put them back.
- Played status, resume points, the queue and Android Auto work like any other show.
- **Your files are never changed or deleted.** Local shows are skipped by downloads, download cleanup, OPML export and Google Drive sync, and the app only asks for read access to the folder.
- One folder = one show (add each subfolder separately). If you move or rename the folder, add it again.

### 🛠 Stability & Diagnostics
- **Feed refresh hardening**: a feed too large to parse fails on its own instead of crashing the app, a failure while rebuilding the queue after a refresh no longer crashes the app, and only one full refresh runs at a time.
- **Built-in crash reports**: if the app crashes, the next launch offers to email the report (stack trace, device, version and recent app log) to the developer. It opens your email app so you can read it first, and nothing is sent unless you tap Send. Also available any time from Settings → "Email Last Crash Report".
- **Database update (schema v7)**: stores each show's `<podcast:guid>` for duplicate detection. It fills in on the next feed refresh.
- **About page & runtime diagnostics**: Settings features an info action in the top app bar and an "About Eager to Listen" card opening a dedicated About sheet. Displays version and build info, database schema version, device environment, release highlights, one-tap diagnostic copying to clipboard, and feedback email drafting with attached system diagnostics.

---

## [0.9.1-alpha] - 2026-10-27

### 🔄 In-Car Track Navigation & Audio Interruption Recovery
- **Dedicated Track Navigation**: Re-mapped on-screen and hardware/steering-wheel Next Track (`>|`) to queue advance and Previous Track (`|<`) to episode restart (>5s) or history rewind (≤5s).
- **Audio Interruption & Device Recovery**: ExoPlayer error handler retries transient audio-device errors and route changes without dismissing unplayable episodes.
- **Queue History Navigation**: In-memory playback history queue enables reverse navigation across previous episodes.
- **Nostr Wallet Connect Security**: Switched NWC credentials to Android Keystore EncryptedSharedPreferences.
- **Evergreen Queue Strategy Alignment**: Programmed queue now orders Evergreen feeds newest-first followed by next newest.

---

## [0.9.0-alpha] - 2026-10-24

### 🚀 Google Play Closed Testing Milestone Release

#### 🔒 Data Integrity & Schema Migration (Phases 0 & 1)
- **Room SQLite Schema v6**: Implemented `MIGRATION_5_6` with Room schema JSON export and automated migration verification. Removed destructive fallback migration.
- **Feed URL Normalization**: Standardized feed URLs using `FeedUrl.normalize()` to strip tracking parameters and enforce lowercase schemes and hostnames.
- **Composite Episode IDs**: Implemented `EpisodeId.of(podcastId, guid, enclosureUrl)` with SHA-256 fallback to prevent collision between podcasts or duplicate episodes.
- **Atomic Operations**: Migrated insert queries to Room `@Upsert` to guarantee idempotent writes.

#### 🚗 In-Car Playback & Media Controls (Phase 2)
- **Centralized Playback Configuration**: Extracted `PlaybackConfig` defining dedicated +90s forward jump and -15s rewind seek intervals.
- **Dedicated Track Navigation**: Added dedicated on-screen Next Episode advance button alongside seek controls. Media button routing cleanly separates playlist advancement from seeking.
- **Per-Show Playback Speeds**: Audio playback speed is now persisted per-podcast and seamlessly restored on episode change.
- **Live Inactivity Timeout**: Automated 90-minute live broadcast stream inactivity timeout cleanly advances playback to the next programmed playlist episode.

#### 📻 Pure Queue Engine & Invariants (Phase 3)
- **Pure Domain Engine**: Extracted `QueueEngine.kt` decoupled from Android framework dependencies, fully verified with 28 automated unit tests.
- **Core Invariants Strictly Maintained**:
  - **Invariant I1**: Never replay heard content. High-water mark tracking guarantees older episodes are never erroneously re-enqueued.
  - **Invariant I2**: Played state is durable. Completed status is never cleared except by explicit user action.
  - **Invariant I3**: User settings win. Local feed customizations are never overridden by remote sync.
  - **Invariant I4**: Pinned manual items survive automatic queue recalculations.
  - **Invariant I5**: Room database queue is the single source of truth.
- **Radio U Rotation**: Implemented 4 play order strategies (`NEWS`, `CHRONOLOGICAL`, `REVERSE_CHRONOLOGICAL`, `EVERGREEN`), anti-binge consecutive caps, and round-robin fair interleaving.

#### 🔄 Format 2 Sync & Backup (Phase 4)
- **Format 2 JSON Serializer**: Supports comprehensive backup and two-device synchronization via `SyncSerializer.kt`.
- **Atomic Write Safety**: Backups write to `.tmp.json`, validate JSON integrity, backup previous file to `.bak.json`, and perform atomic rename.
- **LWW Rule Merging**: Feed rule merging using timestamped `settingsUpdatedAt` ensures user rule changes synchronize reliably across devices.
- **Tombstone Soft-Unsubscribes**: Soft-unsubscribing preserves episode played history and local rules while syncing removal across devices.
- **SAF Backup & Restore UI**: Added Export Backup, Restore Backup, and History Purge actions in Settings.

#### 💾 Background Offline Queue Ahead & WorkManager (Phase 5)
- **DownloadQueueWorker**: WorkManager `CoroutineWorker` running with `FOREGROUND_SERVICE_DATA_SYNC` progress notifications.
- **Partial Download Resume**: Implemented HTTP `Range` request resuming using `.part` temporary files.
- **Storage Protection & Cellular Toggle**: Checks device storage and respects the "Allow downloads over cellular" toggle.
- **Weekly Orphan Sweeper**: Automated cleanup removes stale or unreferenced downloaded media files.

#### 📤 OPML Subscription Export (Phase 6)
- **OPML 2.0 Exporter**: Added standard OPML 2.0 subscription export via Android Storage Access Framework (`CreateDocument`).
- **XML Sanitization**: Escapes XML entities in titles, feed URLs, and categories to guarantee compliance across all podcast players.

#### ⚡ Value-for-Value & Nostr Wallet Connect (Phase 7)
- **Feature-Flagged NWC**: Integrated Nostr Wallet Connect (NIP-47) behind `FeatureFlags.V4V_NWC` (active in debug builds, disabled in release builds).
- **Proportional Split Math**: Deterministic satoshi split calculations across creators, contributors, and hosting fees (`V4VSplitMath`). Remainder satoshis are assigned to the primary creator.
- **Podcasting 2.0 / bLIP-10 Boostagrams**: Generates TLV record `7629169` boostagram metadata (feed, episode, timestamp, speed, action, message, sender).
- **Hardware KeyStore Secret Storage**: Persists NWC connection secrets using hardware-backed AES-256-GCM encryption in Android KeyStore.
- **Architectural Decision Record**: Documented in `docs/adr/0001-nwc.md`.

#### 🛡️ Play Store Readiness & Security Hardening (Phases 8 & 9)
- **Security & Extraction Rules**: Added `network_security_config.xml` (cleartext permission for legacy podcast audio enclosures) and `data_extraction_rules.xml` (excludes downloads and secrets from cloud backups).
- **Transcript Parser Precedence Fix**: Corrected arithmetic precedence in timestamp parsing (`((val * 1000).toLong())`).
- **Release Verification**: Verified clean R8 / Proguard compilation and lint vital analysis for `assembleRelease`.
- **Web Proxy SSRF Hardening**: Enforced private/loopback/link-local IP filtering and 15MB response limits on Node.js proxy.
- **Web Client XSS Defense**: Sanitized shownotes and escaped HTML across all DOM injection points.

---

## [0.5.1-alpha] - 2026-10-23

### 🚗 In-Car & Steering Wheel Controls
- **Proper Separation of Track Navigation & Scrubbing**:
  - **Next Track** (`>>|` / `KEYCODE_MEDIA_NEXT`, `seekToNextMediaItem`): Properly advances to the next podcast episode in your playlist queue (`skipToNextEpisode()`).
  - **Previous Track** (`|<<` / `KEYCODE_MEDIA_PREVIOUS`, `seekToPreviousMediaItem`): Rewinds to the beginning of the current episode (if $> 5$ seconds into playback) or advances back to the previous episode (`skipToPreviousEpisode()`).
  - **Fast Forward** (`KEYCODE_MEDIA_FAST_FORWARD`): Seeks forward by +90 seconds.
  - **Rewind** (`KEYCODE_MEDIA_REWIND`): Seeks backward by -15 seconds.
  - **Restored Standard Playlist Item Selection**: Fixed `ForwardingPlayer` so clicking tracks on the head-unit or phone UI cleanly selects and starts the tapped track without being intercepted as a seek.

### 📋 Android Auto Pending Queue Display
- **3–5 Upcoming Tracks Visible on Head Unit**:
  - Updated `PlaybackService.kt` with dynamic timeline packaging (`buildPlaylistForCurrentEpisode`). ExoPlayer's playlist is loaded with the currently playing episode followed by up to 5 upcoming unplayed queue items.
  - Drivers can now view, browse, and tap to select from the next 3 to 5 scheduled shows directly on the Android Auto head-unit queue panel instead of seeing only a single track.

### 💾 Offline Download Indicators & Quick Actions
- **Visual Status Across the App & Car**:
  - **Android Auto**: Downloaded episodes display a `💾 ` icon in the title and `✓ Downloaded • ` prefix in the artist/podcast line.
  - **Queue Screen**: Visual `Downloaded` badge in the top badges row, `• 💾 Downloaded` in metadata, and a dedicated one-tap download icon button on each episode card.
  - **Subscriptions & Feed Details**: Added `• 💾 Downloaded` status tag and instant one-tap download action button next to Boost and Add to Queue.
  - **Now Playing Sheet**: Added prominent `DOWNLOADED FOR OFFLINE PLAY` status banner below the transport controls.
  - **MiniPlayer**: Instant `CheckCircle` downloaded indicator next to the episode title.

### 🛠️ Platform & Build Toolchain
- **KSP2 & Android 16 (API 36) Optimization**:
  - Migrated symbol processing to KSP2 for high-speed build and Room 2.7.2 integration.
  - Cleaned orphaned project dependencies and verified clean compilation for Android 16.

---

## [0.8.0-alpha] - 2026-10-14

### 🚗 Android Auto & Hardware Controls Fixes
- **Fixed Fast-Forward Mismapping to Skip/Done**:
  - Steering wheel controls, head-unit hardware buttons, and Bluetooth forward buttons sending `KEYCODE_MEDIA_FAST_FORWARD` or `seekToNext()` now properly seek forward by +90 seconds (`player.seekForward()`) instead of prematurely advancing or marking the current episode as completed.
  - Media session `skipToNextEpisode(markCompleted = false)` now preserves the listener's exact audio position (`player.currentPosition / 1000L`) and only marks an episode completed if the listener genuinely completed $\ge 98\%$ of the duration.
- **Hardware Remote Key Code Routing**:
  - Overrode `MediaSession.Callback.onMediaButtonEvent` to intercept `KeyEvent.KEYCODE_MEDIA_FAST_FORWARD` and trigger immediate +90s jump.

### 📋 Queue & Completed Tracks Workflow
- **Completed Track Re-Enqueuing**:
  - Removed `WHERE e.isCompleted = 0` query constraint from `QueueDao.kt`. Completed episodes manually added to the playlist now display correctly in the queue without being suppressed by SQLite.
  - Adding a played episode to the queue (`enqueueEpisode()` or `enqueueEpisodeTop()`) automatically resets `isCompleted = false` and `playbackPositionSeconds = 0`.
- **Played Filter Chip & History View**:
  - Added a dedicated `"Played"` filter chip to `QueueScreen.kt` alongside `"All"`, `"Hot List"`, and `"Unplayed"`.
  - Listeners can browse their listening history and tap to replay or re-enqueue completed episodes with one touch.
- **Subscriptions Screen Detail Sheet Actions**:
  - Added `"Play Next"` (`PlaylistAdd`) action button and visual `"✓ Played"` indicator chip to episode rows in `SubscriptionsScreen.kt`.

### ⚡ Memory & Performance Hardening
- **Coil Image Decoding Downsampling**:
  - Bounded memory allocation during RSS cover art decoding using `ImageRequest.Builder(context).size(...)`.
  - Episode row thumbnails in `EpisodeItem.kt` decode at a maximum of $168 \times 168\text{ px}$.
  - Subscription feed list artwork decodes at $180 \times 180\text{ px}$; detail sheet banner at $210 \times 210\text{ px}$.
  - Full-screen Now Playing artwork in `PlayerSheet.kt` decodes at $720 \times 720\text{ px}$, preventing multi-megabyte bitmap OOM spikes.
- **Database Polling Query Churn Elimination**:
  - Fixed 500ms playback polling loop in `PlayerViewModel.kt`. Moved `repository.getPodcastById(ep.podcastId)` inside an episode change guard, eliminating ~120 redundant SQLite queries per minute during active playback.
- **Singleton Network Architecture**:
  - Consolidated duplicate `OkHttpClient` instances across `PodcastRepository.kt` and `FeedViewModel.kt` into `PodcastRepository.Companion.getOkHttpClient()`, stopping socket and thread pool leaks.
- **Lifecycle-Bound Coroutines**:
  - Replaced un-scoped `CoroutineScope(Dispatchers.IO)` in `MainActivity.onResume()` with `lifecycleScope.launch(Dispatchers.IO)`.

### 📱 Multi-OEM Device Support
- **Samsung & Motorola Testing Profiles**:
  - Created Android Virtual Device configurations for **Samsung Galaxy S24** ($1080 \times 2340$, 420 dpi, One UI profile) and **Motorola Edge / Moto G** ($1080 \times 2400$, 400 dpi, Hello UI profile) to validate lockscreen media notification controls, Doze battery sleep policies, and gesture navigation insets.

---

## [0.7.0] - 2026-10-07

### Added
- **180-Second Deep Audio Buffer & Reconnect Guard**:
  - Configured ExoPlayer `DefaultLoadControl` with 30s minimum buffer, 180s maximum buffer, and 180s retained back-buffer.
  - Allows up to two consecutive forward skips without network reloads and protects playback against weak cellular dead zones.
  - Guarded `handleEpisodeEnded` to prevent network dropouts from prematurely marking episodes as finished.
- **4-Hour Queue Ahead Auto-Download**:
  - Built `PodcastDownloadManager.kt` to pre-cache upcoming programmed queue episodes up to a 4-hour threshold (never falls below; can exceed for full episodes).
  - Strictly excludes feeds with `playOrderStrategy == "NEWS"` to guarantee news freshness.
- **Creator Inspiration Studio**:
  - Room DB Version 5 migration (`InspirationClip.kt`).
  - One-tap audio bookmarking button in Android Auto and `PlayerSheet.kt` to capture inspirational timestamps.
  - In-app studio to review bookmarks, dictate notes, copy Markdown quotes, and export "Best-Of" OPML feeds.
- **Automated 12-Hour Updates & Local DB Snapshot**:
  - Background `ScheduledUpdateWorker.kt` periodically refreshes feeds, purges expired news, rebuilds queue order, and dumps snapshot JSON backups.
- **PodcastIndex.org Discovery & Category Chips**:
  - Integrated `PodcastIndexClient.kt` with SHA-1 authorization headers for podcast search and category browsing.

---

## [0.6.0] - 2026-09-30

### Added
- **Native Google Drive Cloud Sync (Zero API Keys)**:
  - Re-architected `SyncManager.kt` using Android Storage Access Framework (SAF) with `DocumentFile`.
  - Bidirectional state merge and export (`eagertolisten_sync.json`) for subscriptions, playback progress, and queue.
  - Permanent persistable URI permissions across device reboots and updates.
- **Podcast Addict Migration Engine**:
  - `PodcastAddictImporter.kt` supporting `.backup` (zip), SQLite `.db`, and `.opml` files.
  - Automatically migrates feeds, artwork, custom speeds, skip intro/outro offsets, and played/unplayed history.
- **SQLite Foreign Key & Feed Refresh Stability**:
  - Resolved `SQLiteConstraintException` by ensuring feed parser strictly maps parsed episodes to valid podcast IDs.
  - Added one-tap "Refresh All Feeds" with animated progress indicator in `SubscriptionsScreen.kt`.

---

## [0.5.0] - 2026-09-29

### Added
- **Android Auto MediaLibraryService**:
  - Automotive media metadata declarations in `AndroidManifest.xml` and `automotive_app_desc.xml`.
  - Android Auto Media Browser tree with 4 structured categories: **Pending Playlist**, **Hot List**, **Daily News**, and **Podcasts**.
  - Auto-resumption: resumes playback or starts top of pending playlist upon vehicle connection.
- **Google Assistant Voice Integration**:
  - Hands-free voice queries search and start podcasts or episodes on command.
- **Podcasting 2.0 Live Streams (`<podcast:liveItem>`)**:
  - Native parsing for live audio items with `status="live|pending|ended"`.
  - Visual glowing `● LIVE` badge in mini-player and full player.
  - **90-Minute Live Inactivity Fallback**: Inactivity for $\ge 90$ minutes automatically reverts to the top of the main programmed playlist.

---

## [0.4.0] - 2026-09-28

### Added
- **Curated Airwaves™ Engine (Radio U)**:
  - 4 Autonomous Play Order Strategies:
    1. **News (`NEWS`)**: Rolling retention window (e.g. 3 days), chronological, purged and refreshed just-in-time.
    2. **Chronological (`CHRONOLOGICAL`)**: Oldest unplayed first for serials and investigative reporting.
    3. **Reverse Chronological (`REVERSE_CHRONOLOGICAL`)**: Newest first for casual talk and banter.
    4. **Evergreen (`EVERGREEN`)**: Fairly interleaves catalog archives without queue monopolization.
  - **Anti-Binge Diversity Limit**: Caps consecutive episodes per feed (default: 1 episode) to prevent binge monopolization.
  - **Single-Episode "Play Next"**: Priority insertion into the `#1 NEXT` slot with seamless return to programmed order afterward.
- **Edge-to-Edge Design for Modern Devices**:
  - Window insets handling eliminating double bottom padding across all screens.

---

## [0.3.0] - 2026-09-27

### Added
- **Podcasting 2.0 Namespace Support**:
  - Word-synchronized CC transcripts (WebVTT, SRT, JSON) with live search and tap-to-seek.
  - Rich chapter navigation drawer with timestamps, titles, and chapter artwork.
  - Lightning Value-for-Value (`<podcast:value>`) with Boostagrams, satoshi split breakdowns, and WebLN/external wallet handoff.
  - Creator support (`<podcast:funding>`) with custom donation URL overrides.

---

## [0.2.0] - 2026-09-25

### Added
- **Native AndroidX Media3 Audio Architecture**:
  - `PlaybackService` extending `MediaSessionService`.
  - ExoPlayer configured with 15s rewind and 90s forward jump.
  - Per-feed Skip Intro (auto-seek on start) and Skip Outro (early advance).
  - Audio Focus, noisy-broadcast listener, and lockscreen media session controls.
- **Room Database Architecture**:
  - `Podcast`, `Episode`, and `QueueItem` Room entities with reactive `Flow` queries.
- **Jetpack Compose Theme**:
  - Eager to Listen palette: Forest Green Darkest (`#0C1611`), Forest Green Elevated (`#1C2E25`), Burnt Orange (`#EB5E17`).

---

## [0.1.0] - 2026-07-01

### Added
- Initial project prototype and algorithm design.
- Core queue priority sorting algorithms (Hot List, priority matrix).
- Initial WebVTT parser and web player companion.
