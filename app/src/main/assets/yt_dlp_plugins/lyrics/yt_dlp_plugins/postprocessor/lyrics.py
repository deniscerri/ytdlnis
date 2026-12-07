import os
import re

from yt_dlp.networking import Request
from yt_dlp.networking.exceptions import HTTPError, TransportError
from yt_dlp.postprocessor.common import PostProcessor

from .lyrics_core import Http, Lyrics, level_of, parse_lrc, parse_title, render

_WORD_STAMP = re.compile(r'<\d+:\d+(?:\.\d+)?>')


def embed(path, text, synced):
    ext = os.path.splitext(path)[1].lower().lstrip('.')

    if ext == 'mp3':
        from mutagen.id3 import ID3, ID3NoHeaderError, SYLT, USLT
        try:
            tags = ID3(path)
        except ID3NoHeaderError:
            tags = ID3()
        tags.delall('USLT')
        tags.delall('SYLT')
        tags.add(USLT(encoding=3, lang='eng', desc='', text=text))
        if synced:
            tags.add(SYLT(encoding=3, lang='eng', format=2, type=1, desc='',
                          text=[(l['text'], l['t']) for l in synced]))
        tags.save(path)
    elif ext in ('m4a', 'mp4'):
        from mutagen.mp4 import MP4
        audio = MP4(path)
        if audio.tags is None:
            audio.add_tags()
        audio.tags['\xa9lyr'] = [text]
        audio.save()
    elif ext in ('opus', 'ogg', 'oga', 'flac'):
        import mutagen
        audio = mutagen.File(path)
        if audio is None:
            raise ValueError('unsupported file')
        audio['lyrics'] = [text]
        audio.save()
    else:
        raise ValueError(f'embedding lyrics is not supported for .{ext} files')


class LyricsPP(PostProcessor):
    """Finds lyrics and embeds them into the audio file.

    Lookup errors are reported as warnings, the download is kept without lyrics.

    Must run with when=after_move: post_process plugins run before audio
    extraction, so the file would still be the original webm/m4a stream.

    Args (all optional):
      provider  provider of `id`
      id        lyrics picked in the app, skips matching and is written at its own detail
      prefer    provider tried first when matching (lrcred)
      level     detail wanted: plain, line or word (line). Providers are tried until one has it,
                and the lyrics are written at this detail or lower (word = enhanced LRC)
      offset    milliseconds added to every synced timestamp
      embed     1/0 write the lyrics into the file tags
      lrc       1/0 save a .lrc file next to the audio file when the lyrics are synced

    The Musixmatch token is kept in yt-dlp's cache (lyrics/musixmatch_token).
    """

    def __init__(self, downloader=None, provider='', id=None, prefer='lrcred', level='line',
                 offset=0, embed=1, lrc=0, **kwargs):
        super().__init__(downloader)
        self._provider = provider
        self._id = id if id and id != '0' else None
        self._prefer = prefer
        self._level = level
        self._offset = int(offset or 0)
        self._embed = str(embed) != '0'
        self._lrc = str(lrc) == '1'

    def _fetch(self, url, data, headers):
        # yt-dlp's urlopen: uses its certifi bundle, proxy and --no-check-certificates; bare urllib fails SSL on Android
        try:
            with self._downloader.urlopen(Request(url, data=data, headers=headers)) as res:
                return res.status, res.read().decode('utf-8'), None
        except HTTPError as e:
            return e.status, '', e.response.headers.get('Retry-After')
        except TransportError as e:
            # the shared retry handles OSError
            raise OSError(str(e)) from e

    def _token_store(self):
        cache = self._downloader.cache
        return (lambda: cache.load('lyrics', 'musixmatch_token'),
                lambda token: cache.store('lyrics', 'musixmatch_token', token))

    @staticmethod
    def _artist(info):
        artist = info.get('artist') or ''
        if not artist and info.get('artists'):
            artist = info['artists'][0]
        return artist or info.get('uploader') or info.get('channel') or ''

    def run(self, info):
        path = info.get('filepath')
        if not path or not os.path.exists(path):
            return [], info

        lyrics = Lyrics(Http(self._fetch), self._token_store())
        result = None
        level = self._level
        try:
            if self._id:
                result = lyrics.get(self._provider, self._id)
                # lyrics picked in the app are written at their own detail, `level` only steers the search
                level = result and level_of(result) or level
            if not result:
                # yt-dlp's track metadata is exact, a plain video title has to be parsed for artist and track
                if info.get('track'):
                    artist, track = self._artist(info), info['track']
                else:
                    artist, track = parse_title(info.get('title'), self._artist(info))
                result = lyrics.find(
                    track, artist, info.get('album') or '',
                    info.get('duration') or 0,
                    info.get('id') if info.get('extractor_key') == 'Youtube' else None,
                    self._prefer, self._level, log=self.report_warning)
        except Exception as e:
            self.report_warning(f'Could not fetch lyrics: {e}')

        if not result:
            self.to_screen('No lyrics found')
            return [], info

        text = render(result, level, self._offset)
        # SYLT holds one entry per line, without the word stamps
        synced = [dict(l, text=_WORD_STAMP.sub('', l['text'])) for l in parse_lrc(text)]
        self.to_screen(f'Lyrics from {result["provider"]} ({level_of(result)}): {result["artist"]} - {result["track"]}')

        # Only mp3 has a real synced tag (SYLT). Everywhere else players expect
        # LRC text, with timestamps, inside the regular lyrics tag.
        if self._embed:
            try:
                embed(path, text, synced)
                self.to_screen('Embedded lyrics' + (' (synced, LRC)' if synced else ' (plain)'))
            except Exception as e:
                self.report_warning(f'Could not embed lyrics: {e}')

        if self._lrc and synced:
            lrc_path = os.path.splitext(path)[0] + '.lrc'
            try:
                with open(lrc_path, 'w', encoding='utf-8') as f:
                    f.write(text)
                self.to_screen(f'Saved {os.path.basename(lrc_path)}')
            except OSError as e:
                self.report_warning(f'Could not save lyrics file: {e}')

        return [], info
