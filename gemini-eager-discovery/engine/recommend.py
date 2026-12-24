"""Pure-CPU, zero-AI podcast recommendation engine and RSS 2.0 generator.

Supports:
  - Seeded JSON catalog (data/catalog.json) from Podcast Robot MCP
  - Optional local Podcast Index SQLite database (--sqlite-db)
  - Persistent thumbs-up / thumbs-down feedback learning (data/feedback.json)
  - Valid RSS 2.0 + iTunes + Podcasting 2.0 XML output (out/recommendations.xml)
"""

import argparse
import datetime
import email.utils
import json
import math
import pathlib
import re
import sqlite3
import sys
import xml.etree.ElementTree as ET

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from mcp_client import to_ascii  # noqa: E402

DEFAULT_CATALOG = ROOT / "data" / "catalog.json"
DEFAULT_PREFS = ROOT / "data" / "preferences.json"
DEFAULT_FEEDBACK = ROOT / "data" / "feedback.json"
DEFAULT_OUT = ROOT / "out" / "recommendations.xml"

STOPWORDS = {
    "the", "and", "for", "with", "that", "this", "from", "are", "was", "were",
    "have", "has", "had", "not", "but", "you", "your", "our", "out", "all",
    "can", "will", "just", "about", "into", "more", "what", "when", "where",
    "who", "how", "why", "its", "their", "they", "them", "been", "being",
    "also", "than", "then", "now", "one", "two", "new", "episode", "show",
    "podcast", "week", "today", "part", "live", "full", "notes", "https", "http",
    "www", "com", "org", "net", "mp3", "audio", "xml", "feed",
}

NS_ITUNES = "http://www.itunes.com/dtds/podcast-1.0.dtd"
NS_PODCAST = "https://podcastindex.org/namespace/1.0"
NS_ATOM = "http://www.w3.org/2005/Atom"

ET.register_namespace("itunes", NS_ITUNES)
ET.register_namespace("podcast", NS_PODCAST)
ET.register_namespace("atom", NS_ATOM)


def tokenize(text):
    """Extract lowercase ASCII tokens of length >= 3 excluding stopwords."""
    clean = str(to_ascii(text or "")).lower()
    raw = re.findall(r"[a-z0-9]{3,}", clean)
    seen = set()
    out = []
    for tok in raw:
        if tok in STOPWORDS or tok.isdigit():
            continue
        if tok not in seen:
            seen.add(tok)
            out.append(tok)
    return out


def parse_iso_timestamp(value):
    """Parse ISO-8601 or RFC-2822 timestamp string to UTC epoch seconds."""
    if not value:
        return None
    text = str(value).strip()
    try:
        dt = datetime.datetime.fromisoformat(text.replace("Z", "+00:00"))
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=datetime.timezone.utc)
        return dt.timestamp()
    except ValueError:
        pass
    try:
        dt = email.utils.parsedate_to_datetime(text)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=datetime.timezone.utc)
        return dt.timestamp()
    except Exception:
        return None


def format_rfc2822(epoch_sec=None):
    """Format epoch seconds as RFC-2822 UTC date string."""
    if epoch_sec is None:
        dt = datetime.datetime.now(datetime.timezone.utc)
    else:
        dt = datetime.datetime.fromtimestamp(epoch_sec, tz=datetime.timezone.utc)
    return email.utils.format_datetime(dt, usegmt=True)


def format_duration(seconds):
    """Format duration in seconds as HH:MM:SS or MM:SS."""
    try:
        total = max(0, int(seconds or 0))
    except (TypeError, ValueError):
        return ""
    if total == 0:
        return ""
    h, rem = divmod(total, 3600)
    m, s = divmod(rem, 60)
    if h > 0:
        return f"{h:02d}:{m:02d}:{s:02d}"
    return f"{m:02d}:{s:02d}"


def load_json(path, default=None):
    p = pathlib.Path(path)
    if not p.exists():
        return default
    return json.loads(p.read_text(encoding="utf-8"))


def save_json_ascii(path, obj):
    p = pathlib.Path(path)
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps(to_ascii(obj), indent=2, ensure_ascii=True) + "\n", encoding="ascii")


def load_catalog(catalog_path=DEFAULT_CATALOG):
    data = load_json(catalog_path)
    if not data:
        raise FileNotFoundError(f"Catalog file not found: {catalog_path}")
    return data


def load_catalog_from_sqlite(sqlite_path, limit_shows=200):
    """Load shows (and episodes if present) from a local Podcast Index SQLite DB.

    Compatible with standard Podcast Index dump schemas (podcasts table) as well
    as simplified local subsets that include an optional episodes table.
    """
    p = pathlib.Path(sqlite_path)
    if not p.exists():
        raise FileNotFoundError(f"SQLite DB not found: {sqlite_path}")

    conn = sqlite3.connect(str(p))
    conn.row_factory = sqlite3.Row
    try:
        tables = {
            r[0].lower()
            for r in conn.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()
        }
        if "podcasts" not in tables:
            raise ValueError(f"SQLite DB missing 'podcasts' table (found: {sorted(tables)})")

        pcols = {r[1].lower() for r in conn.execute("PRAGMA table_info(podcasts)").fetchall()}

        def pick(row, *names, default=""):
            for n in names:
                if n.lower() in pcols and row[n] is not None:
                    return row[n]
            return default

        order_col = "popularity" if "popularity" in pcols else (
            "newestItemPubdate" if "newestitempubdate" in pcols else "id"
        )
        where_parts = []
        if "dead" in pcols:
            where_parts.append("dead = 0")
        if "url" in pcols:
            where_parts.append("url IS NOT NULL AND url != ''")
        where_sql = ("WHERE " + " AND ".join(where_parts)) if where_parts else ""

        rows = conn.execute(
            f"SELECT * FROM podcasts {where_sql} ORDER BY {order_col} DESC LIMIT ?",
            (int(limit_shows),),
        ).fetchall()

        shows = []
        show_map = {}
        for r in rows:
            fid = int(pick(r, "id", "feedId", default=0))
            if fid <= 0:
                continue
            cats = []
            for cname in ("category1", "category2", "category3", "categories"):
                if cname in pcols and r[cname]:
                    val = str(r[cname]).strip()
                    if val.startswith("["):
                        try:
                            parsed = json.loads(val)
                            if isinstance(parsed, list):
                                cats.extend([str(c) for c in parsed if c])
                                continue
                        except Exception:
                            pass
                    for part in val.split(","):
                        pt = part.strip()
                        if pt and pt not in cats:
                            cats.append(pt)
            funding = None
            f_url = str(pick(r, "fundingUrl", "funding_url", default="")).strip()
            f_msg = str(pick(r, "fundingMessage", "funding_message", default="")).strip()
            if f_url.startswith("http://") or f_url.startswith("https://"):
                funding = {"url": to_ascii(f_url), "message": to_ascii(f_msg)}
            pop_val = pick(r, "popularity", default=0)
            try:
                popularity = int(pop_val or 0)
            except (TypeError, ValueError):
                popularity = 0
            show = {
                "feedId": fid,
                "podcastGuid": to_ascii(str(pick(r, "podcastGuid", "guid", default=""))),
                "title": to_ascii(str(pick(r, "title", default=f"Feed {fid}"))),
                "author": to_ascii(str(pick(r, "itunesAuthor", "author", default=""))),
                "feedUrl": to_ascii(str(pick(r, "url", "feedUrl", default=""))),
                "link": to_ascii(str(pick(r, "link", default=""))),
                "description": to_ascii(str(pick(r, "description", default=""))),
                "image": to_ascii(str(pick(r, "imageUrl", "image", default=""))),
                "language": to_ascii(str(pick(r, "language", default="en"))).lower(),
                "medium": "podcast",
                "categories": [to_ascii(c) for c in cats],
                "popularity": popularity,
                "funding": funding,
                "hasValue": bool(pick(r, "hasValue", "value", default=0)),
                "recommendsFeedIds": [],
                "recommendedByFeedIds": [],
            }
            shows.append(show)
            show_map[fid] = show

        episodes = []
        if "episodes" in tables:
            ecols = {r[1].lower() for r in conn.execute("PRAGMA table_info(episodes)").fetchall()}
            if show_map:
                placeholders = ",".join("?" for _ in show_map)
                fk_col = "feedId" if "feedid" in ecols else "feed_id"
                ep_rows = conn.execute(
                    f"SELECT * FROM episodes WHERE {fk_col} IN ({placeholders}) LIMIT ?",
                    list(show_map.keys()) + [int(limit_shows) * 3],
                ).fetchall()
                for er in ep_rows:
                    def epick(*names, default=""):
                        for n in names:
                            if n.lower() in ecols and er[n] is not None:
                                return er[n]
                        return default
                    fid = int(epick("feedId", "feed_id", default=0))
                    show = show_map.get(fid)
                    if not show:
                        continue
                    encl = str(epick("enclosureUrl", "audioUrl", default="")).strip()
                    if not encl:
                        continue
                    pub_raw = epick("datePublished", "published", default="")
                    if isinstance(pub_raw, (int, float)) and pub_raw > 0:
                        pub_iso = datetime.datetime.fromtimestamp(
                            float(pub_raw), tz=datetime.timezone.utc
                        ).strftime("%Y-%m-%dT%H:%M:%SZ")
                    else:
                        pub_iso = to_ascii(str(pub_raw))
                    episodes.append({
                        "episodeId": int(epick("id", "episodeId", default=0)),
                        "guid": to_ascii(str(epick("guid", default=""))),
                        "feedId": fid,
                        "showTitle": show["title"],
                        "showAuthor": show["author"],
                        "showImage": show["image"],
                        "title": to_ascii(str(epick("title", default="Untitled Episode"))),
                        "description": to_ascii(str(epick("description", default=""))),
                        "published": pub_iso,
                        "durationSec": int(epick("duration", "durationSec", default=0) or 0),
                        "audioUrl": to_ascii(encl),
                        "audioType": to_ascii(str(epick("enclosureType", "audioType", default="audio/mpeg"))),
                        "audioLength": int(epick("enclosureLength", "audioLength", default=0) or 0),
                        "image": to_ascii(str(epick("image", default="")) or show["image"]),
                        "link": to_ascii(str(epick("link", default="")) or show["link"]),
                        "funding": show.get("funding"),
                    })
        else:
            # Synthesize show-level placeholder items if only podcasts table exists
            for show in shows:
                episodes.append({
                    "episodeId": show["feedId"],
                    "guid": f"feed-{show['feedId']}",
                    "feedId": show["feedId"],
                    "showTitle": show["title"],
                    "showAuthor": show["author"],
                    "showImage": show["image"],
                    "title": f"{show['title']} (Subscribe via RSS)",
                    "description": show["description"],
                    "published": "",
                    "durationSec": 0,
                    "audioUrl": show["feedUrl"],
                    "audioType": "application/rss+xml",
                    "audioLength": 0,
                    "image": show["image"],
                    "link": show["link"] or show["feedUrl"],
                    "funding": show.get("funding"),
                })

        return {
            "version": 1,
            "source": {"name": "Local Podcast Index SQLite DB", "path": to_ascii(str(p))},
            "shows": shows,
            "episodes": episodes,
            "podrollEdges": [],
        }
    finally:
        conn.close()


def empty_feedback():
    return {
        "version": 1,
        "votes": [],
        "learnedWeights": {
            "shows": {},
            "categories": {},
            "authors": {},
            "tokens": {},
        },
    }


def load_feedback(path=DEFAULT_FEEDBACK):
    data = load_json(path)
    if not isinstance(data, dict):
        return empty_feedback()
    data.setdefault("version", 1)
    data.setdefault("votes", [])
    data.setdefault("learnedWeights", {"shows": {}, "categories": {}, "authors": {}, "tokens": {}})
    for k in ("shows", "categories", "authors", "tokens"):
        data["learnedWeights"].setdefault(k, {})
    return data


def recompute_weights(feedback):
    """Deterministically recompute learnedWeights from votes list."""
    shows = {}
    categories = {}
    authors = {}
    tokens = {}

    for v in feedback.get("votes", []):
        direction = 1.0 if v.get("vote") == "up" else (-1.0 if v.get("vote") == "down" else 0.0)
        if direction == 0.0:
            continue
        fid = v.get("feedId")
        if fid is not None:
            key = str(fid)
            shows[key] = round(shows.get(key, 0.0) + direction, 3)
        for cat in v.get("categories") or []:
            ck = str(to_ascii(cat)).strip().lower()
            if ck:
                categories[ck] = round(categories.get(ck, 0.0) + direction, 3)
        author = str(to_ascii(v.get("author") or "")).strip().lower()
        if author:
            authors[author] = round(authors.get(author, 0.0) + direction, 3)
        for tok in v.get("tokens") or []:
            tk = str(to_ascii(tok)).strip().lower()
            if tk:
                tokens[tk] = round(tokens.get(tk, 0.0) + 0.5 * direction, 3)

    feedback["learnedWeights"] = {
        "shows": shows,
        "categories": categories,
        "authors": authors,
        "tokens": tokens,
    }
    return feedback


def record_vote(feedback, catalog, vote, episode_id=None, feed_id=None):
    """Record or update a thumbs-up/thumbs-down vote and recompute weights."""
    if vote not in ("up", "down"):
        raise ValueError(f"vote must be 'up' or 'down', got {vote!r}")

    shows_by_id = {int(s["feedId"]): s for s in catalog.get("shows", [])}
    ep_match = None
    if episode_id is not None:
        ep_id_int = int(episode_id)
        for ep in catalog.get("episodes", []):
            if int(ep.get("episodeId", -1)) == ep_id_int:
                ep_match = ep
                break

    if ep_match is None and feed_id is None:
        raise ValueError(f"Episode {episode_id} not found in catalog and no --feed-id supplied.")

    resolved_feed_id = int(ep_match["feedId"]) if ep_match else int(feed_id)
    show = shows_by_id.get(resolved_feed_id, {})
    title = ep_match["title"] if ep_match else show.get("title", f"Feed {resolved_feed_id}")
    show_title = show.get("title", ep_match.get("showTitle", "") if ep_match else "")
    author = show.get("author", ep_match.get("showAuthor", "") if ep_match else "")
    categories = list(show.get("categories") or [])
    tokens = tokenize(f"{title} {show_title}")[:12]
    now_iso = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")

    resolved_ep_id = int(ep_match["episodeId"]) if ep_match else None
    entry = to_ascii({
        "vote": vote,
        "episodeId": resolved_ep_id,
        "feedId": resolved_feed_id,
        "title": title,
        "showTitle": show_title,
        "author": author,
        "categories": categories,
        "tokens": tokens,
        "timestamp": now_iso,
    })

    # Replace existing vote for the same episode (or same show if show-level vote)
    new_votes = []
    for existing in feedback.get("votes", []):
        if resolved_ep_id is not None and existing.get("episodeId") == resolved_ep_id:
            continue
        if resolved_ep_id is None and existing.get("episodeId") is None and existing.get("feedId") == resolved_feed_id:
            continue
        new_votes.append(existing)
    new_votes.append(entry)
    feedback["votes"] = new_votes
    return recompute_weights(feedback), entry


def build_podroll_index(catalog, seed_feed_ids):
    """Build sets of shows recommended by or recommending seed shows."""
    seeds = {int(x) for x in seed_feed_ids}
    recommended_by_seeds = set()
    recommends_seeds = set()

    for edge in catalog.get("podrollEdges", []):
        src = int(edge.get("fromFeedId", -1))
        dst = int(edge.get("toFeedId", -1))
        if src in seeds and dst not in seeds:
            recommended_by_seeds.add(dst)
        if dst in seeds and src not in seeds:
            recommends_seeds.add(src)

    for show in catalog.get("shows", []):
        fid = int(show["feedId"])
        for dst in show.get("recommendsFeedIds") or []:
            dst_i = int(dst)
            if fid in seeds and dst_i not in seeds:
                recommended_by_seeds.add(dst_i)
            if dst_i in seeds and fid not in seeds:
                recommends_seeds.add(fid)

    return seeds, recommended_by_seeds, recommends_seeds


def _clamp(val, lo, hi):
    return max(lo, min(hi, val))


def score_episode(episode, show, prefs, feedback, podroll_index, now_ts=None):
    """Score a single episode deterministically on CPU with full breakdown."""
    if now_ts is None:
        now_ts = datetime.datetime.now(datetime.timezone.utc).timestamp()

    seeds, rec_by_seeds, rec_seeds = podroll_index
    fid = int(show["feedId"])
    ep_id = int(episode.get("episodeId", 0))

    title_text = f"{episode.get('title', '')} {show.get('title', '')}".lower()
    cat_text = " ".join(show.get("categories") or []).lower()
    desc_text = f"{episode.get('description', '')} {show.get('description', '')}".lower()

    reasons = []

    # 1. Topic and category affinity
    topic_score = 0.0
    matched_topics = []
    for topic in prefs.get("topics") or []:
        t = str(topic).strip().lower()
        if not t:
            continue
        if t in title_text or t in cat_text:
            topic_score += 1.6
            matched_topics.append(t)
        elif t in desc_text:
            topic_score += 0.9
            matched_topics.append(t)
    topic_score = min(topic_score, 6.0)
    if matched_topics:
        reasons.append("topics: " + ", ".join(matched_topics[:3]))

    pref_cats = {str(c).strip().lower() for c in (prefs.get("preferredCategories") or [])}
    matched_cats = []
    for c in show.get("categories") or []:
        cl = str(c).strip().lower()
        if cl in pref_cats:
            topic_score += 1.2
            matched_cats.append(str(c))
    if matched_cats:
        reasons.append("category: " + ", ".join(matched_cats[:2]))

    # 2. Podroll graph and popularity
    graph_score = 0.0
    if fid in seeds:
        graph_score += 3.0
        reasons.append("seed show")
    elif fid in rec_by_seeds:
        graph_score += 2.5
        reasons.append("in seed podroll")
    elif fid in rec_seeds:
        graph_score += 1.5
        reasons.append("recommends seed show")

    popularity = max(0, int(show.get("popularity") or 0))
    if popularity > 0:
        graph_score += 0.35 * math.log1p(popularity)

    # 3. Podcasting 2.0 signals (funding & value4value)
    p20_score = 0.0
    funding = episode.get("funding") or show.get("funding")
    if prefs.get("preferFunding", True) and isinstance(funding, dict) and funding.get("url"):
        p20_score += 0.8
        reasons.append("has funding tag")
    if prefs.get("preferV4v", True) and (show.get("hasValue") or episode.get("hasValue")):
        p20_score += 0.5
        reasons.append("value4value")

    # 4. Recency exponential decay (30-day half-scale)
    recency_score = 0.0
    pub_ts = parse_iso_timestamp(episode.get("published"))
    if pub_ts is not None:
        age_days = max(0.0, (now_ts - pub_ts) / 86400.0)
        recency_score = _clamp(2.0 * math.exp(-age_days / 30.0), 0.0, 2.0)

    # 5. Learned feedback score (thumbs up / thumbs down)
    feedback_score = 0.0
    direct_vote = None
    for v in feedback.get("votes", []):
        if v.get("episodeId") == ep_id:
            direct_vote = v.get("vote")
            break
    if direct_vote == "up":
        feedback_score += 4.0
        reasons.append("thumbs-up episode")
    elif direct_vote == "down":
        feedback_score -= 12.0
        reasons.append("thumbs-down episode")

    weights = feedback.get("learnedWeights") or {}
    show_w = float((weights.get("shows") or {}).get(str(fid), 0.0))
    if show_w != 0.0:
        feedback_score += _clamp(2.5 * show_w, -8.0, 8.0)
        reasons.append(f"show feedback ({show_w:+.1f})")

    cat_w_map = weights.get("categories") or {}
    cat_w = sum(float(cat_w_map.get(str(c).strip().lower(), 0.0)) for c in (show.get("categories") or []))
    if cat_w != 0.0:
        feedback_score += _clamp(1.2 * cat_w, -6.0, 6.0)

    author_key = str(show.get("author") or "").strip().lower()
    author_w = float((weights.get("authors") or {}).get(author_key, 0.0)) if author_key else 0.0
    if author_w != 0.0:
        feedback_score += _clamp(1.5 * author_w, -4.0, 4.0)

    tok_w_map = weights.get("tokens") or {}
    ep_tokens = tokenize(f"{episode.get('title', '')} {show.get('title', '')}")
    tok_w = sum(float(tok_w_map.get(t, 0.0)) for t in ep_tokens)
    if tok_w != 0.0:
        feedback_score += _clamp(0.45 * tok_w, -4.0, 4.0)

    total = round(topic_score + graph_score + p20_score + recency_score + feedback_score, 3)
    return {
        "score": total,
        "directVote": direct_vote,
        "breakdown": {
            "topic": round(topic_score, 3),
            "graph": round(graph_score, 3),
            "p20": round(p20_score, 3),
            "recency": round(recency_score, 3),
            "feedback": round(feedback_score, 3),
        },
        "reasons": reasons,
    }


def rank_recommendations(catalog, prefs, feedback, now_ts=None):
    """Rank all episodes and apply maxPerShow and maxRecommendations limits."""
    shows_by_id = {int(s["feedId"]): s for s in catalog.get("shows", [])}
    podroll_index = build_podroll_index(catalog, prefs.get("seedFeedIds") or [])
    hide_down = bool(prefs.get("hideDownvotedEpisodes", True))

    candidates = []
    for ep in catalog.get("episodes", []):
        fid = int(ep["feedId"])
        show = shows_by_id.get(fid)
        if not show:
            continue
        scored = score_episode(ep, show, prefs, feedback, podroll_index, now_ts=now_ts)
        if hide_down and scored["directVote"] == "down":
            continue
        candidates.append({
            "episode": ep,
            "show": show,
            "score": scored["score"],
            "directVote": scored["directVote"],
            "breakdown": scored["breakdown"],
            "reasons": scored["reasons"],
        })

    # Deterministic tie-breaking: score desc, published desc, episodeId asc
    candidates.sort(
        key=lambda item: (
            -item["score"],
            -(parse_iso_timestamp(item["episode"].get("published")) or 0.0),
            int(item["episode"].get("episodeId", 0)),
        )
    )

    max_per_show = max(1, int(prefs.get("maxPerShow", 2)))
    max_total = max(1, int(prefs.get("maxRecommendations", 25)))
    per_show_counts = {}
    selected = []
    for item in candidates:
        fid = int(item["show"]["feedId"])
        count = per_show_counts.get(fid, 0)
        if count >= max_per_show:
            continue
        per_show_counts[fid] = count + 1
        selected.append(item)
        if len(selected) >= max_total:
            break
    return selected


def funding_label(funding):
    """Return funding tag message, falling back to 'Donate' if empty."""
    if not isinstance(funding, dict):
        return "Donate"
    msg = str(to_ascii(funding.get("message") or "")).strip()
    return msg if msg else "Donate"


def write_recommendations_rss(ranked_items, prefs, output_path=DEFAULT_OUT):
    """Write a valid ASCII RSS 2.0 feed with podcast:funding and audio enclosures."""
    out_path = pathlib.Path(output_path)
    out_path.parent.mkdir(parents=True, exist_ok=True)

    rss = ET.Element("rss", {"version": "2.0"})
    channel = ET.SubElement(rss, "channel")

    feed_title = to_ascii(prefs.get("feedTitle") or "Eager Discovery - Recommended Podcasts")
    feed_link = to_ascii(prefs.get("feedLink") or "http://localhost:8765/recommendations.xml")
    feed_desc = to_ascii(
        prefs.get("feedDescription")
        or "Local CPU-ranked podcast episode recommendations with thumbs-up and thumbs-down learning."
    )
    lang = to_ascii(prefs.get("language") or "en")

    ET.SubElement(channel, "title").text = feed_title
    ET.SubElement(channel, "link").text = feed_link
    ET.SubElement(channel, "description").text = feed_desc
    ET.SubElement(channel, "language").text = lang
    ET.SubElement(channel, "lastBuildDate").text = format_rfc2822()
    ET.SubElement(channel, "generator").text = "Eager Discovery Pure-CPU Engine 1.0"
    ET.SubElement(channel, f"{{{NS_ATOM}}}link", {
        "href": feed_link,
        "rel": "self",
        "type": "application/rss+xml",
    })
    ET.SubElement(channel, f"{{{NS_ITUNES}}}author").text = to_ascii(prefs.get("userName") or "Eager Discovery")
    ET.SubElement(channel, f"{{{NS_ITUNES}}}summary").text = feed_desc
    ET.SubElement(channel, f"{{{NS_ITUNES}}}explicit").text = "false"

    # Use first ranked item image as channel image when available
    for item in ranked_items:
        img = item["episode"].get("image") or item["show"].get("image")
        if img:
            ET.SubElement(channel, f"{{{NS_ITUNES}}}image", {"href": to_ascii(img)})
            break

    for rank_idx, entry in enumerate(ranked_items, start=1):
        ep = entry["episode"]
        show = entry["show"]
        funding = ep.get("funding") or show.get("funding")

        it = ET.SubElement(channel, "item")
        ep_title = to_ascii(ep.get("title") or "Untitled Episode")
        show_title = to_ascii(show.get("title") or "Unknown Show")
        ET.SubElement(it, "title").text = f"[{show_title}] {ep_title}"

        ep_link = to_ascii(ep.get("link") or show.get("link") or show.get("feedUrl") or feed_link)
        ET.SubElement(it, "link").text = ep_link

        guid_text = to_ascii(f"eager-rec:{show['feedId']}:{ep.get('episodeId')}:{ep.get('guid') or rank_idx}")
        ET.SubElement(it, "guid", {"isPermaLink": "false"}).text = guid_text

        pub_ts = parse_iso_timestamp(ep.get("published"))
        ET.SubElement(it, "pubDate").text = format_rfc2822(pub_ts)

        reasons_str = ", ".join(entry.get("reasons") or ["ranked by preferences"])
        desc_lines = [
            f"Rank #{rank_idx} | Score: {entry['score']:.2f} | Show: {show_title}",
            f"Why recommended: {reasons_str}",
        ]
        if isinstance(funding, dict) and funding.get("url"):
            desc_lines.append(f"Support ({funding_label(funding)}): {to_ascii(funding['url'])}")
        ep_desc = to_ascii(ep.get("description") or "").strip()
        if ep_desc:
            desc_lines.append("")
            desc_lines.append(ep_desc)
        full_desc = "\n".join(desc_lines)
        ET.SubElement(it, "description").text = full_desc
        ET.SubElement(it, f"{{{NS_ITUNES}}}summary").text = full_desc[:350]

        author = to_ascii(show.get("author") or show_title)
        ET.SubElement(it, f"{{{NS_ITUNES}}}author").text = author

        dur_str = format_duration(ep.get("durationSec"))
        if dur_str:
            ET.SubElement(it, f"{{{NS_ITUNES}}}duration").text = dur_str

        img = ep.get("image") or show.get("image")
        if img:
            ET.SubElement(it, f"{{{NS_ITUNES}}}image", {"href": to_ascii(img)})

        audio_url = to_ascii(ep.get("audioUrl") or "")
        if audio_url:
            ET.SubElement(it, "enclosure", {
                "url": audio_url,
                "length": str(max(0, int(ep.get("audioLength") or 0))),
                "type": to_ascii(ep.get("audioType") or "audio/mpeg"),
            })

        if isinstance(funding, dict) and funding.get("url"):
            f_el = ET.SubElement(it, f"{{{NS_PODCAST}}}funding", {"url": to_ascii(funding["url"])})
            f_el.text = funding_label(funding)

    ET.indent(rss, space="  ")
    xml_bytes = ET.tostring(rss, encoding="ascii", xml_declaration=True)
    out_path.write_bytes(xml_bytes + b"\n")
    return out_path


def print_top(ranked, limit=10):
    print(f"Top {min(limit, len(ranked))} recommendations:")
    for idx, item in enumerate(ranked[:limit], start=1):
        ep = item["episode"]
        show = item["show"]
        funding = ep.get("funding") or show.get("funding")
        f_tag = f" [Funding: {funding_label(funding)}]" if isinstance(funding, dict) and funding.get("url") else ""
        reasons = ", ".join(item["reasons"][:4])
        print(f"  {idx:2d}. ({item['score']:5.2f}) [{show['title']}] {ep['title']}{f_tag}")
        print(f"      episodeId={ep['episodeId']} feedId={show['feedId']} | {reasons}")


def main():
    parser = argparse.ArgumentParser(description="Pure-CPU podcast recommendation engine")
    sub = parser.add_subparsers(dest="command", required=True)

    def add_common(p):
        p.add_argument("--catalog", default=str(DEFAULT_CATALOG))
        p.add_argument("--prefs", default=str(DEFAULT_PREFS))
        p.add_argument("--feedback", default=str(DEFAULT_FEEDBACK))
        p.add_argument("--out", default=str(DEFAULT_OUT))
        p.add_argument("--sqlite-db", default=None, help="Optional local Podcast Index SQLite DB")

    p_gen = sub.add_parser("generate", help="Rank episodes and write recommendations RSS 2.0 XML")
    add_common(p_gen)
    p_gen.add_argument("--limit", type=int, default=10)

    p_vote = sub.add_parser("vote", help="Record thumbs-up or thumbs-down and regenerate RSS")
    add_common(p_vote)
    p_vote.add_argument("--vote", choices=["up", "down"], required=True)
    p_vote.add_argument("--episode-id", type=int, default=None)
    p_vote.add_argument("--feed-id", type=int, default=None)

    p_top = sub.add_parser("show-top", help="Print top ranked episodes without writing RSS")
    add_common(p_top)
    p_top.add_argument("--limit", type=int, default=10)

    p_w = sub.add_parser("show-weights", help="Print learned feedback weights")
    p_w.add_argument("--feedback", default=str(DEFAULT_FEEDBACK))

    args = parser.parse_args()

    if args.command == "show-weights":
        fb = load_feedback(args.feedback)
        print(f"Total votes: {len(fb.get('votes', []))}")
        print(json.dumps(fb.get("learnedWeights", {}), indent=2))
        return

    prefs = load_json(args.prefs) or {}
    fb = load_feedback(args.feedback)
    catalog = load_catalog_from_sqlite(args.sqlite_db) if args.sqlite_db else load_catalog(args.catalog)

    if args.command == "vote":
        fb, entry = record_vote(fb, catalog, args.vote, episode_id=args.episode_id, feed_id=args.feed_id)
        save_json_ascii(args.feedback, fb)
        print(f"Recorded {entry['vote']} vote for [{entry['showTitle']}] {entry['title']}")
        ranked = rank_recommendations(catalog, prefs, fb)
        out_path = write_recommendations_rss(ranked, prefs, args.out)
        print(f"Regenerated RSS: {out_path} ({len(ranked)} items)")
        print_top(ranked, limit=8)
        return

    ranked = rank_recommendations(catalog, prefs, fb)
    if args.command == "generate":
        out_path = write_recommendations_rss(ranked, prefs, args.out)
        print(f"Wrote {out_path} ({len(ranked)} items)")
        print_top(ranked, limit=args.limit)
    elif args.command == "show-top":
        print_top(ranked, limit=args.limit)


if __name__ == "__main__":
    main()
