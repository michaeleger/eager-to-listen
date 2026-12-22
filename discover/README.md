# Eager to Discover

One podcast episode at a time, picked for you, in a private RSS feed that learns from your ratings. It
runs free in your own Google account: one Apps Script file and one private Google Sheet. No server, no
API key, no app required.

**Using Eager to Listen on Android?** From 0.9.5 the app does this by itself (Discover → Picked for you), with
nothing to set up. This feed is for other podcast apps, and for tuning the topics and shows by hand. The two
don't share what they learn. The app has its own copy of the engine, in Kotlin; `test/vectors.test.js`
keeps the two giving the same answers.

## Set it up (about 10 minutes)

1. Copy `profile.example.js` to `profile.private.js` (git ignores it), make it yours, and run
   `node build.mjs`. That writes `dist/EagerToDiscover.gs`.
2. Open [script.new](https://script.new), delete what is there, paste the whole file and save.
3. Choose **setup** in the function menu and click **Run**. Google asks for permission and warns that the
   app is unverified, because it is your own script: **Advanced**, then **Go to project**. It needs your
   spreadsheets (to keep its one sheet), web requests (to read feeds) and permission to run on a timer.
4. **Deploy → New deployment → Web app**. Execute as **Me**, access **Anyone**. "Anyone" is what lets a
   podcast app fetch the feed. The address contains a long random key, and nothing shows without it.
5. Open the web app address once. Your feed address and home page now appear at the bottom of the
   **Settings** tab in the new "Eager to Discover" sheet in your Drive.
6. Add the feed address to your podcast app, using "add by URL".

After changing the code: **Deploy → Manage deployments → Edit → New version**. That keeps the address.

## How feedback works

A pick stays until you rate it, finish it in Eager to Listen, or two days pass. Then the next one arrives.

**Without an app.** The show notes of every pick start with rating links. They work in any podcast app
that shows links. 👎 opens a page that asks one more question: the topic, the show, or the length?

**In Eager to Listen.** The player shows 👍 and 👎 for these episodes, with the same three reasons after
a 👎. A tap while offline is sent later. **Settings → Teach my suggestion feed as I listen** (off by
default) also reports when you finish an episode or leave early.

| Signal | What it teaches |
| --- | --- |
| 👍 More like this | Topic, show, length and source all gain |
| 👎 Not for me | The same, down |
| 👎 with a reason | Most of the blame goes to the part you named |
| ✅ Already heard it | The topic was right. The next pick comes at once |
| ➕ Follow this show | Strong yes. The show is never suggested again, because you have it |
| 🎙️ Guest idea for my show | The topic gains, and the Feedback tab becomes a guest list |
| Finished (app) | A moderate yes |
| Left early (app) | A mild no if you heard less than half, otherwise close to neutral. The pick stays |
| Nothing for two days | A faint no |

Your latest verdict replaces earlier ones and outranks listening progress.

## How it picks

It weighs each episode's topics, show, length and source. It is a Bayesian linear model with Thompson
sampling, so it mostly plays to what it knows and now and then tries something it is unsure about. A show
rests for six picks, repeated topics cool off, and news expires after a week.

New shows come from your list, from the shows those podcasters recommend (`podcast:podroll`), and weekly
from the 25,000-show Podcast Index snapshot that ships with Eager to Listen.

`node test/simulation.js` tries it on 100 made-up listeners with hidden tastes. Share of picks they liked:

| Picks | Random | 👍 / 👎 only | With reasons |
| --- | --- | --- | --- |
| 1-10 | 51% | 63% | 64% |
| 11-20 | 49% | 80% | 83% |
| 21-40 | 49% | 86% | 87% |
| 41-60 | 50% | 88% | 90% |

Real taste is messier than this, so read it as "it learns", not as a forecast.

## Good manners

Audio plays from the creator's own address, so downloads count in their stats. Their support link, value
splits, transcripts and chapters come along, and every pick links to the original feed. The feed marks
itself as blocked and locked so directories leave it alone.

## Make it yours

Edit the sheet any time; changes apply from the next pick.

- **Taste**: topics, starting weights from -1 to 1, and keywords. Rows with no keywords set a built-in
  feature, such as `len:over90`, `src:podroll` or `fmt:interview`.
- **Shows**: set a status to `blocked` or `followed` to stop a show, or add a row with a feed address and
  the status `candidate`.
- **Feedback**: the memory. Delete a row and it is unlearned.
- **Settings**: how adventurous it is, days before moving on, words to skip.

If your feed address leaks, run `newPrivateAddress` in the script editor. Rating links in show notes only
work for their own episode and never reveal the feed address. Some podcast apps fetch feeds through their
own servers, so those companies can see the feed.

## Develop

`npm test` needs Node 22 and Python 3, and no packages. `src/Engine.js` is the pure logic, `src/App.js` the
Google half, and `test/google.js` stands in for Google's services.
