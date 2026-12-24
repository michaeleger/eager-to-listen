"""Lightweight local HTTP server for recommendations.xml and web feedback UI.

Serves:
  GET  /recommendations.xml  -> Valid RSS 2.0 feed for mobile podcast players
  GET  /                     -> Interactive HTML UI with artwork funding button,
                                skip -15s/+30s player, and thumbs up/down voting
  POST /api/vote             -> Records feedback into data/feedback.json and
                                regenerates out/recommendations.xml
"""

import argparse
import html
import http.server
import json
import pathlib
import sys
import urllib.parse

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import recommend  # noqa: E402
from mcp_client import to_ascii  # noqa: E402


def render_html(ranked, feedback, host_url):
    rss_url = f"{host_url}/recommendations.xml"
    vote_map = {}
    for v in feedback.get("votes", []):
        if v.get("episodeId") is not None:
            vote_map[int(v["episodeId"])] = v.get("vote")

    cards = []
    for idx, item in enumerate(ranked, start=1):
        ep = item["episode"]
        show = item["show"]
        funding = ep.get("funding") or show.get("funding")
        img = html.escape(ep.get("image") or show.get("image") or "")
        title = html.escape(to_ascii(ep.get("title") or ""))
        show_title = html.escape(to_ascii(show.get("title") or ""))
        audio_url = html.escape(to_ascii(ep.get("audioUrl") or ""))
        reasons = html.escape(", ".join(item.get("reasons") or []))
        ep_id = int(ep["episodeId"])
        feed_id = int(show["feedId"])
        cur_vote = vote_map.get(ep_id, "")
        up_cls = "active-up" if cur_vote == "up" else ""
        dn_cls = "active-dn" if cur_vote == "down" else ""

        donate_html = ""
        if isinstance(funding, dict) and funding.get("url"):
            f_url = html.escape(to_ascii(funding["url"]))
            f_txt = html.escape(recommend.funding_label(funding))
            donate_html = f'<a class="donate-btn" href="{f_url}" target="_blank" rel="noopener">{f_txt}</a>'

        art_html = f'<img src="{img}" alt="{show_title}" loading="lazy" />' if img else '<div class="art-ph">PODCAST</div>'
        cards.append(f"""
        <article class="card">
          <div class="art-wrap">
            {art_html}
            {donate_html}
          </div>
          <div class="body">
            <div class="meta">#{idx} | Score {item['score']:.2f} | {show_title}</div>
            <h2>{title}</h2>
            <p class="reasons">{reasons}</p>
            <div class="controls">
              <button onclick="playEp('{audio_url}', '{title} ({show_title})', {ep_id})">Play</button>
              <button class="vote-btn {up_cls}" onclick="vote('up', {ep_id}, {feed_id})">Thumbs Up</button>
              <button class="vote-btn {dn_cls}" onclick="vote('down', {ep_id}, {feed_id})">Thumbs Down</button>
            </div>
          </div>
        </article>
        """)

    cards_html = "\n".join(cards)
    vote_count = len(feedback.get("votes", []))
    return f"""<!doctype html>
<html lang="en">
<head>
<meta charset="ascii" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<title>Eager Discovery - Local Podcast Recommendations</title>
<style>
  body {{ font-family: system-ui, sans-serif; background: #101418; color: #eef2f5; margin: 0; padding: 16px 16px 140px; }}
  header {{ max-width: 900px; margin: 0 auto 18px; display: flex; flex-wrap: wrap; justify-content: space-between; align-items: center; gap: 10px; }}
  a.rss {{ background: #f59e0b; color: #111; padding: 8px 14px; border-radius: 8px; text-decoration: none; font-weight: 700; }}
  .grid {{ max-width: 900px; margin: 0 auto; display: grid; gap: 14px; }}
  .card {{ background: #1a2128; border: 1px solid #2b3540; border-radius: 12px; display: flex; gap: 14px; padding: 12px; align-items: center; }}
  .art-wrap {{ position: relative; width: 150px; height: 150px; flex-shrink: 0; border-radius: 10px; overflow: hidden; background: #222b34; }}
  .art-wrap img {{ width: 100%; height: 100%; object-fit: cover; display: block; }}
  .art-ph {{ width: 100%; height: 100%; display: flex; align-items: center; justify-content: center; color: #8aa; font-weight: 700; }}
  .donate-btn {{ position: absolute; top: 50%; left: 50%; transform: translate(-50%, -50%); background: rgba(245, 158, 11, 0.96); color: #111; padding: 10px 14px; border-radius: 10px; font-weight: 800; font-size: 13px; text-decoration: none; text-align: center; box-shadow: 0 4px 16px rgba(0,0,0,0.55); max-width: 90%; }}
  .body {{ flex: 1; min-width: 0; }}
  .meta {{ color: #9db0c2; font-size: 12px; margin-bottom: 4px; }}
  h2 {{ margin: 0 0 6px; font-size: 17px; }}
  .reasons {{ margin: 0 0 10px; color: #b7c6d4; font-size: 13px; }}
  .controls {{ display: flex; flex-wrap: wrap; gap: 8px; }}
  button {{ background: #283440; color: #eef2f5; border: 1px solid #3c4b5c; border-radius: 8px; padding: 7px 12px; cursor: pointer; font-weight: 600; }}
  button:hover {{ background: #344352; }}
  button.active-up {{ background: #16a34a; border-color: #22c55e; }}
  button.active-dn {{ background: #dc2626; border-color: #ef4444; }}
  .player {{ position: fixed; left: 0; right: 0; bottom: 0; background: #141a20; border-top: 1px solid #2b3540; padding: 10px 16px; }}
  .player-inner {{ max-width: 900px; margin: 0 auto; display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }}
  audio {{ flex: 1; min-width: 220px; }}
  @media (max-width: 600px) {{ .card {{ flex-direction: column; align-items: stretch; }} .art-wrap {{ width: 100%; height: 220px; }} }}
</style>
</head>
<body>
  <header>
    <div>
      <h1 style="margin:0;font-size:22px;">Eager Discovery</h1>
      <div style="color:#9db0c2;font-size:13px;">Pure-CPU recommendations | {len(ranked)} items | {vote_count} saved votes</div>
    </div>
    <a class="rss" href="{html.escape(rss_url)}">Subscribe RSS: /recommendations.xml</a>
  </header>
  <main class="grid">{cards_html}</main>
  <div class="player">
    <div class="player-inner">
      <div id="now" style="font-size:13px;font-weight:600;min-width:160px;">Ready to play</div>
      <audio id="aud" controls preload="none"></audio>
      <button onclick="skip(-15)">-15s</button>
      <button onclick="skip(30)">+30s</button>
      <button id="enhBtn" onclick="toggleEnh()">Voice Boost: OFF</button>
    </div>
  </div>
<script>
const aud = document.getElementById('aud');
let ctx = null, src = null, filter = null, comp = null, enhOn = false;
function playEp(url, label) {{
  aud.src = url;
  aud.play().catch(()=>{{}});
  document.getElementById('now').textContent = label;
}}
function skip(sec) {{
  if (aud.src) aud.currentTime = Math.max(0, aud.currentTime + sec);
}}
function toggleEnh() {{
  if (!ctx) {{
    ctx = new (window.AudioContext || window.webkitAudioContext)();
    src = ctx.createMediaElementSource(aud);
    filter = ctx.createBiquadFilter();
    filter.type = 'peaking';
    filter.frequency.value = 2200;
    filter.Q.value = 1.0;
    comp = ctx.createDynamicsCompressor();
    src.connect(filter);
    filter.connect(comp);
    comp.connect(ctx.destination);
  }}
  enhOn = !enhOn;
  filter.gain.value = enhOn ? 5 : 0;
  comp.threshold.value = enhOn ? -24 : 0;
  comp.ratio.value = enhOn ? 4 : 1;
  document.getElementById('enhBtn').textContent = 'Voice Boost: ' + (enhOn ? 'ON' : 'OFF');
}}
async function vote(dir, epId, feedId) {{
  const res = await fetch('/api/vote', {{
    method: 'POST',
    headers: {{'Content-Type': 'application/json'}},
    body: JSON.stringify({{vote: dir, episodeId: epId, feedId: feedId}})
  }});
  if (res.ok) location.reload();
}}
</script>
</body>
</html>
"""


def make_handler(catalog_path, prefs_path, feedback_path, out_path, bind_url):
    class Handler(http.server.BaseHTTPRequestHandler):
        def _send(self, code, content_type, data_bytes):
            self.send_response(code)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(data_bytes)))
            self.end_headers()
            self.wfile.write(data_bytes)

        def do_GET(self):
            parsed = urllib.parse.urlparse(self.path)
            if parsed.path == "/recommendations.xml":
                prefs = recommend.load_json(prefs_path) or {}
                fb = recommend.load_feedback(feedback_path)
                catalog = recommend.load_catalog(catalog_path)
                ranked = recommend.rank_recommendations(catalog, prefs, fb)
                recommend.write_recommendations_rss(ranked, prefs, out_path)
                body = pathlib.Path(out_path).read_bytes()
                self._send(200, "application/rss+xml; charset=utf-8", body)
                return
            if parsed.path in ("/", "/index.html"):
                prefs = recommend.load_json(prefs_path) or {}
                fb = recommend.load_feedback(feedback_path)
                catalog = recommend.load_catalog(catalog_path)
                ranked = recommend.rank_recommendations(catalog, prefs, fb)
                page = render_html(ranked, fb, bind_url)
                self._send(200, "text/html; charset=ascii", page.encode("ascii", "ignore"))
                return
            self._send(404, "text/plain; charset=ascii", b"Not Found\n")

        def do_POST(self):
            parsed = urllib.parse.urlparse(self.path)
            if parsed.path == "/api/vote":
                length = int(self.headers.get("Content-Length", "0"))
                raw = self.rfile.read(length).decode("utf-8", errors="replace")
                try:
                    payload = json.loads(raw)
                    vote_dir = payload.get("vote")
                    ep_id = payload.get("episodeId")
                    feed_id = payload.get("feedId")
                    prefs = recommend.load_json(prefs_path) or {}
                    fb = recommend.load_feedback(feedback_path)
                    catalog = recommend.load_catalog(catalog_path)
                    fb, entry = recommend.record_vote(fb, catalog, vote_dir, episode_id=ep_id, feed_id=feed_id)
                    recommend.save_json_ascii(feedback_path, fb)
                    ranked = recommend.rank_recommendations(catalog, prefs, fb)
                    recommend.write_recommendations_rss(ranked, prefs, out_path)
                    resp = json.dumps({"ok": True, "vote": entry, "itemCount": len(ranked)}).encode("ascii")
                    self._send(200, "application/json", resp)
                except Exception as exc:
                    err = json.dumps({"ok": False, "error": to_ascii(str(exc))}).encode("ascii")
                    self._send(400, "application/json", err)
                return
            self._send(404, "text/plain; charset=ascii", b"Not Found\n")

        def log_message(self, fmt, *args):
            print(f"[serve_feed] {fmt % args}")

    return Handler


def main():
    parser = argparse.ArgumentParser(description="Serve recommendations.xml and feedback UI locally")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--catalog", default=str(recommend.DEFAULT_CATALOG))
    parser.add_argument("--prefs", default=str(recommend.DEFAULT_PREFS))
    parser.add_argument("--feedback", default=str(recommend.DEFAULT_FEEDBACK))
    parser.add_argument("--out", default=str(recommend.DEFAULT_OUT))
    args = parser.parse_args()

    bind_url = f"http://{args.host}:{args.port}"
    handler = make_handler(args.catalog, args.prefs, args.feedback, args.out, bind_url)
    server = http.server.ThreadingHTTPServer((args.host, args.port), handler)
    print(f"Serving Eager Discovery at {bind_url}/")
    print(f"RSS feed URL: {bind_url}/recommendations.xml")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nShutting down.")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
