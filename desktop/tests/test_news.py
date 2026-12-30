"""News feed parsing, ranking, on-demand loading and private preferences."""
import unittest
from unittest import mock

from phormi_desktop import news, settings
from tests.test_browser import make, scratch


class NewsTest(unittest.TestCase):
    def test_parse_rss_and_atom_with_bounded_safe_urls(self):
        rss = b'''<rss><channel><item><title>A &amp; B</title><link>https://example.com/story</link></item>
        <item><title>Bad</title><link>javascript:alert(1)</link></item>
        <item><title>Credentials</title><link>https://user:pass@example.com/</link></item></channel></rss>'''
        self.assertEqual([{'title': 'A & B', 'url': 'https://example.com/story',
                           'source': 'BBC', 'category': 'world'}], news.parse_feed(rss, 'BBC', 'world'))
        atom = b'<feed xmlns="http://www.w3.org/2005/Atom"><entry><title>Hello</title><link href="https://example.com/one"/></entry></feed>'
        self.assertEqual('https://example.com/one', news.parse_feed(atom, 'BBC', 'world')[0]['url'])

    def test_refuses_dtd_entities_oversize_invalid_and_utf16(self):
        dtd = '<!DOCTYPE rss [<!ENTITY test "bad">]><rss><item>&test;</item></rss>'
        for data in (dtd.encode(), dtd.encode('utf-16'), b'x' * (news.MAX_FEED_BYTES + 1), b'bad'):
            with self.subTest(data=data[:30]):
                self.assertEqual([], news.parse_feed(data, 'BBC', 'world'))

    def test_rank_deduplicates_and_likes_reorder(self):
        stories = [{'title': 'A', 'url': 'https://example.com/a', 'source': 'a', 'category': 'world'},
                   {'title': 'B', 'url': 'https://example.com/b', 'source': 'b', 'category': 'sport'},
                   {'title': 'A2', 'url': 'https://example.com/a', 'source': 'c', 'category': 'sport'}]
        self.assertEqual(['B', 'A'], [s['title'] for s in news.rank(stories, {'sport': 1})])

    def test_fetch_is_explicit_and_preferences_are_private(self):
        base = scratch('phormi-news-')
        _, app, _ = make(base=base)
        app.start()
        sample = [{'title': 'A', 'url': 'https://example.com/a', 'source': 'a', 'category': 'world'}]
        with mock.patch.object(news, 'fetch_all', return_value=sample) as fetch:
            app.state()
            fetch.assert_not_called()
            self.assertTrue(app.latest_news()['ok'])
            self.assertEqual(sample, app.cached_news()['items'])
            self.assertTrue(app.like_news_category('world')['ok'])
            self.assertFalse(app.like_news_category('other')['ok'])
            self.assertEqual(1, settings.read(base).news_preferences['world'])
            _, private, _ = make(base=base, ghost=True)
            private.start()
            self.assertFalse(private.like_news_category('world')['ok'])
            private.shutdown()
            self.assertEqual(1, settings.read(base).news_preferences['world'])
        app.shutdown()

    def test_feed_redirect_to_untrusted_host_is_refused(self):
        redirect = news._BBCOnlyRedirect()
        self.assertIsNone(redirect.redirect_request(None, None, 302, '', {}, 'http://feeds.bbci.co.uk/news'))
        self.assertIsNone(redirect.redirect_request(None, None, 302, '', {}, 'https://evil.example/news'))
