"""Run with: python -m unittest discover -s app/src/test/python"""
import os
import sys
import types
import unittest
from unittest import mock

PLUGIN = os.path.join(os.path.dirname(__file__), '../../main/assets/yt_dlp_plugins/sectionmerge/yt_dlp_plugins/postprocessor')


class PostProcessor:
    def __init__(self, downloader=None):
        self._downloader = downloader

    @classmethod
    def pp_key(cls):
        return cls.__name__[:-2].removeprefix('FFmpeg')


# yt-dlp isn't installed where the tests run
common, ffmpeg = types.ModuleType('yt_dlp.postprocessor.common'), types.ModuleType('yt_dlp.postprocessor.ffmpeg')
common.PostProcessor, ffmpeg.FFmpegConcatPP = PostProcessor, None
with mock.patch.dict(sys.modules, {
        'yt_dlp': types.ModuleType('yt_dlp'), 'yt_dlp.postprocessor': types.ModuleType('yt_dlp.postprocessor'),
        common.__name__: common, ffmpeg.__name__: ffmpeg}):
    sys.path.insert(0, os.path.abspath(PLUGIN))
    import sectionmerge as sm


class SectionTest(unittest.TestCase):
    def offset(self, start, end):
        segments = [(0, 36.3), (97.9, 106.7), (305, 357)]
        info = {'section_start': start, 'section_end': end, 'duration': 357, 'chapters': None,
                'sponsorblock_chapters': [{'start_time': a, 'end_time': b, 'category': 'x'} for a, b in segments]}
        original = info['sponsorblock_chapters']
        sm.SectionOffsetPP().run(info)
        # the other cuts of the video share the list
        self.assertEqual(original[0]['end_time'], 36.3)
        return info['duration'], [(round(c['start_time'], 1), round(c['end_time'], 1)) for c in info['sponsorblock_chapters']]

    def test_segments_move_to_the_cut(self):
        self.assertEqual(self.offset(50, 140), (90, [(47.9, 56.7)]))
        self.assertEqual(self.offset(180, 240), (60, []))
        self.assertEqual(self.offset(20, 100), (80, [(0, 16.3), (77.9, 80)]))
        self.assertEqual(self.offset(300, None), (57, [(5, 57)]))

    def test_not_a_cut(self):
        info = {'duration': 10, 'sponsorblock_chapters': [{'start_time': 1, 'end_time': 2}]}
        before = dict(info)
        sm.SectionOffsetPP().run(info)
        self.assertEqual(info, before)

    def test_merge_goes_before_tags_and_cover(self):
        def pp(name):
            return type(name, (PostProcessor,), {})()
        downloader = types.SimpleNamespace(_pps={'post_process': [pp('FFmpegExtractAudioPP'), pp('ModifyChaptersPP'), pp('FFmpegMetadataPP')]})
        merge = sm.SectionMergePP(downloader, count='2')
        merge.run({})
        merge.run({})
        self.assertEqual([p.pp_key() for p in downloader._pps['post_process']], ['ExtractAudio', 'ModifyChapters', '_SectionConcat', 'Metadata'])


if __name__ == '__main__':
    unittest.main()
