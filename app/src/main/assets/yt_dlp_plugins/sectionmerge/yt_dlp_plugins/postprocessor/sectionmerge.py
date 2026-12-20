import atexit
import contextlib
import os
import shutil

from yt_dlp.postprocessor.common import PostProcessor
from yt_dlp.postprocessor.ffmpeg import FFmpegConcatPP


def shift_chapters(chapters, start, end):
    """The chapters inside start-end, with times counted from start."""
    return [
        {**c, 'start_time': max(c['start_time'], start) - start, 'end_time': min(c['end_time'], end) - start}
        for c in chapters or [] if c['start_time'] < end and c['end_time'] > start]


class SectionOffsetPP(PostProcessor):
    """Moves chapters and SponsorBlock segments to the timeline of the --download-sections cut.

    yt-dlp keeps them on the timeline of the whole video, so ModifyChapters would remove
    the wrong parts of the cut. Has to run in before_dl, the first stage that is per cut.
    """

    def run(self, info):
        start, end = info.get('section_start'), info.get('section_end') or info.get('duration')
        if start is None or not end:
            return [], info
        for key in ('chapters', 'sponsorblock_chapters'):
            if info.get(key):
                info[key] = shift_chapters(info[key], start, end)
        info['duration'] = end - start
        return [], info


class SectionMergePP(PostProcessor):
    """Merges every downloaded --download-sections cut into a single file.

    yt-dlp has no "all downloads finished" hook, so the number of expected
    sections is passed in as `count` and the merge runs on the last one.
    Has to run in before_dl, where it puts the merge in its place among the other postprocessors.
    """

    # these work on the finished file. Everything before them (conversion, crop, SponsorBlock) is done for each cut
    _AFTER_MERGE = ('Metadata', 'EmbedThumbnail', 'SplitChapters', 'XAttrMetadata', 'Exec')

    def __init__(self, downloader=None, count=0, **kwargs):
        super().__init__(downloader)
        self._count = int(count)
        self._placed = False

    def run(self, info):
        if self._count > 1 and not self._placed:
            self._placed = True
            pps = self._downloader._pps['post_process']
            index = next((i for i, pp in enumerate(pps) if pp.pp_key() in self._AFTER_MERGE), len(pps))
            pps.insert(index, _SectionConcatPP(self._downloader, self._count))
        return [], info


class _SectionConcatPP(PostProcessor):
    def __init__(self, downloader, count):
        super().__init__(downloader)
        self._count = count
        self._files = []
        self._copies = []
        atexit.register(self._delete_copies)

    def _delete_copies(self):
        for file in self._copies:
            with contextlib.suppress(OSError):
                os.remove(file)

    def run(self, info):
        self._files.append(info['filepath'])
        base, ext = os.path.splitext(info['filepath'])
        if len(self._files) < self._count:
            # the cut still gets its own tags and cover after this, and then it doesn't fit with the others
            self._copies.append(f'{base}.cut{ext}')
            shutil.copyfile(info['filepath'], self._copies[-1])
            return [], info

        out = f'{os.path.splitext(self._files[0])[0]} [merged]{ext}'
        self.to_screen('Merging cuts into one...')
        FFmpegConcatPP(self._downloader).concat_files([*self._copies, info['filepath']], out)
        self._delete_copies()

        # delete the individual cuts and point the final result to the merged file
        info['filepath'] = out
        # these are only of the last cut
        info['chapters'] = None
        return self._files, info
