"""Offline tests for the lyrics plugin's shared module.

Run from the repo root: python -m unittest discover -s app/src/test/python
"""
import os
import sys
import unittest
import zlib

# the module lives in the app's assets, a __pycache__ there would be bundled into the apk
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.join(os.path.dirname(__file__), '..', '..', 'main', 'assets', 'yt_dlp_plugins',
                                'lyrics', 'yt_dlp_plugins', 'postprocessor'))
import lyrics_core as lc  # noqa: E402


class LyricsCoreTest(unittest.TestCase):
    def test_yrc_words_are_absolute(self):
        lines = lc.parse_yrc('{"t":0,"c":[{"tx":"作词: "}]}\n'
                             '[16210,3460](16210,670,0)So (16880,410,0)the (17290,300,0)bar\n'
                             '[1,500](1,270,0)词(270,230,0)版')
        self.assertEqual(len(lines), 2)
        self.assertEqual(lines[0]['t'], 1)
        self.assertEqual(lines[1]['text'], 'So the bar')
        self.assertEqual([t for t, _ in lines[1]['words']], [16210, 16880, 17290])

    def test_krc_decodes_and_words_are_relative(self):
        krc = '﻿[ti:Shape of You]\n[11996,1990]<0,221,0>So <221,223,0>the <444,113,0>bar\n'
        zipped = zlib.compress(krc.encode())
        raw = b'krc1' + bytes(b ^ lc.KuGou.KEY[i % 16] for i, b in enumerate(zipped))
        text = lc.decode_krc(raw)
        self.assertEqual(text, krc.lstrip('﻿'))
        line, = lc.parse_krc(text)
        self.assertEqual(line['text'], 'So the bar')
        self.assertEqual([t for t, _ in line['words']], [11996, 12217, 12440])

    def test_ttml_words_lines_and_background(self):
        synced, plain = lc.parse_ttml(
            '<tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata"><body><div>'
            '<p begin="1:05.128"><span begin="1:05.128">Hi</span> <span begin="65.5">there</span>'
            '<span ttm:role="x-bg"><span begin="66">(bg)</span></span></p>'
            '<p begin="70">Whole line</p></div></body></tt>')
        self.assertEqual(plain, 'Hi there\nWhole line')
        self.assertEqual(synced[0]['words'], [[65128, 'Hi '], [65500, 'there']])
        self.assertEqual((synced[1]['t'], synced[1]['words']), (70000, []))
        self.assertEqual(lc.render(lc.with_lyrics(lc.result('lrcred', 1), synced), 'word'),
                         '[01:05.13]<01:05.13>Hi <01:05.50>there\n[01:10.00]Whole line')

    def test_render_follows_wanted_level_and_offset(self):
        r = lc.with_lyrics(lc.result('netease', 1), lc.parse_yrc('[1000,900](1000,400,0)Hi (1400,500,0)there'))
        self.assertEqual(lc.level_of(r), 'word')
        self.assertEqual(lc.render(r, 'word', 500), '[00:01.50]<00:01.50>Hi <00:01.90>there')
        self.assertEqual(lc.render(r, 'line'), '[00:01.00]Hi there')
        self.assertEqual(lc.render(r, 'plain'), 'Hi there')
        # never more detail than the lyrics have
        self.assertEqual(lc.render(lc.with_lyrics(r, lc.parse_lrc('[00:01.00]Hi there')), 'word'), '[00:01.00]Hi there')

    def test_parse_title(self):
        cases = [
            # (title, uploader) -> (artist, track)
            (('Ed Sheeran - Shape of You (Official Music Video)', 'Ed Sheeran'), ('Ed Sheeran', 'Shape of You')),
            (('Drake - God\'s Plan', 'DrakeVEVO'), ('Drake', 'God\'s Plan')),
            (('Drake - God\'s Plan [Official Video]', 'Some Fan Channel'), ('Drake', 'God\'s Plan')),
            (('Shape of You', 'Ed Sheeran - Topic'), ('Ed Sheeran', 'Shape of You')),
            (('Shape of You (Lyrics)', 'Lyrics Channel'), ('Lyrics Channel', 'Shape of You')),
            (('Drake ft. Future - Life Is Good', 'DrakeVEVO'), ('Drake', 'Life Is Good')),
            (('Calvin Harris - Feels (feat. Pharrell Williams)', 'x'), ('Calvin Harris', 'Feels')),
            (('Calvin Harris – Feels | Official Audio', 'x'), ('Calvin Harris', 'Feels')),
            (('Bohemian Rhapsody - Queen', 'Queen'), ('Queen', 'Bohemian Rhapsody')),
            (('Bohemian Rhapsody - Remastered 2011', 'Queen'), ('Queen', 'Bohemian Rhapsody - Remastered 2011')),
            (('Yellow - Live at Glastonbury', 'Coldplay'), ('Coldplay', 'Yellow - Live at Glastonbury')),
            (('T.I. - Live Your Life', 'T.I.'), ('T.I.', 'Live Your Life')),
            (('TWICE "FANCY" M/V', 'JYP Entertainment'), ('TWICE', 'FANCY')),
            (('「アイドル」', 'Ayase / YOASOBI'), ('Ayase / YOASOBI', 'アイドル')),
            (('', ''), ('', '')),
        ]
        for args, expected in cases:
            self.assertEqual(lc.parse_title(*args), expected, args)

    def test_names_as_youtube_writes_them(self):
        self.assertEqual(lc.clean_artist('Shakira and 2 more'), 'Shakira')
        self.assertEqual(lc.clean_artist('Sezen Aksu ve Tarkan'), 'Sezen Aksu')
        self.assertEqual(lc.clean_artist('Simon & Garfunkel'), 'Simon & Garfunkel')
        self.assertEqual(lc.clean_artist('Ve'), 'Ve')
        self.assertEqual(lc.parse_title('Shakira | Waka Waka (Official Video)', 'Shakira'), ('Shakira', 'Waka Waka'))

    def test_a_longer_video_finds_its_song(self):
        class Fake(lc.Provider):
            name = 'lrclib'

            def search(self, query):
                return [lc.result('lrclib', i, 'Song', 'Artist', '', d, plain='words') for i, d in ((1, 170), (2, 190), (3, 100))]

        lyrics = lc.Lyrics()
        lyrics.providers['lrclib'] = Fake(None)
        self.assertEqual(lyrics.find('Song', 'Artist', duration=200, order=['lrclib'])['id'], '2')
        self.assertIsNone(lyrics.find('Song', 'Artist', duration=300, order=['lrclib']))

    def test_unknown_provider_id_is_not_looked_up_elsewhere(self):
        lyrics = lc.Lyrics(http=object())
        lyrics.providers['lrclib'].get = lambda id: self.fail('id of another provider sent to lrclib')
        self.assertIsNone(lyrics.get('nope', '12345'))

    def test_find_follows_given_order(self):
        asked = []
        lyrics = lc.Lyrics(http=object())
        for name, p in lyrics.providers.items():
            p.find = (lambda n: lambda q, w: asked.append(n))(name)
        lyrics.find('x', 'y', video_id='v', order=['lrclib', 'gone', 'kugou', 'lrclib'])
        self.assertEqual(asked, ['lrclib', 'kugou'])
        asked.clear()
        lyrics.find('x', 'y', video_id='v', order=['gone'])
        self.assertEqual(asked, list(lc.PROVIDERS))

    def test_no_title_only_matches_by_video(self):
        asked = []
        lyrics = lc.Lyrics(http=object())
        for name, p in lyrics.providers.items():
            p.find = (lambda n: lambda q, w: asked.append(n))(name)
            p.search = lambda q: self.fail('searched with an empty query')
        self.assertIsNone(lyrics.find('', 'Drake', video_id='v'))
        self.assertEqual(asked, ['youtube_music'])
        self.assertEqual(lyrics.search('lrcred', '  '), [])

    def test_find_prefers_same_title_then_wanted_level(self):
        class Fake(lc.Provider):
            name = 'fake'

            def search(self, query):
                return [lc.result('fake', 1, 'Shape of You (Extended Remix)', duration=200, hint='word'),
                        lc.result('fake', 2, 'Shape of You', duration=203, hint='line'),
                        lc.result('fake', 3, 'Shape of You', duration=204, hint='word'),
                        lc.result('fake', 4, 'Shape of You', duration=300, hint='word')]

            def get(self, id):
                pass

            def load(self, r):
                words = [[0, 'x']] if r['hint'] == 'word' else []
                return lc.with_lyrics(r, [{'t': 0, 'text': 'x', 'words': words}])

        q = {'track': 'Shape of You', 'artist': 'Ed Sheeran', 'duration': 200}
        self.assertEqual(Fake(None).find(q, 'word')['id'], '3')
        self.assertEqual(Fake(None).find(q, 'line')['id'], '2')

    def test_same_song(self):
        cases = [
            # (artist, track), (artist, track) of the result, same
            (('Drake', 'Pound cake (Jay-Z)'), ('Drake, JAŸ-Z', 'Pound Cake / Paris Morton Music 2 (feat. JAY-Z)'), True),
            (('Drake', 'Pound cake (Jay-Z)'), ('Drake', 'Fake Love'), False),
            (('Adele', 'Hello'), ('Adele', 'Hell'), False),
            (('Adele', 'One and Only'), ('Adele', 'Someone Like You'), False),
            (('Queen', 'Bohemian Rhapsody - Remastered 2011'), ('Queen', 'Bohemian Rhapsody'), True),
            (('Ed Sheeran', 'Perfect - Acoustic'), ('Ed Sheeran', 'Shape of You - Acoustic'), False),
            # swapped, and a title nothing could be parsed from
            (('Never Gonna Give You Up', 'Rick Astley'), ('Rick Astley', 'Never Gonna Give You Up (2022 Remaster)'), True),
            (('fan', 'rick astley never gonna give you up hq'), ('Rick Astley', 'Never Gonna Give You Up'), True),
            # translated title, only the artist can tell
            (('YOASOBI', 'アイドル'), ('YOASOBI', 'Idol'), True),
            (('YOASOBI', 'アイドル'), ('BTS', 'Idol'), False),
        ]
        for (a, t), (ra, rt), same in cases:
            self.assertEqual(lc.same_song({'artist': a, 'track': t}, lc.result('x', 1, rt, ra)), same, (a, t, ra, rt))

    def test_find_rejects_longer_versions_of_unknown_length(self):
        class Fake(lc.Provider):
            def search(self, query):
                return self.results

        def song(id, artist, last, duration=0):
            return lc.with_lyrics(lc.result('fake', id, 'Pound Cake', artist, duration=duration),
                                  [{'t': last * 1000, 'text': 'x', 'words': []}])

        fake, q = Fake(None), {'track': 'Pound Cake', 'artist': 'Drake', 'duration': 215}
        fake.results = [song(1, 'Drake', 357), song(2, 'Someone', 200)]
        self.assertIsNone(fake.find(q, 'line'))
        fake.results += [song(3, 'Drake', 200), song(4, 'Drake', 200, 217)]
        # a known length goes before an unknown one
        self.assertEqual(fake.find(q, 'line')['id'], '4')
        fake.results.pop()
        self.assertEqual(fake.find(q, 'line')['id'], '3')


if __name__ == '__main__':
    unittest.main()
