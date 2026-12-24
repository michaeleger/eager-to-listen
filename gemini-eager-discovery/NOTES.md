# Eager Discovery - Notes

Project folder: `/home/aiuser/projects/adam-podcast-app-gemini-20261223`
Date: 2026-12-23
Built for: Michael Eger (honoring Adam Curry's prompt and Michael's modifications)

## 1. How podcastindexrobot.com Was Used

`https://podcastindexrobot.com/mcp` was connected directly as a stateless Streamable HTTP MCP server using JSON-RPC 2.0 POST requests (no authentication, no API key, no global config changes, no `agy mcp add`).

Guide fetched:
```bash
curl -sS -m 15 https://podcastindexrobot.com/llms.txt
```

Direct MCP handshake and discovery requests made during exploration:
```bash
curl -sS -i -m 15 -X POST https://podcastindexrobot.com/mcp \
  -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"eager-discovery-client","version":"1.0.0"}}}'

curl -sS -m 15 -X POST https://podcastindexrobot.com/mcp \
  -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'
```

Additional direct test calls verified `search_podcasts`, `feed_tags`, `get_episodes`, `recommendations`, and `most_recommended`.

Automated seeding via `engine/seed_from_mcp.py` (using `engine/mcp_client.py`) executed **46 MCP JSON-RPC calls** (logged in `data/mcp_session_log.json`), including:
- `initialize` (returned serverInfo `Podcast Robot` v0.1.0, protocol `2025-03-26`)
- `tools/list` (29 tools available)
- `tools/call`: `start_here`
- `tools/call`: `get_podcast` for canonical seeds `920666` (Podcasting 2.0) and `41504` (No Agenda Show)
- `tools/call`: `search_podcasts` (`"Podcasting 2.0"`, `"No Agenda"`, `"Linux"`, `"open source"`, `"bitcoin"` with `value4value_only: true`, `"tech news"`)
- `tools/call`: `recommendations` for `920666` and `41504` (capturing real podroll graph edges)
- `tools/call`: `most_recommended` (`medium: "podcast"`)
- `tools/call`: `trending` (`language: "en"`)
- `tools/call`: `get_episodes` (3 latest episodes per selected show)
- `tools/call`: `feed_tags` (extracting live `<podcast:funding>`, `<podcast:value>`, `<podcast:person>`, and `<podcast:podroll>` metadata)

The Android app also includes `PodcastRobotMcpClient.kt` to call `https://podcastindexrobot.com/mcp` directly at runtime for live search/trending refreshes with no API key and no proxy.

## 2. What Was Built and File Paths

Two runnable components were built inside `/home/aiuser/projects/adam-podcast-app-gemini-20261223`:

### A. Android App (`android/`) - Jetpack Compose + Material 3 + Media3 ExoPlayer
Debug APK built at: `android/app/build/outputs/apk/debug/app-debug.apk` (21 MB)

Key files:
- `android/build.gradle`, `android/app/build.gradle`, `android/settings.gradle`, `android/gradle.properties`, `android/local.properties`
- `android/app/src/main/AndroidManifest.xml` (internet, cleartext HTTP allowed for podcast enclosures and LAN RSS)
- `android/app/src/main/assets/catalog.json`, `preferences.json`, `recommendations.xml` (bundled offline MCP-seeded data)
- `android/app/src/main/java/com/adampodcast/app/model/Models.kt`
- `android/app/src/main/java/com/adampodcast/app/data/PodcastRobotMcpClient.kt`
- `android/app/src/main/java/com/adampodcast/app/data/RssFeedParser.kt` (extracts `<podcast:funding>`, enclosures, iTunes metadata)
- `android/app/src/main/java/com/adampodcast/app/data/RssFeedGenerator.kt` (exports valid RSS 2.0 to app storage)
- `android/app/src/main/java/com/adampodcast/app/data/LocalStore.kt` (persists preferences, subscriptions, feedback, custom shows)
- `android/app/src/main/java/com/adampodcast/app/engine/RecommendationEngine.kt` (pure-CPU Kotlin ranking + feedback learner)
- `android/app/src/main/java/com/adampodcast/app/player/AudioEnhancementController.kt` (Android `LoudnessEnhancer` + `Equalizer` DSP presets: Off, Voice Boost, Loudness, De-Mud / Crisp)
- `android/app/src/main/java/com/adampodcast/app/player/PodcastPlayerManager.kt` (Media3 ExoPlayer with -15s / +30s skip, seek, error handling, DSP session binding)
- `android/app/src/main/java/com/adampodcast/app/ui/Theme.kt`
- `android/app/src/main/java/com/adampodcast/app/ui/Components.kt` (`ArtworkWithFundingOverlay` renders the big centered funding/Donate button directly on top of artwork; `ThumbsFeedbackRow`; `MiniPlayerBar`)
- `android/app/src/main/java/com/adampodcast/app/ui/AppViewModel.kt`
- `android/app/src/main/java/com/adampodcast/app/ui/DiscoverScreen.kt`
- `android/app/src/main/java/com/adampodcast/app/ui/ShowDetailScreen.kt`
- `android/app/src/main/java/com/adampodcast/app/ui/SubscriptionsScreen.kt` (includes Subscribe by RSS URL dialog and RSS export)
- `android/app/src/main/java/com/adampodcast/app/ui/PlayerScreen.kt` (large artwork with centered funding button, -15s/+30s skip, audio enhancement toggle & presets, thumbs up/down)
- `android/app/src/main/java/com/adampodcast/app/ui/PreferencesScreen.kt` (editable topics, ranking signal toggles, learned feedback weight viewer, reset votes, RSS export)
- `android/app/src/main/java/com/adampodcast/app/MainActivity.kt`
- Unit tests:
  - `android/app/src/test/java/com/adampodcast/app/RecommendationEngineTest.kt`
  - `android/app/src/test/java/com/adampodcast/app/RssFeedParserAndGeneratorTest.kt`

### B. Pure-CPU Python Recommendation Engine & Local RSS Server (`engine/`)
Zero AI/LLM runtime calls; Python standard library only.
- `engine/mcp_client.py`: stateless JSON-RPC 2.0 client for `https://podcastindexrobot.com/mcp` + ASCII sanitizer.
- `engine/seed_from_mcp.py`: queries Podcast Robot MCP and writes `data/catalog.json` and `data/mcp_session_log.json`.
- `engine/recommend.py`: deterministic CPU ranking, persistent thumbs-up/thumbs-down learning, optional `--sqlite-db` loader for local Podcast Index SQLite dumps, and valid RSS 2.0 generator (`out/recommendations.xml`).
- `engine/serve_feed.py`: optional local HTTP server serving `GET /recommendations.xml` (for mobile RSS players), `GET /` (minimal web UI with artwork funding button, skip -15s/+30s player, Web Audio Voice Boost toggle, and thumbs-up/down buttons), and `POST /api/vote`.
- `engine/test_engine.py`: Python `unittest` suite covering ranking, `maxPerShow`, feedback shifts, hiding downvoted episodes, RSS 2.0 + `<podcast:funding>` fallback, and SQLite DB loading.

### Coverage of Adam Curry's Prompt
- **Preferences-based discovery & recommendations**: seed topics, categories, seed shows, podroll graph affinity, funding/V4V bonuses, recency decay, plus live Podcast Robot MCP search/refresh.
- **Subscribe to podcasts**: one-tap Subscribe/Unsubscribe on Discover, Show Detail, Player, and Subscriptions screens, plus arbitrary RSS URL subscription.
- **Big funding/Donate button in the middle of artwork**: `ArtworkWithFundingOverlay` centers a high-contrast elevated amber button directly over the artwork whenever a show or episode has a `podcast:funding` tag. It displays the tag text verbatim (e.g. `Value 4 Value`, `Support the Show!`, `Support this Podcast`, `Amplify Your Voice`, `Patreon`) and falls back to `Donate` when the tag text is blank (demonstrated by real show `Late Night Linux Family All Episodes`, feedId `393502`).
- **Skip buttons**: `-15s` and `+30s` skip buttons in both the full Player screen and the MiniPlayerBar (plus the local web UI in `serve_feed.py`).
- **Audio enhancement toggle**: on-player Switch and preset chips (`Off`, `Voice Boost`, `Loudness`, `De-Mud / Crisp`) backed by Android `LoudnessEnhancer` and `Equalizer` attached to ExoPlayer's audio session.

### Coverage of Michael's Modifications
- **RSS feed output for mobile**: `out/recommendations.xml` (valid RSS 2.0 with audio enclosures, `itunes:*`, and `podcast:funding` tags). The Android app also exports `recommendations.xml` on-device to `filesDir/recommendations.xml`.
- **Thumbs-up / thumbs-down learning**: stored locally in `data/feedback.json` (Python) and `filesDir/feedback.json` (Android) and immediately used to re-rank shows, categories, authors, and keywords.
- **Zero AI at runtime**: both Python and Kotlin engines run purely on local CPU with no LLM/API calls.
- **Local Podcast Index DB support**: `engine/recommend.py --sqlite-db <path>` reads standard `podcasts` (and optional `episodes`) tables.
- **No embedded secrets / no proxy**: zero Podcast Index API keys or secrets anywhere; no proxy or public MCP server created.

## 3. Data Source

All podcast data in `data/catalog.json` (and bundled into Android `assets/catalog.json`) is **real live data** fetched from `https://podcastindexrobot.com/mcp` during this build:
- 19 real audio podcasts
- 57 real episodes with playable audio enclosure URLs
- 6 shows with real `podcast:funding` tags (including 1 with empty message testing the `"Donate"` fallback)
- 6 shows with Value4Value metadata
- 24 real podroll recommendation edges
- 46 MCP calls logged in `data/mcp_session_log.json`

## 4. Recommendation RSS Output

- Generated file: `out/recommendations.xml`
- Verified with Python `xml.etree.ElementTree.parse`:
  - Root element: `rss`, `version="2.0"`
  - Items: 25
  - Enclosures with valid `url`: 25/25
  - Items with `<podcast:funding>`: 10/25
  - Sample funding entries:
    - `[Podcasting 2.0] Episode 280: "Cridle Tickle"` -> `Value 4 Value` (`https://paypal.me/podcastindex`)
    - `[No Agenda Show] 1916 "The Final Episode"` -> `Support the Show!` (`https://noagendadonations.com`)
    - `[Open Source News Elements] Equity, Security, and AI: Mapping the Open Technology Frontier` -> `Amplify Your Voice` (`https://element.fm`)
- `engine/serve_feed.py` smoke test returned:
  - `GET /recommendations.xml` -> HTTP 200 (`application/rss+xml; charset=utf-8`, 42,199 bytes)
  - `GET /` -> HTTP 200 (`text/html; charset=ascii`, 34,607 bytes)

## 5. Thumbs-Up / Thumbs-Down Feedback Implementation

- Storage:
  - Python CLI / web server: `data/feedback.json` (left clean with 0 votes in repo)
  - Android app: app-private `filesDir/feedback.json`
- Scoring & learning:
  - Each vote stores `vote` (`"up"` or `"down"`), `episodeId`, `feedId`, `title`, `showTitle`, `author`, `categories`, `tokens`, and `timestamp`.
  - Learned weights are recomputed deterministically from `votes` on every update (so toggling/undoing votes is exact and idempotent):
    - Direct episode vote: `+4.0` (up) or `-12.0` / hidden when `hideDownvotedEpisodes=true` (down)
    - Show weight: `+/- 1.0` per vote, scaled by `2.5` (clamped `[-8, +8]`)
    - Category weight: `+/- 1.0` per vote, scaled by `1.2` (clamped `[-6, +6]`)
    - Author weight: `+/- 1.0` per vote, scaled by `1.5` (clamped `[-4, +4]`)
    - Title keyword tokens: `+/- 0.5` per vote, scaled by `0.45` (clamped `[-4, +4]`)
- Verified rank shift on a scratch copy of `data/feedback.json`:
  - Upvoting `[Open Source Security] Are we using tools or are tools using us with Jessica` (`64958084717`) moved it from outside the Top 12 to **#2 (score 15.60)** and lifted sibling episode `Akrites and OSERA with Brian Fox` (`64271971862`) from outside the Top 12 to **#5 (score 11.14)**.
  - Downvoting `[AI Radar Italia]` removed that episode from recommendations.

## 6. How to Run Everything

### Python recommendation engine
```bash
cd /home/aiuser/projects/adam-podcast-app-gemini-20261223

# Re-seed catalog from Podcast Robot MCP (optional; catalog.json is already seeded)
python3 engine/seed_from_mcp.py

# Generate out/recommendations.xml and print top 12
python3 engine/recommend.py generate --limit 12

# Record thumbs-up or thumbs-down and regenerate RSS
python3 engine/recommend.py vote --vote up --episode-id 64958084717
python3 engine/recommend.py vote --vote down --episode-id 65055886529

# Inspect learned weights
python3 engine/recommend.py show-weights

# Run against a local Podcast Index SQLite database dump
python3 engine/recommend.py generate --sqlite-db /path/to/podcastindex.sqlite --out out/recommendations.xml

# Run unit tests
python3 -m unittest engine/test_engine.py -v
```

### Optional local RSS + Web UI server
```bash
python3 engine/serve_feed.py --host 0.0.0.0 --port 8765
# RSS URL for mobile players: http://<5by5-lan-ip>:8765/recommendations.xml
# Web UI: http://<5by5-lan-ip>:8765/
```

### Android app build & tests
```bash
cd /home/aiuser/projects/adam-podcast-app-gemini-20261223/android
JAVA_HOME=/home/aiuser/android-studio/jbr ANDROID_HOME=/home/aiuser/Android/Sdk ./gradlew testDebugUnitTest assembleDebug --no-daemon

# Install on a connected device/emulator (when attached)
/home/aiuser/Android/Sdk/platform-tools/adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## 7. Build and Test Results

- `python3 engine/seed_from_mcp.py`: **Success** (19 shows, 57 episodes, 6 funding, 6 V4V, 24 podroll edges, 46 MCP calls)
- `python3 -m unittest engine/test_engine.py -v`: **5/5 passed** (`0.003s`)
- `python3 engine/recommend.py generate`: **Success** (`out/recommendations.xml`, 25 items, 25 enclosures, 10 with `podcast:funding`)
- `./gradlew testDebugUnitTest assembleDebug --no-daemon`: **BUILD SUCCESSFUL in 1m 9s** (42 actionable tasks)
  - APK: `android/app/build/outputs/apk/debug/app-debug.apk` (21 MB)
  - `RecommendationEngineTest`: **4/4 passed** (`0.058s`)
  - `RssFeedParserAndGeneratorTest`: **2/2 passed** (`0.015s`)
  - Minor note: Gradle printed deprecation warnings for AGP 9.x compatibility flags (`android.newDsl=false`, `android.builtInKotlin=false`, etc.) copied from `eager-to-listen` to match the installed Gradle 9.6.0 / AGP 9.4.1 cache.

## 8. Limitations and Blockers

- **No device or emulator attached**: APK built and unit-tested cleanly, but live UI/audio playback was not executed on an Android device.
- **Hardware audio DSP availability**: `LoudnessEnhancer` and `Equalizer` are wrapped safely in `runCatching`; exact effect behavior depends on device audiofx support.
- **ASCII sanitization**: Non-ASCII characters from live MCP feed descriptions were transliterated/stripped to keep all project files ASCII-only.
- **Substring topic matching**: In `recommend.py`, short topic strings like `"indie"` can occasionally match substrings inside unrelated words in descriptions (e.g., an Italian news show appeared at #10). Switching topic matching to word-boundary regexes is a simple follow-up improvement; thumbs-down feedback already handles demoting unwanted shows cleanly.
