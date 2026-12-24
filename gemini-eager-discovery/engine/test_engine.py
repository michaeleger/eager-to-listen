"""Unit tests for the pure-CPU recommendation engine, feedback, RSS 2.0, and SQLite loader."""

import pathlib
import sqlite3
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

HERE = pathlib.Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import recommend  # noqa: E402


def sample_catalog():
    return {
        "version": 1,
        "shows": [
            {
                "feedId": 100,
                "title": "Linux Lab",
                "author": "Tux Host",
                "feedUrl": "https://example.org/linux.xml",
                "link": "https://example.org/linux",
                "description": "Open source Linux desktop and kernel news.",
                "image": "https://example.org/linux.jpg",
                "language": "en",
                "categories": ["Technology", "News"],
                "popularity": 50,
                "funding": {"url": "https://example.org/donate-linux", "message": "Support Linux Lab"},
                "hasValue": True,
                "recommendsFeedIds": [200],
                "recommendedByFeedIds": [],
            },
            {
                "feedId": 200,
                "title": "Garden Hour",
                "author": "Flora Smith",
                "feedUrl": "https://example.org/garden.xml",
                "link": "https://example.org/garden",
                "description": "Soil, tomatoes, and backyard composting.",
                "image": "https://example.org/garden.jpg",
                "language": "en",
                "categories": ["Leisure"],
                "popularity": 5,
                "funding": {"url": "https://example.org/donate-garden", "message": ""},
                "hasValue": False,
                "recommendsFeedIds": [],
                "recommendedByFeedIds": [100],
            },
            {
                "feedId": 300,
                "title": "Cooking Basics",
                "author": "Chef Bob",
                "feedUrl": "https://example.org/cook.xml",
                "link": "https://example.org/cook",
                "description": "Simple weeknight recipes.",
                "image": "https://example.org/cook.jpg",
                "language": "en",
                "categories": ["Food"],
                "popularity": 10,
                "funding": None,
                "hasValue": False,
                "recommendsFeedIds": [],
                "recommendedByFeedIds": [],
            },
        ],
        "episodes": [
            {
                "episodeId": 1001,
                "guid": "ep-1001",
                "feedId": 100,
                "title": "Kernel 7 Released",
                "description": "Open source Linux updates.",
                "published": "2026-12-20T12:00:00Z",
                "durationSec": 3600,
                "audioUrl": "https://example.org/ep1001.mp3",
                "audioType": "audio/mpeg",
                "audioLength": 123456,
                "funding": {"url": "https://example.org/donate-linux", "message": "Support Linux Lab"},
            },
            {
                "episodeId": 1002,
                "guid": "ep-1002",
                "feedId": 100,
                "title": "Arch Tips",
                "description": "Linux maintenance guide.",
                "published": "2026-12-19T12:00:00Z",
                "durationSec": 1800,
                "audioUrl": "https://example.org/ep1002.mp3",
                "audioType": "audio/mpeg",
                "audioLength": 65432,
                "funding": {"url": "https://example.org/donate-linux", "message": "Support Linux Lab"},
            },
            {
                "episodeId": 2001,
                "guid": "ep-2001",
                "feedId": 200,
                "title": "Winter Compost",
                "description": "Cold weather gardening.",
                "published": "2026-12-18T12:00:00Z",
                "durationSec": 1200,
                "audioUrl": "https://example.org/ep2001.mp3",
                "audioType": "audio/mpeg",
                "audioLength": 44444,
                "funding": {"url": "https://example.org/donate-garden", "message": ""},
            },
            {
                "episodeId": 3001,
                "guid": "ep-3001",
                "feedId": 300,
                "title": "Soup Night",
                "description": "Carrot ginger soup.",
                "published": "2026-12-21T12:00:00Z",
                "durationSec": 900,
                "audioUrl": "https://example.org/ep3001.mp3",
                "audioType": "audio/mpeg",
                "audioLength": 33333,
                "funding": None,
            },
        ],
        "podrollEdges": [{"fromFeedId": 100, "toFeedId": 200, "kind": "recommends"}],
    }


def sample_prefs():
    return {
        "userName": "Test User",
        "topics": ["linux", "open source"],
        "preferredCategories": ["Technology"],
        "seedFeedIds": [100],
        "language": "en",
        "preferFunding": True,
        "preferV4v": True,
        "maxRecommendations": 10,
        "maxPerShow": 1,
        "hideDownvotedEpisodes": True,
    }


class RecommendationEngineTest(unittest.TestCase):
    def test_ranking_and_max_per_show(self):
        cat = sample_catalog()
        prefs = sample_prefs()
        fb = recommend.empty_feedback()
        ranked = recommend.rank_recommendations(cat, prefs, fb)
        self.assertEqual(len(ranked), 3)
        self.assertEqual(ranked[0]["episode"]["episodeId"], 1001)
        # Garden Hour (podroll from seed 100 + funding) outranks Cooking Basics
        self.assertEqual(ranked[1]["episode"]["episodeId"], 2001)
        self.assertEqual(ranked[2]["episode"]["episodeId"], 3001)

    def test_thumbs_up_and_down_shift_rankings(self):
        cat = sample_catalog()
        prefs = sample_prefs()
        prefs["hideDownvotedEpisodes"] = False
        prefs["maxPerShow"] = 2
        fb = recommend.empty_feedback()

        before = {item["episode"]["episodeId"]: item["score"] for item in recommend.rank_recommendations(cat, prefs, fb)}
        # Upvote Cooking Basics and downvote Linux Lab episode 1001
        fb, _ = recommend.record_vote(fb, cat, "up", episode_id=3001)
        fb, _ = recommend.record_vote(fb, cat, "down", episode_id=1001)

        after_ranked = recommend.rank_recommendations(cat, prefs, fb)
        after = {item["episode"]["episodeId"]: item["score"] for item in after_ranked}

        self.assertGreater(after[3001], before[3001])
        self.assertLess(after[1001], before[1001])
        self.assertEqual(after_ranked[0]["episode"]["episodeId"], 3001)

    def test_hide_downvoted_episode(self):
        cat = sample_catalog()
        prefs = sample_prefs()
        fb = recommend.empty_feedback()
        fb, _ = recommend.record_vote(fb, cat, "down", episode_id=2001)
        ep_ids = [item["episode"]["episodeId"] for item in recommend.rank_recommendations(cat, prefs, fb)]
        self.assertNotIn(2001, ep_ids)

    def test_rss_20_output_and_funding_fallback(self):
        cat = sample_catalog()
        prefs = sample_prefs()
        ranked = recommend.rank_recommendations(cat, prefs, recommend.empty_feedback())
        with tempfile.TemporaryDirectory() as td:
            out_file = pathlib.Path(td) / "recommendations.xml"
            recommend.write_recommendations_rss(ranked, prefs, out_file)
            raw = out_file.read_text(encoding="ascii")
            root = ET.fromstring(raw)
            self.assertEqual(root.tag, "rss")
            self.assertEqual(root.attrib.get("version"), "2.0")
            items = root.findall("./channel/item")
            self.assertEqual(len(items), 3)

            ns = {"podcast": recommend.NS_PODCAST}
            f1 = items[0].find("podcast:funding", ns)
            self.assertIsNotNone(f1)
            self.assertEqual(f1.text, "Support Linux Lab")
            self.assertEqual(f1.attrib["url"], "https://example.org/donate-linux")

            f2 = items[1].find("podcast:funding", ns)
            self.assertIsNotNone(f2)
            # Empty message must fall back to "Donate"
            self.assertEqual(f2.text, "Donate")

            f3 = items[2].find("podcast:funding", ns)
            self.assertIsNone(f3)

            encl = items[0].find("enclosure")
            self.assertIsNotNone(encl)
            self.assertEqual(encl.attrib["url"], "https://example.org/ep1001.mp3")
            self.assertEqual(encl.attrib["type"], "audio/mpeg")

    def test_sqlite_loader(self):
        with tempfile.TemporaryDirectory() as td:
            db_path = pathlib.Path(td) / "pi_subset.sqlite"
            conn = sqlite3.connect(str(db_path))
            conn.execute(
                "CREATE TABLE podcasts (id INTEGER PRIMARY KEY, url TEXT, title TEXT, "
                "itunesAuthor TEXT, description TEXT, imageUrl TEXT, language TEXT, "
                "category1 TEXT, popularity INTEGER, dead INTEGER, fundingUrl TEXT, fundingMessage TEXT)"
            )
            conn.execute(
                "INSERT INTO podcasts VALUES (41504, 'http://feed.nashownotes.com/rss.xml', "
                "'No Agenda', 'Adam Curry', 'News deconstruction', 'https://example.org/na.jpg', "
                "'en', 'News', 42, 0, 'https://noagendadonations.com', 'Support the Show!')"
            )
            conn.execute(
                "CREATE TABLE episodes (id INTEGER PRIMARY KEY, feedId INTEGER, guid TEXT, "
                "title TEXT, description TEXT, datePublished INTEGER, duration INTEGER, "
                "enclosureUrl TEXT, enclosureType TEXT, enclosureLength INTEGER)"
            )
            conn.execute(
                "INSERT INTO episodes VALUES (9001, 41504, 'na-9001', 'NA 1916', "
                "'Media analysis', 1797000000, 10800, 'https://example.org/na.mp3', 'audio/mpeg', 99999)"
            )
            conn.commit()
            conn.close()

            cat = recommend.load_catalog_from_sqlite(db_path)
            self.assertEqual(len(cat["shows"]), 1)
            self.assertEqual(len(cat["episodes"]), 1)
            self.assertEqual(cat["shows"][0]["funding"]["message"], "Support the Show!")


if __name__ == "__main__":
    unittest.main()
