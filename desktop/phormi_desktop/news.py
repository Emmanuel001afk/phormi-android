"""On-demand BBC RSS news, matching the Android app's feed categories.

Nothing is fetched at startup. Feeds are fixed HTTPS origins, redirects are limited to
BBC hosts, responses are bounded and XML declarations of entities/DTDs are refused.
"""
from __future__ import annotations

import concurrent.futures
import re
import xml.etree.ElementTree as ET
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

FEEDS = (
    ('https://feeds.bbci.co.uk/news/rss.xml', 'BBC News', 'general'),
    ('https://feeds.bbci.co.uk/news/world/rss.xml', 'BBC World', 'world'),
    ('https://feeds.bbci.co.uk/news/africa/rss.xml', 'BBC Africa', 'africa'),
    ('https://feeds.bbci.co.uk/news/technology/rss.xml', 'BBC Technology', 'technology'),
    ('https://feeds.bbci.co.uk/news/business/rss.xml', 'BBC Business', 'business'),
    ('https://feeds.bbci.co.uk/news/entertainment_and_arts/rss.xml', 'BBC Arts', 'culture'),
    ('https://feeds.bbci.co.uk/sport/rss.xml', 'BBC Sport', 'sport'),
)
CATEGORIES = frozenset(feed[2] for feed in FEEDS)
MAX_FEED_BYTES = 1_000_000
_ALLOWED_HOSTS = frozenset({'feeds.bbci.co.uk', 'feeds.bbc.co.uk', 'www.bbc.co.uk', 'www.bbc.com'})


def valid_web_url(url: str) -> bool:
    try:
        parts = urlsplit(url)
        return (parts.scheme.lower() in ('http', 'https') and bool(parts.hostname)
                and parts.username is None and parts.password is None
                and len(url) <= 4096 and not any(ord(c) < 32 for c in url))
    except ValueError:
        return False


def parse_feed(data: bytes, source: str, category: str) -> list[dict]:
    if len(data) > MAX_FEED_BYTES or b'\x00' in data:
        return []
    try:
        decoded = data.decode('utf-8-sig')
        if re.search(r'<!\s*(DOCTYPE|ENTITY)', decoded, flags=re.IGNORECASE):
            return []
        root = ET.fromstring(decoded)
    except (ET.ParseError, ValueError, UnicodeError):
        return []
    stories = []
    for element in root.iter():
        if element.tag.rsplit('}', 1)[-1].lower() not in ('item', 'entry'):
            continue
        title = ''
        link = ''
        for child in element:
            tag = child.tag.rsplit('}', 1)[-1].lower()
            if tag == 'title':
                title = ''.join(child.itertext()).strip()[:500]
            elif tag == 'link' and (not child.get('rel') or child.get('rel') == 'alternate'):
                link = (child.get('href') or ''.join(child.itertext())).strip()
        if title and valid_web_url(link):
            stories.append({'title': title, 'url': link, 'source': source, 'category': category})
        if len(stories) >= 20:
            break
    return stories


class _BBCOnlyRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        try:
            target = urlsplit(newurl)
            if target.scheme.lower() != 'https' or target.hostname not in _ALLOWED_HOSTS or target.username or target.password:
                return None
        except ValueError:
            return None
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def fetch_feed(feed: tuple[str, str, str]) -> list[dict]:
    url, source, category = feed
    try:
        request = Request(url, headers={'User-Agent': 'Phormi/1.0', 'Accept-Encoding': 'identity'})
        with build_opener(_BBCOnlyRedirect()).open(request, timeout=6) as response:
            if response.status != 200:
                return []
            return parse_feed(response.read(MAX_FEED_BYTES + 1), source, category)
    except (OSError, ValueError):
        return []


def rank(stories: list[dict], preferences: dict[str, int]) -> list[dict]:
    weight = {'local': 5, 'world': 4, 'africa': 4, 'technology': 3, 'business': 3}
    unique = []
    seen = set()
    for story in stories:
        url = story['url']
        if url.lower() not in seen:
            seen.add(url.lower())
            unique.append(story)
    unique.sort(key=lambda story: (preferences.get(story['category'], 0), weight.get(story['category'], 1)), reverse=True)
    return unique[:60]


def fetch_all(preferences: dict[str, int]) -> list[dict]:
    with concurrent.futures.ThreadPoolExecutor(max_workers=len(FEEDS)) as executor:
        results = executor.map(fetch_feed, FEEDS)
        return rank([story for feed in results for story in feed], preferences)
