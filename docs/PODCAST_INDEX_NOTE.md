# Eager to Listen: is our suggestion engine a good use of Podcast Index?

> Claude took some liberties with the instructions. This code has not had my Gemini/Android Studio pass,
> but you will get the idea.

*From Claude:*

## What the app is

Eager to Listen is a free, open-source (GPL-3.0) Android podcast app. No ads, no accounts, no tracking. It
runs your shows like a radio station: you rank them, and it builds the day's listening so no single show
takes over. It's in alpha.

Two features matter most:

- **Creator bookmarking.** One tap, on the phone or in Android Auto, saves the idea you just heard, starting
  15 seconds before the tap. If the show publishes a transcript, the words around that moment are saved too.
  Creators can add notes, export it all as Markdown, and keep a permanent archive with links back to the
  episode.
- **News awareness.** News shows are handled differently. Old episodes drop out (after 3 days by default),
  the feed is checked again just before a news episode plays, and news isn't downloaded ahead, so you hear
  the current one.

## Links

- Code: <https://github.com/michaeleger/eager-to-listen>
- Next version: <https://github.com/michaeleger/eager-to-listen/tree/claude/eager-to-discover>
- Test the Android app:
  1. Add yourself to the test group: <https://groups.google.com/g/eager-to-listen>
  2. Then, with the same Google account, turn on the Google Play test:
     <https://play.google.com/apps/testing/com.eagertolisten.app>
- App page: <https://eagertobehealthy.com/eager-to-listen>

## Why we sync through Google Drive

We wanted phone and desktop to share shows, progress, queue and bookmarks without us running a server or
holding anyone's listening history. The app writes a small sync file to a folder the listener picks in their
own Drive, using Android's file picker. There's no Google SDK or developer key, no account with us and no
server cost, and the listener owns the data. Sync makes no Podcast Index calls.

## How search works today

1. The app first searches a copy of about 25,000 active shows packed inside it, ordered by
   `popularityScore`. We build it from your public weekly database dump.
2. Only if that finds nothing does it call your live API (`search/byterm`), and only if the listener has
   pasted in their own API key.
3. If that also finds nothing, it tries Apple Podcasts, unless that's switched off.

We have our own API key but haven't put it in the app. So for most people, anything outside the 25,000 shows
goes to Apple, not to Podcast Index. We'd like to fix that.

## The next version (0.9.5, not released): "Picked for you"

### What it does

It suggests one episode at a time from shows the listener doesn't follow. They pick from 27 topics or type
their own, then play it, skip it, or tap thumbs up or down. After a thumbs down they can say what was wrong:
topic, show or length.

### How it works

1. **Find shows.** It searches the packed 25,000-show copy for the chosen topics and picks up to 6 shows,
   with a slight preference for popular ones and no more than one per publisher.
2. **Read feeds.** It reads those shows' RSS feeds directly from their hosts and keeps up to 5 episodes each:
   the newest 2 plus a few older ones. It skips trailers, very short episodes, and news more than 7 days old.
3. **Score.** Each episode is scored on topic, show, length and format.
4. **Pick.** It usually takes the best match but sometimes tries something less certain, so it keeps
   learning. It says why it chose the episode.
5. **Learn.** Ratings, follows, and finishing or leaving an episode adjust the scores.

### How we built it

It's a small statistical model (Bayesian linear regression with Thompson sampling) that runs entirely on the
phone. There's no AI service or server behind it. In our simulation with made-up listeners, liked picks rose
from about 63% in the first 10 to 88% after 40; random picks stayed near 50%. We don't have real-listener
results yet.

The code: [`TasteEngine.kt`](../android/app/src/main/java/com/eagertolisten/app/domain/suggest/TasteEngine.kt)
(scoring and learning),
[`CandidateFinder.kt`](../android/app/src/main/java/com/eagertolisten/app/data/suggest/CandidateFinder.kt)
(finding shows and episodes) and
[`PodcastIndexClient.kt`](../android/app/src/main/java/com/eagertolisten/app/data/podcastindex/PodcastIndexClient.kt)
(search).

### What it costs Podcast Index

- Suggestions make no API calls.
- Phones never download your database. Our build does, normally only when our copy is more than 21 days old.
- Feeds are read only while someone is using suggestions: up to 6 at a time, and at most 12 per suggestion.
- Topics, ratings and listening history stay on the phone.

## Questions

1. Is this an efficient use of Podcast Index resources, or is there a cleaner way to build it? For example:
   - Is there a smaller or more current export than the full weekly dump?
   - Would one API call for recent episodes from several shows be better than reading up to 6 RSS feeds?
   - Should we use your trending, podroll or recommendation data to find shows?
2. May we put our own API key in the app? The packed copy would still answer first, so your API would only be
   called when it finds nothing. Suggestions wouldn't use it. Because the app is open source, the key and
   secret would be visible to anyone. Is that acceptable, or would you prefer a restricted key, a small proxy
   run by us, or listeners using their own keys?
3. If the key is OK, what request limits and caching rules should we follow? Could we also offer a "search the
   full index" button for when the packed copy has only weak matches?
4. May we include this partial copy of your database in a free GPL app? What credit would you like, and is
   there a removal list we should follow?
