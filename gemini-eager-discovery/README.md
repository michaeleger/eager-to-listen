# Eager Discovery

Local, pure-CPU podcast discovery engine, RSS 2.0 recommendation feed generator, and Jetpack Compose Android podcast player seeded from Podcast Robot MCP (`https://podcastindexrobot.com/mcp`) with zero API keys and zero AI at runtime.

See [NOTES.md](NOTES.md) for full details on MCP calls, architecture, verification, and limitations.

## Quick Start

### Python Recommendation Engine
```bash
python3 engine/recommend.py generate --limit 12
python3 engine/recommend.py vote --vote up --episode-id 64958084717
python3 -m unittest engine/test_engine.py -v
```

Output RSS 2.0 feed: `out/recommendations.xml`

### Optional Local RSS + Web UI Server
```bash
python3 engine/serve_feed.py --host 0.0.0.0 --port 8765
```

### Android App (Debug APK)
Built artifact: `android/app/build/outputs/apk/debug/app-debug.apk`

```bash
cd android
JAVA_HOME=/home/aiuser/android-studio/jbr ANDROID_HOME=/home/aiuser/Android/Sdk ./gradlew testDebugUnitTest assembleDebug --no-daemon
```

## Features
- Preference-based CPU discovery and podroll graph ranking (no AI at runtime)
- Direct Podcast Robot MCP client (`https://podcastindexrobot.com/mcp`, no API key)
- Optional local Podcast Index SQLite DB input (`--sqlite-db`)
- Valid RSS 2.0 recommendation output (`out/recommendations.xml`) for mobile players
- Thumbs-up / thumbs-down feedback stored locally and used to re-rank subsequent runs
- Subscribe / unsubscribe and add custom RSS feed URLs
- Large centered funding / "Donate" button right in the middle of artwork when a show has a `podcast:funding` tag
- Skip back (`-15s`) and skip forward (`+30s`) controls
- Toggleable audio enhancement DSP (`LoudnessEnhancer` + `Equalizer` presets: Off, Voice Boost, Loudness, De-Mud / Crisp)
