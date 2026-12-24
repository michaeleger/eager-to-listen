"""Seed local catalog.json and mcp_session_log.json from Podcast Robot MCP."""

import datetime
import json
import pathlib
import sys

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from mcp_client import PodcastRobotMcpClient, to_ascii  # noqa: E402

MAX_SHOWS = 18
EPISODES_PER_SHOW = 3
MAX_FEED_TAGS_CALLS = 12


def _clean_text(value, max_len=500):
    text = to_ascii(value or "")
    text = " ".join(text.split())
    if len(text) > max_len:
        text = text[: max_len - 3].rstrip() + "..."
    return text


def _normalize_funding(raw_funding):
    """Normalize funding dict or list from MCP into {url, message} or None."""
    if not raw_funding:
        return None
    item = None
    if isinstance(raw_funding, dict):
        item = raw_funding
    elif isinstance(raw_funding, list):
        for candidate in raw_funding:
            if isinstance(candidate, dict) and candidate.get("url"):
                item = candidate
                break
    if not item or not item.get("url"):
        return None
    url = _clean_text(item.get("url"), 400)
    if not (url.startswith("http://") or url.startswith("https://")):
        return None
    msg = _clean_text(item.get("message") or item.get("text") or "", 120)
    return {"url": url, "message": msg}


def _merge_show(shows_by_id, raw):
    """Merge a show record from search/recommendations/trending/get_podcast."""
    if not isinstance(raw, dict):
        return None
    feed_id = raw.get("feedId")
    if feed_id is None:
        return None
    # Skip duplicates if another canonical id is indicated
    if raw.get("duplicateOf"):
        return None
    try:
        feed_id = int(feed_id)
    except (TypeError, ValueError):
        return None

    medium = str(raw.get("medium") or "podcast").lower()
    if medium and medium not in ("podcast", ""):
        return None

    feed_url = _clean_text(raw.get("feedUrl"), 500)
    title = _clean_text(raw.get("title"), 200)
    if not title:
        return None

    existing = shows_by_id.get(feed_id, {
        "feedId": feed_id,
        "podcastGuid": "",
        "title": title,
        "author": "",
        "feedUrl": feed_url,
        "link": "",
        "description": "",
        "image": "",
        "language": "en",
        "medium": "podcast",
        "categories": [],
        "episodeCount": 0,
        "newestEpisode": "",
        "popularity": 0,
        "funding": None,
        "hasValue": False,
        "persons": [],
        "recommendsFeedIds": [],
        "recommendedByFeedIds": [],
        "open": {},
        "sourceTags": [],
    })

    if raw.get("podcastGuid") and not existing["podcastGuid"]:
        existing["podcastGuid"] = _clean_text(raw["podcastGuid"], 80)
    if title and (not existing["title"] or len(existing["title"]) < 2):
        existing["title"] = title
    if raw.get("author") and not existing["author"]:
        existing["author"] = _clean_text(raw["author"], 160)
    if feed_url and not existing["feedUrl"]:
        existing["feedUrl"] = feed_url
    if raw.get("link") and not existing["link"]:
        existing["link"] = _clean_text(raw["link"], 300)
    if raw.get("description") and len(_clean_text(raw["description"], 600)) > len(existing["description"]):
        existing["description"] = _clean_text(raw["description"], 600)
    if raw.get("image") and not existing["image"]:
        existing["image"] = _clean_text(raw["image"], 500)
    if raw.get("language"):
        existing["language"] = _clean_text(raw["language"], 20).lower()
    if isinstance(raw.get("categories"), list) and raw["categories"]:
        cats = []
        for c in raw["categories"]:
            ct = _clean_text(c, 60)
            if ct and ct not in cats:
                cats.append(ct)
        if cats:
            for c in cats:
                if c not in existing["categories"]:
                    existing["categories"].append(c)
    if raw.get("episodeCount"):
        try:
            existing["episodeCount"] = max(existing["episodeCount"], int(raw["episodeCount"]))
        except (TypeError, ValueError):
            pass
    if raw.get("newestEpisode") and not existing["newestEpisode"]:
        existing["newestEpisode"] = _clean_text(raw["newestEpisode"], 40)
    if raw.get("popularity"):
        try:
            existing["popularity"] = max(existing["popularity"], int(raw["popularity"]))
        except (TypeError, ValueError):
            pass
    funding = _normalize_funding(raw.get("funding"))
    if funding and not existing["funding"]:
        existing["funding"] = funding
    if raw.get("value") or raw.get("value4value") or raw.get("hasValue"):
        existing["hasValue"] = True
    if isinstance(raw.get("open"), dict) and not existing["open"]:
        existing["open"] = to_ascii(raw["open"])

    shows_by_id[feed_id] = existing
    return feed_id


def _add_tag(shows_by_id, feed_id, tag):
    if feed_id in shows_by_id and tag not in shows_by_id[feed_id]["sourceTags"]:
        shows_by_id[feed_id]["sourceTags"].append(tag)


def _add_edge(edges_set, src, dst, kind):
    key = (int(src), int(dst), kind)
    edges_set.add(key)


def main():
    data_dir = ROOT / "data"
    data_dir.mkdir(parents=True, exist_ok=True)

    client = PodcastRobotMcpClient()
    shows_by_id = {}
    edges_set = set()
    priority_ids = []

    def mark_priority(fid):
        if fid is not None and fid not in priority_ids:
            priority_ids.append(fid)

    print("1/6 MCP initialize and tools/list...")
    init_res = client.initialize()
    tools_res = client.list_tools()
    tool_names = [t.get("name") for t in tools_res.get("tools", []) if isinstance(t, dict)]

    print("2/6 MCP start_here...")
    try:
        client.call_tool(
            "start_here",
            {
                "prefs": {
                    "language": "en",
                    "topics": ["podcasting", "technology", "linux", "open source", "news"],
                }
            },
        )
    except Exception as exc:
        print(f"  warning: start_here failed: {exc}")

    print("3/6 Resolving canonical seed shows (Podcasting 2.0, No Agenda)...")
    for seed_id in (920666, 41504):
        try:
            res = client.call_tool("get_podcast", {"feed": str(seed_id)})
            fid = _merge_show(shows_by_id, res.get("feed") or res)
            if fid is not None:
                _add_tag(shows_by_id, fid, "seed")
                mark_priority(fid)
        except Exception as exc:
            print(f"  warning: get_podcast({seed_id}) failed: {exc}")

    print("4/6 Running discovery searches, trending, and podroll recommendations...")
    searches = [
        ("Podcasting 2.0", "title", False, 3, "search:podcasting-2.0"),
        ("No Agenda", "title", False, 3, "search:no-agenda"),
        ("Linux", "term", False, 5, "search:linux"),
        ("open source", "term", False, 5, "search:open-source"),
        ("bitcoin", "term", True, 5, "search:bitcoin-v4v"),
        ("tech news", "term", False, 5, "search:tech-news"),
    ]
    for query, mode, v4v_only, max_r, tag in searches:
        args = {"query": query, "mode": mode, "max_results": max_r}
        if v4v_only:
            args["value4value_only"] = True
        try:
            res = client.call_tool("search_podcasts", args)
            for item in res.get("feeds", []):
                fid = _merge_show(shows_by_id, item)
                if fid is not None:
                    _add_tag(shows_by_id, fid, tag)
                    if v4v_only:
                        shows_by_id[fid]["hasValue"] = True
                    if tag in ("search:linux", "search:open-source", "search:bitcoin-v4v", "search:tech-news"):
                        # Keep first 2 results of each topic search high priority
                        if len([s for s in shows_by_id.values() if tag in s["sourceTags"]]) <= 2:
                            mark_priority(fid)
        except Exception as exc:
            print(f"  warning: search_podcasts({query}) failed: {exc}")

    for seed_id in (920666, 41504):
        try:
            res = client.call_tool("recommendations", {"feed": str(seed_id), "max_results": 8})
            for item in res.get("recommends", []):
                fid = _merge_show(shows_by_id, item)
                if fid is not None:
                    _add_tag(shows_by_id, fid, f"podroll-from:{seed_id}")
                    _add_edge(edges_set, seed_id, fid, "recommends")
                    mark_priority(fid)
            for item in res.get("recommendedBy", []):
                fid = _merge_show(shows_by_id, item)
                if fid is not None:
                    _add_tag(shows_by_id, fid, f"recommends:{seed_id}")
                    _add_edge(edges_set, fid, seed_id, "recommends")
        except Exception as exc:
            print(f"  warning: recommendations({seed_id}) failed: {exc}")

    try:
        res = client.call_tool("most_recommended", {"medium": "podcast", "max_results": 8})
        for item in res.get("feeds", []):
            fid = _merge_show(shows_by_id, item)
            if fid is not None:
                _add_tag(shows_by_id, fid, "most_recommended")
    except Exception as exc:
        print(f"  warning: most_recommended failed: {exc}")

    try:
        res = client.call_tool("trending", {"language": "en", "max_results": 8})
        for item in res.get("feeds", []):
            fid = _merge_show(shows_by_id, item)
            if fid is not None:
                _add_tag(shows_by_id, fid, "trending")
    except Exception as exc:
        print(f"  warning: trending failed: {exc}")

    # Filter eligible audio shows with feedUrl and select diverse top MAX_SHOWS
    eligible = [
        s for s in shows_by_id.values()
        if s.get("feedUrl") and s.get("medium") == "podcast"
        and (s.get("language", "en").startswith("en") or s["feedId"] in priority_ids)
    ]

    selected_ids = []
    for fid in priority_ids:
        if fid in shows_by_id and shows_by_id[fid].get("feedUrl") and fid not in selected_ids:
            selected_ids.append(fid)
            if len(selected_ids) >= MAX_SHOWS:
                break

    # Fill remaining slots by funding/V4V/popularity/tag richness
    def _rank_candidate(s):
        return (
            1 if s.get("funding") else 0,
            1 if s.get("hasValue") else 0,
            s.get("popularity", 0),
            len(s.get("sourceTags", [])),
        )

    for s in sorted(eligible, key=_rank_candidate, reverse=True):
        if s["feedId"] not in selected_ids:
            selected_ids.append(s["feedId"])
            if len(selected_ids) >= MAX_SHOWS:
                break

    print(f"5/6 Fetching episodes and feed_tags for {len(selected_ids)} selected shows...")
    episodes = []
    seen_ep_ids = set()
    feed_tags_count = 0

    for fid in selected_ids:
        show = shows_by_id[fid]
        # Fetch episodes
        try:
            ep_res = client.call_tool("get_episodes", {"feed": str(fid), "max_results": EPISODES_PER_SHOW})
            for ep in ep_res.get("episodes", []):
                audio_url = _clean_text(ep.get("audioUrl"), 600)
                if not audio_url:
                    continue
                ep_id = ep.get("episodeId")
                if ep_id is None:
                    continue
                ep_id = int(ep_id)
                if ep_id in seen_ep_ids:
                    continue
                seen_ep_ids.add(ep_id)
                if ep.get("value"):
                    show["hasValue"] = True
                persons = []
                for p in ep.get("persons") or []:
                    if isinstance(p, dict) and p.get("name"):
                        persons.append({
                            "name": _clean_text(p["name"], 80),
                            "role": _clean_text(p.get("role") or "cast", 40),
                        })
                episodes.append({
                    "episodeId": ep_id,
                    "guid": _clean_text(ep.get("guid") or str(ep_id), 200),
                    "feedId": fid,
                    "showTitle": show["title"],
                    "showAuthor": show["author"],
                    "showImage": show["image"],
                    "title": _clean_text(ep.get("title") or "Untitled Episode", 220),
                    "description": _clean_text(ep.get("description") or "", 600),
                    "published": _clean_text(ep.get("published") or "", 40),
                    "durationSec": int(ep.get("durationSec") or 0),
                    "audioUrl": audio_url,
                    "audioType": _clean_text(ep.get("audioType") or "audio/mpeg", 60),
                    "audioLength": int(ep.get("audioLength") or 0),
                    "image": _clean_text(ep.get("image") or show["image"], 500),
                    "link": _clean_text(ep.get("link") or show["link"], 400),
                    "persons": persons,
                    "hasValue": bool(ep.get("value")),
                })
        except Exception as exc:
            print(f"  warning: get_episodes({fid} {show['title']}) failed: {exc}")

        # Fetch live feed_tags for shows missing funding or high-priority shows
        should_fetch_tags = (
            feed_tags_count < MAX_FEED_TAGS_CALLS
            and (not show.get("funding") or fid in (920666, 41504))
        )
        if should_fetch_tags:
            feed_tags_count += 1
            try:
                tag_res = client.call_tool("feed_tags", {"feed": str(fid), "max_items": 1})
                funding = _normalize_funding(tag_res.get("funding"))
                if funding:
                    show["funding"] = funding
                if tag_res.get("value"):
                    show["hasValue"] = True
                if tag_res.get("author") and not show["author"]:
                    show["author"] = _clean_text(tag_res["author"], 160)
                if isinstance(tag_res.get("persons"), list):
                    show["persons"] = [
                        {
                            "name": _clean_text(p.get("name"), 80),
                            "role": _clean_text(p.get("role") or "host", 40),
                        }
                        for p in tag_res["persons"][:5]
                        if isinstance(p, dict) and p.get("name")
                    ]
                if isinstance(tag_res.get("podroll"), list) and tag_res["podroll"]:
                    show["podrollCount"] = len(tag_res["podroll"])
            except Exception as exc:
                print(f"  warning: feed_tags({fid} {show['title']}) failed: {exc}")

    # Populate podroll links only among selected shows (plus raw edge list)
    selected_shows = [shows_by_id[fid] for fid in selected_ids if any(e["feedId"] == fid for e in episodes)]
    selected_id_set = {s["feedId"] for s in selected_shows}
    episodes = [e for e in episodes if e["feedId"] in selected_id_set]

    podroll_edges = []
    for src, dst, kind in sorted(edges_set):
        podroll_edges.append({"fromFeedId": src, "toFeedId": dst, "kind": kind})
        if src in shows_by_id and src in selected_id_set and dst not in shows_by_id[src]["recommendsFeedIds"]:
            shows_by_id[src]["recommendsFeedIds"].append(dst)
        if dst in shows_by_id and dst in selected_id_set and src not in shows_by_id[dst]["recommendedByFeedIds"]:
            shows_by_id[dst]["recommendedByFeedIds"].append(src)

    # Also copy funding onto episodes for convenience
    for ep in episodes:
        show = shows_by_id.get(ep["feedId"])
        if show and show.get("funding"):
            ep["funding"] = show["funding"]
        else:
            ep["funding"] = None

    # Sort shows deterministically: seeds first, then funding, then title
    selected_shows.sort(key=lambda s: (
        0 if "seed" in s["sourceTags"] else 1,
        0 if s.get("funding") else 1,
        -s.get("popularity", 0),
        s["title"].lower(),
    ))

    now_iso = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    funding_shows = [s for s in selected_shows if s.get("funding")]
    v4v_shows = [s for s in selected_shows if s.get("hasValue")]

    catalog = to_ascii({
        "version": 1,
        "generatedAt": now_iso,
        "source": {
            "name": "Podcast Robot MCP",
            "endpoint": client.endpoint,
            "serverInfo": init_res.get("serverInfo", {}),
            "toolCount": len(tool_names),
            "note": "Real podcast metadata seeded via stateless MCP JSON-RPC calls. No API key used.",
        },
        "stats": {
            "showCount": len(selected_shows),
            "episodeCount": len(episodes),
            "showsWithFunding": len(funding_shows),
            "showsWithValue": len(v4v_shows),
            "podrollEdgeCount": len(podroll_edges),
        },
        "shows": selected_shows,
        "episodes": episodes,
        "podrollEdges": podroll_edges,
    })

    session_log = to_ascii({
        "generatedAt": now_iso,
        "endpoint": client.endpoint,
        "serverInfo": init_res.get("serverInfo", {}),
        "toolsAvailable": tool_names,
        "totalRequests": len(client.session_log),
        "calls": client.session_log,
    })

    print("6/6 Writing data/catalog.json and data/mcp_session_log.json...")
    (data_dir / "catalog.json").write_text(
        json.dumps(catalog, indent=2, ensure_ascii=True) + "\n", encoding="ascii"
    )
    (data_dir / "mcp_session_log.json").write_text(
        json.dumps(session_log, indent=2, ensure_ascii=True) + "\n", encoding="ascii"
    )

    print(
        f"Done! {len(selected_shows)} shows, {len(episodes)} episodes, "
        f"{len(funding_shows)} with funding tags, {len(v4v_shows)} with V4V, "
        f"{len(podroll_edges)} podroll edges, {len(client.session_log)} MCP calls."
    )


if __name__ == "__main__":
    main()
