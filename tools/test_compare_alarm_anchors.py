"""Focused checks for RC23 footer glyph visibility and raster gates."""

import unittest

from compare_alarm_anchors import compare_glyph, compare_silhouettes, rc23_footer_glyph_visibility


class Rc23FooterGlyphComparatorTest(unittest.TestCase):
    def test_action_glyph_presence_matches_expanded_mixed_and_minimized_states(self):
        self.assertEqual({
            "hideAllBell": False,
            "hideAllChevron": False,
            "restoreBell": False,
            "restoreChevron": False,
        }, rc23_footer_glyph_visibility(0, 0))
        self.assertEqual({
            "hideAllBell": True,
            "hideAllChevron": True,
            "restoreBell": False,
            "restoreChevron": False,
        }, rc23_footer_glyph_visibility(3, 0))
        self.assertEqual({
            "hideAllBell": False,
            "hideAllChevron": True,
            "restoreBell": True,
            "restoreChevron": True,
        }, rc23_footer_glyph_visibility(2, 1))
        self.assertEqual({
            "hideAllBell": False,
            "hideAllChevron": False,
            "restoreBell": True,
            "restoreChevron": True,
        }, rc23_footer_glyph_visibility(0, 3))

    def test_raster_silhouette_comparator_keeps_bidirectional_match_gate(self):
        glyph = {(x, 6) for x in range(5, 19)} | {(12, y) for y in range(4, 21)}
        compare_silhouettes(glyph, set(glyph), "same glyph")
        with self.assertRaisesRegex(ValueError, "glyph silhouette differs"):
            compare_silhouettes(glyph, {(x, 4) for x in range(4, 20)}, "different glyph")

    def test_invisible_glyph_reports_fixture_and_render_side(self):
        blank = ([bytes(24 * 3)] * 24, 3)
        bounds = {"x": 0, "y": 0, "w": 24, "h": 24}
        with self.assertRaisesRegex(ValueError, "icon-gallery storage reference: visual silhouette has no visible glyph"):
            compare_glyph(blank, bounds, blank, bounds, "icon-gallery storage")


if __name__ == "__main__":
    unittest.main()
