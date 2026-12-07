"""Lyrics providers, shared by the Lyrics yt-dlp plugin and the app.

Standard library only, so the app can run it as a script without loading yt-dlp:

  python lyrics_core.py [--cache YTDLP_CACHE_DIR] search PROVIDER QUERY [--video ID]
  python lyrics_core.py [--cache DIR] load RESULT_JSON
  python lyrics_core.py [--cache DIR] get PROVIDER ID
  python lyrics_core.py [--cache DIR] find --track T [--artist A] [--album A] [--duration S]
                                           [--video ID] [--prefer P] [--level L]

It prints one JSON object, {"result": ...} or {"error": "..."}. Log lines go to stderr.

A lyrics result is a dict:
  provider, id, track, artist, album, duration (seconds),
  synced: [{"t": ms, "text": str, "words": [[ms, str], ...]}], plain: str,
  hint: level the provider reported before the lyrics were loaded
"""
import base64
import http.client
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
import zlib

LEVELS = ('plain', 'line', 'word')
# order automatic matching tries them in, after the preferred one. lrc.red has an official api meant for apps,
# youtube music is the exact match for a youtube video (and skipped for anything else), the unofficial ones come
# later so most of the traffic doesn't land on them
PROVIDERS = ('lrcred', 'youtube_music', 'kugou', 'lrclib', 'musixmatch', 'netease')
DEFAULT_PROVIDER = PROVIDERS[0]
DURATION_TOLERANCE = 5
MAX_LOADS = 3
LOAD_FOR_LEVEL = 8
BROWSER_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36'

_LRC_STAMP = re.compile(r'\[(\d+):(\d+(?:\.\d+)?)\]')
_JUNK_BRACKETS = re.compile(
    r'\s*[\(\[][^\)\]]*(?:official|video|audio|lyric|visuali[sz]er|\bhd\b|\b4k\b|\bm/?v\b|remaster|explicit)[^\)\]]*[\)\]]',
    re.IGNORECASE)
# "Artist - Track | Some Channel" or "... // Live Session"
_TRAILING = re.compile(r'\s+(?:\||｜|//)\s.*$')
_SEPARATOR = re.compile(r'\s+[-–—]\s+')
# the right side of "Track - Live at Wembley" or "Track - 2011 Remaster" is a version of the track, not the track
_VERSION = re.compile(
    r'live(?:\s+(?:at|from|in|on)\b.*)?|remaster(?:ed)?\b.*'
    r'|.*\b(?:remix|mix|edit|acoustic|remaster(?:ed)?|version|instrumental|sped up|slowed(?:\s*\+\s*reverb)?|extended|live)'
    r'(?:\s+\d{4})?', re.IGNORECASE)
_FEAT = re.compile(r'\s*[\(\[]\s*(?:feat|ft|featuring|with)\b[^\)\]]*[\)\]]|\s+(?:feat|ft|featuring)\b\.?\s.*$', re.IGNORECASE)
# TWICE "FANCY" M/V, YOASOBI「アイドル」
_QUOTED = re.compile(r'["“「『]([^"”」』]+)["”」』]')


def rank(level):
    return LEVELS.index(level) if level in LEVELS else -1


def level_of(lyrics):
    synced = lyrics.get('synced') or []
    if any(l.get('words') for l in synced):
        return 'word'
    if synced:
        return 'line'
    if (lyrics.get('plain') or '').strip():
        return 'plain'
    return lyrics.get('hint')


def loaded(lyrics):
    return bool(lyrics.get('synced') or (lyrics.get('plain') or '').strip())


def result(provider, id, track='', artist='', album='', duration=0, synced=None, plain='', hint=None):
    return {'provider': provider, 'id': str(id), 'track': track or '', 'artist': artist or '', 'album': album or '',
            'duration': int(duration or 0), 'synced': synced or [], 'plain': plain or '', 'hint': hint}


def with_lyrics(r, synced=None, plain=None):
    r = dict(r)
    r['synced'] = synced or []
    r['plain'] = plain if plain is not None else '\n'.join(l['text'] for l in r['synced'])
    return r


def line_of(ms, words):
    """A line from timed words, its text is the words joined."""
    text = ''.join(w for _, w in words).strip()
    return {'t': int(ms), 'text': text, 'words': [[int(t), w] for t, w in words] if text else []}


def parse_lrc(text):
    lines = []
    for raw in (text or '').splitlines():
        stamps = list(_LRC_STAMP.finditer(raw))
        if not stamps:
            continue
        content = raw[stamps[-1].end():].strip()
        for s in stamps:
            lines.append({'t': int((int(s.group(1)) * 60 + float(s.group(2))) * 1000), 'text': content, 'words': []})
    lines.sort(key=lambda l: l['t'])
    return lines


def _stamp(ms):
    ms = max(0, int(ms))
    return f'{ms // 60000:02d}:{(ms % 60000) / 1000:05.2f}'


def render(lyrics, wanted='line', offset=0):
    """Lyrics text at `wanted` detail or lower: enhanced LRC, LRC or plain. `offset` ms is added to every stamp."""
    level = min(rank(level_of(lyrics)), rank(wanted))
    synced = lyrics.get('synced') or []
    if level <= 0 or not synced:
        return (lyrics.get('plain') or '').strip() or '\n'.join(l['text'] for l in synced)
    out = []
    for l in synced:
        if level == 2 and l.get('words'):
            # a space token gets no stamp of its own, it only separates words
            text = ''.join(w if not w.strip() else f'<{_stamp(t + offset)}>{w}' for t, w in l['words'])
        else:
            text = l['text']
        out.append(f'[{_stamp(l["t"] + offset)}]{text}')
    return '\n'.join(out)


def _norm(title):
    return re.sub(r'\W+', '', title or '').lower()


def clean_artist(artist):
    """First artist, without the channel suffixes YouTube adds."""
    artist = re.sub(r'\s*(?:-\s*Topic|VEVO|Official)$', '', artist or '', flags=re.IGNORECASE)
    return artist.split(',')[0].strip()


def _strip_feat(text):
    return _FEAT.sub('', text).strip()


def parse_title(title, uploader=''):
    """(artist, track) from a video title. Music videos name the artist in the title as "Artist - Track" while the
    uploader is often a label or fan channel, so the uploader is only the artist when the title doesn't name one.
    For titles only: real track metadata must not go through this, "Song - Acoustic" would be split."""
    uploader = clean_artist(uploader)
    title = _TRAILING.sub('', _JUNK_BRACKETS.sub('', title or '')).strip()
    parts = _SEPARATOR.split(title, maxsplit=1)
    if len(parts) == 2 and not _VERSION.fullmatch(parts[1].strip()):
        left, right = parts
        if uploader and _norm(right) == _norm(uploader):  # "Track - Artist"
            return uploader, _strip_feat(left)
        return clean_artist(_strip_feat(left)), _strip_feat(right)
    quoted = _QUOTED.search(title)
    if quoted:
        return clean_artist(_strip_feat(title[:quoted.start()])) or uploader, quoted.group(1).strip()
    return uploader, _strip_feat(title)


# ----- http -----

def urllib_fetch(url, data, headers):
    """(status, body, retry_after) with plain urllib, for when the app runs this file as a script."""
    import ssl
    try:
        import certifi
        ctx = ssl.create_default_context(cafile=certifi.where())
    except ImportError:
        ctx = ssl.create_default_context()
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data=data, headers=headers), timeout=15, context=ctx) as res:
            return res.status, res.read().decode('utf-8'), None
    except urllib.error.HTTPError as e:
        return e.code, '', e.headers.get('Retry-After')
    except http.client.HTTPException as e:
        # a cut off response (IncompleteRead) is a network error like any other, so it gets retried
        raise OSError(f'{type(e).__name__}: {e}') from e


class Http:
    MAX_ATTEMPTS = 3
    MAX_RETRY_DELAY = 10
    RETRY_CODES = (429, 500, 502, 503, 504)

    def __init__(self, fetch=urllib_fetch):
        self.fetch = fetch

    def request(self, url, params=None, data=None, headers=None, json_body=None):
        """Body text, None on 404. Retries rate limits and server errors."""
        if params:
            url += '?' + urllib.parse.urlencode({k: v for k, v in params.items() if v not in (None, '')})
        headers = {'User-Agent': BROWSER_UA, **(headers or {})}
        if json_body is not None:
            data = json.dumps(json_body).encode()
            headers['Content-Type'] = 'application/json'
        elif isinstance(data, dict):
            data = urllib.parse.urlencode(data).encode()
            headers['Content-Type'] = 'application/x-www-form-urlencoded'
        for attempt in range(self.MAX_ATTEMPTS):
            last = attempt == self.MAX_ATTEMPTS - 1
            try:
                status, body, retry_after = self.fetch(url, data, headers)
            except OSError:
                if last:
                    raise
                status, retry_after = None, None
            if status == 404:
                return None
            if status is not None and status < 400:
                return body
            if status is not None and (status not in self.RETRY_CODES or last):
                raise OSError(f'HTTP {status}')
            try:
                delay = min(max(float(retry_after), 0), self.MAX_RETRY_DELAY)
            except (TypeError, ValueError):
                delay = min(2 ** attempt, self.MAX_RETRY_DELAY)
            time.sleep(delay)

    def json(self, *args, **kwargs):
        body = self.request(*args, **kwargs)
        return json.loads(body) if body else None


# ----- providers -----
# Each has search(query) -> results that may not be loaded, load(result) -> result with lyrics or None,
# get(id) -> loaded result or None, and optionally candidates(q) for the automatic match.

class Provider:
    name = None

    def __init__(self, http):
        self.http = http

    def candidates(self, q):
        return self.search(f'{q["artist"]} {q["track"]}'.strip())

    def find(self, q, wanted):
        """Best match, preferring one that reaches `wanted`."""
        def diff(r):
            return abs(r['duration'] - q['duration']) if q.get('duration') and r['duration'] else 0

        title = _norm(q['track'])
        picks = [r for r in self.candidates(q) if diff(r) <= DURATION_TOLERANCE]
        # same title first, so a remix of about the same length loses to the original. Unknown level counts as
        # reaching it, and the sort is stable so provider relevance breaks ties
        picks.sort(key=lambda r: (_norm(r['track']) != title, rank(level_of(r) or wanted) < rank(wanted), diff(r)))
        best = None
        for pick in picks[:MAX_LOADS]:
            lyrics = self.load(pick)
            level = lyrics and level_of(lyrics)
            if not level:
                continue
            if rank(level) >= rank(wanted):
                return lyrics
            if best is None or rank(level) > rank(level_of(best)):
                best = lyrics
        return best

    def load(self, r):
        return r if loaded(r) else self.get(r['id'])


class LrcLib(Provider):
    name = 'lrclib'
    API = 'https://lrclib.net/api'
    HEADERS = {'User-Agent': 'YTDLnis (https://github.com/deniscerri/ytdlnis)',
               'Lrclib-App-Id': 'DzQSE74gVl7mtIo7csJ2ZkJhZXvr-8v3ilv7k9SB6SM'}

    def _get(self, path, params=None):
        return self.http.json(f'{self.API}/{path}', params, headers=self.HEADERS)

    def _result(self, o):
        if not o or o.get('instrumental'):
            return None
        synced = parse_lrc(o.get('syncedLyrics'))
        plain = o.get('plainLyrics') or '\n'.join(l['text'] for l in synced)
        if not synced and not plain.strip():
            return None
        return result(self.name, o.get('id'), o.get('trackName'), o.get('artistName'), o.get('albumName'),
                      o.get('duration'), synced, plain)

    def _list(self, params):
        return [r for r in map(self._result, self._get('search', params) or []) if r]

    def search(self, query):
        return self._list({'q': query})

    def get(self, id):
        return self._result(self._get(f'get/{id}'))

    def candidates(self, q):
        return self._list({'track_name': q['track'], 'artist_name': q['artist']}) or super().candidates(q)

    def find(self, q, wanted):
        # exact signature match first, it is the most accurate lrclib has
        if q['artist']:
            r = self._result(self._get('get', {'track_name': q['track'], 'artist_name': q['artist'],
                                               'album_name': q.get('album'), 'duration': q.get('duration') or None}))
            if r:
                return r
        return super().find(q, wanted)


class LrcRed(Provider):
    """lrc.red public api, songs are keyed by isrc and lyrics come as ttml. Its terms ask for a User-Agent naming
    the app with a contact, and for lrc.red to be credited wherever its lyrics are shown."""
    name = 'lrcred'
    API = 'https://lrc.red'
    HEADERS = {'User-Agent': 'YTDLnis (https://github.com/deniscerri/ytdlnis)'}

    def _result(self, o):
        return result(self.name, o.get('isrc'), o.get('title'), o.get('artist'), o.get('album'), o.get('duration'),
                      hint={'word': 'word', 'line': 'line'}.get(o.get('sync')))

    def search(self, query):
        # its search matches whole words, an apostrophe in the query turns "God's" into no results
        res = self.http.json(f'{self.API}/search.json', {'q': re.sub(r"['’]", '', query)}, headers=self.HEADERS)
        return [self._result(h) for h in (res or {}).get('hits') or [] if h.get('isrc')]

    def get(self, id):
        o = self.http.json(f'{self.API}/s/{id}.json', headers=self.HEADERS)
        return self.load(self._result(o)) if o else None

    def load(self, r):
        if loaded(r):
            return r
        synced, plain = parse_ttml(self.http.request(f'{self.API}/s/{r["id"]}.ttml', headers=self.HEADERS))
        return with_lyrics(r, synced, plain) if synced or plain.strip() else None


_TTML = '{http://www.w3.org/ns/ttml}'
_TTM_ROLE = '{http://www.w3.org/ns/ttml#metadata}role'


def _ttml_ms(clock):
    """`4.284`, `1:05.128` or `0:01:05.128` to ms."""
    seconds = 0.0
    for part in clock.split(':'):
        seconds = seconds * 60 + float(part)
    return round(seconds * 1000)


def parse_ttml(text):
    """(synced lines, plain text) from ttml. Word timing comes from the spans of a line, background vocals are left
    out like the other providers do."""
    if not text:
        return [], ''
    lines, plain = [], []
    for p in ET.fromstring(text).iter(f'{_TTML}p'):
        words = []
        for span in p.findall(f'{_TTML}span'):
            if span.get(_TTM_ROLE) != 'x-bg' and span.get('begin'):
                words.append([_ttml_ms(span.get('begin')), ''.join(span.itertext())])
            # the text after a span is the space to the next word
            if words and span.tail:
                words[-1][1] += span.tail
        text_ = ''.join(w for _, w in words).strip() if words else (p.text or '').strip()
        plain.append(text_)
        if p.get('begin'):
            lines.append(line_of(_ttml_ms(p.get('begin')), words) if words else
                         {'t': _ttml_ms(p.get('begin')), 'text': text_, 'words': []})
    return lines, '\n'.join(plain)


class NetEase(Provider):
    """Unofficial NetEase Cloud Music web api, word timed lyrics come as yrc."""
    name = 'netease'
    API = 'https://music.163.com/api'
    HEADERS = {'Referer': 'https://music.163.com/'}
    # what netease puts in the lrc when it has nothing ("no lyrics", "instrumental, enjoy")
    PLACEHOLDERS = {'暂无歌词', '纯音乐，请欣赏', '纯音乐, 请欣赏'}
    _LINE = re.compile(r'^\[(\d+),(\d+)\]')
    _WORD = re.compile(r'\((\d+),(\d+),-?\d+\)')

    def _song(self, o):
        artists = ', '.join(a.get('name', '') for a in (o.get('ar') or o.get('artists') or []))
        album = (o.get('al') or o.get('album') or {}).get('name')
        duration = o.get('dt') if 'dt' in o else o.get('duration')
        return result(self.name, o.get('id'), o.get('name'), artists, album, (duration or 0) // 1000)

    def search(self, query):
        res = self.http.json(f'{self.API}/cloudsearch/pc', data={'s': query, 'type': 1, 'limit': 10, 'offset': 0},
                             headers=self.HEADERS)
        return [self._song(s) for s in ((res or {}).get('result') or {}).get('songs') or []]

    def get(self, id):
        res = self.http.json(f'{self.API}/song/detail/', {'ids': f'[{int(id)}]'}, headers=self.HEADERS)
        songs = (res or {}).get('songs') or []
        return self.load(self._song(songs[0])) if songs else None

    def load(self, r):
        if loaded(r):
            return r
        res = self.http.json(f'{self.API}/song/lyric/v1', dict(
            id=r['id'], lv=0, kv=0, tv=0, rv=0, yv=0, ytv=0, yrv=0), headers=self.HEADERS)
        if not res or res.get('nolyric') or res.get('uncollected'):
            return None
        lrc = [l for l in parse_lrc((res.get('lrc') or {}).get('lyric')) if l['text'] not in self.PLACEHOLDERS]
        synced = parse_yrc((res.get('yrc') or {}).get('lyric')) or lrc
        return with_lyrics(r, synced) if synced else None


def parse_yrc(text):
    """`[lineStartMs,lineDurMs](wordStartMs,wordDurMs,0)word(...)word`, word times are absolute."""
    lines = []
    for raw in (text or '').splitlines():
        m = NetEase._LINE.match(raw)
        if not m:
            continue
        stamps = list(NetEase._WORD.finditer(raw, m.end()))
        words = [(int(s.group(1)), raw[s.end():stamps[i + 1].start() if i + 1 < len(stamps) else len(raw)])
                 for i, s in enumerate(stamps)]
        lines.append(line_of(int(m.group(1)), words))
    lines.sort(key=lambda l: l['t'])
    return lines


class Musixmatch(Provider):
    """Unofficial Musixmatch app api. Asking for new tokens quickly gets the ip a captcha,
    so the token is stored and only renewed when the api rejects it."""
    name = 'musixmatch'
    API = 'https://apic.musixmatch.com/ws/1.1'
    APP_ID = 'mac-ios-v2.0'

    class TokenError(OSError):
        def __init__(self, hint):
            super().__init__(f'Musixmatch: {hint}')
            self.hint = hint

    def __init__(self, http, token_store):
        super().__init__(http)
        self.load_token, self.store_token = token_store

    def _body(self, res, method):
        message = (res or {}).get('message') or {}
        header = message.get('header') or {}
        status = header.get('status_code')
        if status == 200:
            body = message.get('body')
            return body if isinstance(body, dict) else None
        if status == 404:
            return None
        if status == 401:
            raise self.TokenError(header.get('hint'))
        raise OSError(f'Musixmatch {method}: {status} {header.get("hint")}')

    def _token(self, renew):
        token = None if renew else self.load_token()
        if token:
            return token
        body = self._body(self.http.json(f'{self.API}/token.get', {'app_id': self.APP_ID, 'format': 'json'}), 'token.get')
        token = (body or {}).get('user_token') or ''
        # an all zero token is what it hands out instead of a real one when it blocks the client
        if not token.strip('0'):
            raise OSError('Musixmatch token unavailable')
        self.store_token(token)
        return token

    def _call(self, method, params):
        renew = False
        while True:
            res = self.http.json(f'{self.API}/{method}', {
                **params, 'app_id': self.APP_ID, 'format': 'json', 'usertoken': self._token(renew)})
            try:
                return self._body(res, method)
            except self.TokenError as e:
                if e.hint == 'captcha' or renew:
                    raise OSError('Musixmatch is rate limiting this device, try again later')
                renew = True

    def _track(self, o):
        t = o.get('track') or o
        if t.get('instrumental') == 1:
            return None
        hint = 'word' if t.get('has_richsync') == 1 else 'line' if t.get('has_subtitles') == 1 \
            else 'plain' if t.get('has_lyrics') == 1 else None
        if not hint:
            return None
        return result(self.name, t.get('track_id'), t.get('track_name'), t.get('artist_name'), t.get('album_name'),
                      t.get('track_length'), hint=hint)

    def _tracks(self, params):
        body = self._call('track.search', {**params, 'page_size': 10, 'page': 1, 's_track_rating': 'desc', 'f_has_lyrics': 1})
        return [r for r in map(self._track, (body or {}).get('track_list') or []) if r]

    def search(self, query):
        # plain q ignores the text and returns popular tracks
        return self._tracks({'q_track_artist': query})

    def candidates(self, q):
        return self._tracks({'q_track': q['track'], 'q_artist': q['artist']}) or super().candidates(q)

    def get(self, id):
        body = self._call('track.get', {'track_id': id})
        r = body and self._track(body)
        return self.load(r) if r else None

    def load(self, r):
        if loaded(r):
            return r
        hint = rank(r.get('hint'))
        if hint >= 2:
            body = self._call('track.richsync.get', {'track_id': r['id']})
            synced = parse_richsync(((body or {}).get('richsync') or {}).get('richsync_body'))
            if synced:
                return with_lyrics(r, synced)
        if hint >= 1:
            body = self._call('track.subtitle.get', {'track_id': r['id'], 'subtitle_format': 'lrc'})
            synced = parse_lrc(((body or {}).get('subtitle') or {}).get('subtitle_body'))
            if synced:
                return with_lyrics(r, synced)
        body = self._call('track.lyrics.get', {'track_id': r['id']})
        plain = ((body or {}).get('lyrics') or {}).get('lyrics_body') or ''
        plain = '\n'.join(l for l in plain.splitlines() if not l.startswith('*******')).strip()
        return with_lyrics(r, plain=plain) if plain else None


def parse_richsync(body):
    """`[{"ts": 10.23, "l": [{"c": "The", "o": 0.17}, ...], "x": "The club"}]`, seconds, word offsets from the line start."""
    lines = []
    for line in json.loads(body) if body else []:
        start = float(line.get('ts') or 0)
        words = [(round((start + float(w.get('o') or 0)) * 1000), w.get('c') or '') for w in line.get('l') or []]
        lines.append(line_of(start * 1000, words) if words else {'t': int(start * 1000), 'text': line.get('x') or '', 'words': []})
    return lines


class KuGou(Provider):
    """Unofficial KuGou lyrics api, lyrics come as krc which are always word timed."""
    name = 'kugou'
    API = 'https://lyrics.kugou.com'
    KEY = (64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)
    _LINE = re.compile(r'^\[(\d+),(\d+)\]')
    _WORD = re.compile(r'<(\d+),(\d+),-?\d+>')
    _TAG = re.compile(r'^\[(ti|ar|al):(.*)\]$')

    def search(self, query):
        # the lyrics search only understands "artist - title", the song search takes any text
        res = self.http.json('http://mobilecdn.kugou.com/api/v3/search/song', {
            'format': 'json', 'keyword': query, 'page': 1, 'pagesize': 10, 'showtype': 1})
        return [result(self.name, s.get('hash'), s.get('songname'), s.get('singername'), s.get('album_name'),
                       s.get('duration'), hint='word')
                for s in ((res or {}).get('data') or {}).get('info') or [] if s.get('hash')]

    def _lyrics_search(self, params, duration):
        res = self.http.json(f'{self.API}/search', {'ver': 1, 'man': 'yes', 'client': 'pc', **params,
                                                     'duration': duration * 1000 if duration else None})
        return (res or {}).get('candidates') or []

    def candidates(self, q):
        # the lyrics search ranks the official lyrics first when given "artist - title", the song search ranks remixes high
        found = self._lyrics_search({'keyword': ' - '.join(x for x in (q['artist'], q['track']) if x)}, q.get('duration'))
        return [result(self.name, f'{c.get("id")}|{c.get("accesskey")}', c.get('song'), c.get('singer'),
                       duration=(c.get('duration') or 0) // 1000, hint='word') for c in found]

    def get(self, id):
        return self.load(result(self.name, id))

    def load(self, r):
        """Ids are "lyricsId|accessKey" from candidates() or a song hash from search()."""
        if loaded(r):
            return r
        id, _, key = r['id'].partition('|')
        if not key:
            found = self._lyrics_search({'hash': id}, r['duration'])
            if not found:
                return None
            id, key = found[0].get('id'), found[0].get('accesskey')
        res = self.http.json(f'{self.API}/download', {'ver': 1, 'client': 'pc', 'id': id, 'accesskey': key,
                                                       'fmt': 'krc', 'charset': 'utf8'})
        content = (res or {}).get('content')
        if not content:
            return None
        text = decode_krc(base64.b64decode(content))
        synced = parse_krc(text)
        if not synced:
            return None
        tags = {m.group(1): m.group(2) for m in (self._TAG.match(l.strip()) for l in text.splitlines()) if m}
        r = with_lyrics(r, synced)
        for field, tag in (('track', 'ti'), ('artist', 'ar'), ('album', 'al')):
            r[field] = r[field] or tags.get(tag, '')
        return r


def decode_krc(raw):
    """"krc1" header, then zlib data xor'ed with a fixed key."""
    data = bytes(b ^ KuGou.KEY[i % 16] for i, b in enumerate(raw[4:]))
    return zlib.decompress(data).decode('utf-8').lstrip('\ufeff')


def parse_krc(text):
    """`[lineStartMs,lineDurMs]<wordOffsetMs,wordDurMs,0>word<...>word`, word offsets are from the line start."""
    lines = []
    for raw in (text or '').splitlines():
        m = KuGou._LINE.match(raw)
        if not m:
            continue
        start = int(m.group(1))
        stamps = list(KuGou._WORD.finditer(raw, m.end()))
        words = [(start + int(s.group(1)), raw[s.end():stamps[i + 1].start() if i + 1 < len(stamps) else len(raw)])
                 for i, s in enumerate(stamps)]
        lines.append(line_of(start, words))
    lines.sort(key=lambda l: l['t'])
    return lines


class YoutubeMusic(Provider):
    """Lyrics YouTube Music shows for a video, so the match is exact and there is no text search.
    Region locked: outside YouTube Music countries every song comes back without lyrics."""
    name = 'youtube_music'
    API = 'https://music.youtube.com/youtubei/v1'
    WEB_VERSION = '1.20241127.01.00'
    ANDROID_VERSION = '7.21.50'
    _BROWSE_ID = re.compile(r'"browseId"\s*:\s*"(MPLYt[^"]+)"')

    def _post(self, endpoint, android, payload):
        if android:
            client = {'clientName': 'ANDROID_MUSIC', 'clientVersion': self.ANDROID_VERSION, 'androidSdkVersion': 34}
            headers = {'User-Agent': f'com.google.android.apps.youtube.music/{self.ANDROID_VERSION} (Linux; U; Android 14) gzip'}
        else:
            client = {'clientName': 'WEB_REMIX', 'clientVersion': self.WEB_VERSION}
            headers = {'Origin': 'https://music.youtube.com'}
        return self.http.request(f'{self.API}/{endpoint}', {'prettyPrint': 'false'}, headers=headers,
                                 json_body={**payload, 'context': {'client': {**client, 'hl': 'en'}}})

    def search(self, query):
        return []

    def find(self, q, wanted):
        return self.get(q['video_id']) if q.get('video_id') else None

    def get(self, id):
        m = self._BROWSE_ID.search(self._post('next', False, {'videoId': id}) or '')
        if not m:
            return None
        # only the android client returns timestamps
        timed = find_key(json.loads(self._post('browse', True, {'browseId': m.group(1)}) or '{}'), 'timedLyricsData')
        if timed:
            synced = sorted(({'t': int((l.get('cueRange') or {}).get('startTimeMilliseconds') or 0),
                              'text': (l.get('lyricLine') or '').strip(), 'words': []} for l in timed),
                            key=lambda l: l['t'])
            return with_lyrics(result(self.name, id), synced)
        shelf = find_key(json.loads(self._post('browse', False, {'browseId': m.group(1)}) or '{}'), 'musicDescriptionShelfRenderer')
        plain = ''.join(run.get('text', '') for run in ((shelf or {}).get('description') or {}).get('runs') or [])
        return with_lyrics(result(self.name, id), plain=plain) if plain.strip() else None


def find_key(node, key):
    """Depth first search, the renderer nesting changes often but the key names stay."""
    if isinstance(node, dict):
        if key in node:
            return node[key]
        node = list(node.values())
    if isinstance(node, list):
        for v in node:
            found = find_key(v, key)
            if found is not None:
                return found
    return None


# ----- entry points -----

def file_token_store(cache_dir):
    """Reads and writes the token the way yt-dlp's cache does (`<cache dir>/lyrics/musixmatch_token.json`),
    so the app's searches and the plugin inside yt-dlp share one token."""
    path = os.path.join(cache_dir, 'lyrics', 'musixmatch_token.json') if cache_dir else None

    def load():
        try:
            with open(path, encoding='utf-8') as f:
                data = json.load(f)
            return data.get('data') if isinstance(data, dict) else data
        except (OSError, TypeError, ValueError):
            return None

    def store(token):
        if path:
            os.makedirs(os.path.dirname(path), exist_ok=True)
            with open(path, 'w', encoding='utf-8') as f:
                json.dump({'yt-dlp_version': 'lyrics_core', 'data': token}, f)

    return load, store


class Lyrics:
    def __init__(self, http=None, token_store=None):
        http = http or Http()
        self.providers = {
            'lrclib': LrcLib(http),
            'lrcred': LrcRed(http),
            'netease': NetEase(http),
            'musixmatch': Musixmatch(http, token_store or file_token_store(None)),
            'kugou': KuGou(http),
            'youtube_music': YoutubeMusic(http),
        }

    def provider(self, name):
        return self.providers.get(name) or self.providers['lrclib']

    def search(self, provider, query, video_id=None):
        """Search tab results. The first few without a known level are loaded so the list can show it,
        those that turn out to have no lyrics are dropped."""
        if provider == 'youtube_music':
            r = video_id and self.providers[provider].get(video_id)
            return [r] if r else []
        # an empty query makes some providers list featured songs, which would show as matches
        if not (query or '').strip():
            return []
        p = self.provider(provider)
        out = []
        for i, r in enumerate(p.search(query)):
            if not level_of(r) and i < LOAD_FOR_LEVEL:
                try:
                    r = p.load(r)
                except Exception:
                    r = None
            if r:
                out.append(r)
        return out

    def load(self, r):
        return self.provider(r.get('provider')).load(r)

    def get(self, provider, id):
        # blank provider is an id picked before there were providers, those are lrclib ids
        return self.provider(provider or 'lrclib').get(id)

    def find(self, track, artist='', album='', duration=0, video_id=None, prefer=DEFAULT_PROVIDER, wanted='line', log=None):
        """Preferred provider first, then the others in PROVIDERS order.
        Stops at the first match reaching `wanted`, otherwise returns the most detailed match found."""
        artist = clean_artist(artist)
        q = {'track': (track or '').strip(), 'artist': artist, 'album': album,
             'duration': int(duration or 0), 'video_id': video_id}
        prefer = prefer if prefer in PROVIDERS else DEFAULT_PROVIDER
        order = [prefer] + [p for p in PROVIDERS if p != prefer]
        best = None
        for name in order:
            if name == 'youtube_music' and not video_id:
                continue
            # without a title (item data not loaded) only the video id can match, searching would pick a random song
            if name != 'youtube_music' and not q['track']:
                continue
            try:
                found = self.providers[name].find(q, wanted)
            except Exception as e:
                if log:
                    log(f'{name}: {e}')
                continue
            level = found and level_of(found)
            if not level:
                continue
            if rank(level) >= rank(wanted):
                return found
            if best is None or rank(level) > rank(level_of(best)):
                best = found
        return best


def main(argv):
    import argparse
    parser = argparse.ArgumentParser()
    parser.add_argument('--cache', help="yt-dlp's cache dir, where the musixmatch token is kept")
    sub = parser.add_subparsers(dest='cmd', required=True)
    s = sub.add_parser('search')
    s.add_argument('provider')
    s.add_argument('query')
    s.add_argument('--video')
    sub.add_parser('load').add_argument('result')
    g = sub.add_parser('get')
    g.add_argument('provider')
    g.add_argument('id')
    f = sub.add_parser('find')
    # --title is a video title, parsed for artist and track with --artist as the uploader. --track is exact metadata
    for arg in ('--title', '--track', '--artist', '--album', '--video', '--prefer', '--level'):
        f.add_argument(arg, default='')
    f.add_argument('--duration', type=int, default=0)
    args = parser.parse_args(argv)

    lyrics = Lyrics(token_store=file_token_store(args.cache))
    try:
        if args.cmd == 'search':
            out = lyrics.search(args.provider, args.query, args.video)
        elif args.cmd == 'load':
            out = lyrics.load(json.loads(args.result))
        elif args.cmd == 'get':
            out = lyrics.get(args.provider, args.id)
        else:
            artist, track = parse_title(args.title, args.artist) if args.title else (clean_artist(args.artist), args.track)
            out = lyrics.find(track, artist, args.album, args.duration, args.video or None,
                              args.prefer or DEFAULT_PROVIDER, args.level or 'line', log=lambda m: print(m, file=sys.stderr))
            # what was searched for, so the app's search box can start from it
            print(json.dumps({'result': out, 'query': f'{artist} {track}'.strip()}))
            return
        print(json.dumps({'result': out}))
    except Exception as e:
        print(json.dumps({'error': str(e) or type(e).__name__}))


if __name__ == '__main__':
    main(sys.argv[1:])
