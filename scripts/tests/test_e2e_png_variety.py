"""Regression tests for the pixel check of the E2E form-screenshot case.

The runner used to accept a picture because its resource name ended in
``-windowCapture.png``. On the test stand that name came back on a 1242x907 frame
that was 99.89 per cent black with one row of pixels at its top, so the name
proved nothing and a blank surface passed as a form. The check that replaced it
decodes the PNG and reads its pixels; these tests build PNGs with the standard
library and hold that check in place.
"""
import importlib.util
import pathlib
import struct
import unittest
import zlib

SCRIPT = pathlib.Path(__file__).resolve().parents[2] / "tests" / "e2e" / "run_e2e_tests.py"
SPEC = importlib.util.spec_from_file_location("run_e2e_tests", SCRIPT)
RUNNER = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(RUNNER)


def png(width, height, colour_at, filters=None):
    """Encodes an 8-bit RGBA PNG, one IDAT, no interlacing.

    ``colour_at(x, y)`` answers the pixel. ``filters`` gives the scanline filter
    for a row, defaulting to 0 - which is what SWT writes - so the decoder's other
    four paths can be exercised by the same picture.
    """
    rows = [bytearray() for _ in range(height)]
    for y in range(height):
        rows[y].append(0)
        for x in range(width):
            rows[y].extend(colour_at(x, y))
            rows[y].append(255)

    # Each row's first byte is its filter type; that byte is not filtered itself.
    previous = bytearray(width * 4)
    for y in range(height):
        filter_type = 0 if filters is None else filters(y)
        raw = bytearray(rows[y][1:])
        rows[y][0] = filter_type
        if filter_type == 2:
            for index in range(len(raw)):
                rows[y][index + 1] = (raw[index] - previous[index]) & 0xFF
        elif filter_type == 4:
            for index in range(len(raw)):
                left = raw[index - 4] if index >= 4 else 0
                up = previous[index]
                up_left = previous[index - 4] if index >= 4 else 0
                rows[y][index + 1] = (raw[index] - RUNNER._paeth(left, up, up_left)) & 0xFF
        previous = raw

    def chunk(kind, data):
        return (struct.pack(">I", len(data)) + kind + data
                + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF))

    header = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    body = zlib.compress(b"".join(bytes(row) for row in rows))
    return (RUNNER.PNG_SIGNATURE + chunk(b"IHDR", header)
            + chunk(b"IDAT", body) + chunk(b"IEND", b""))


def flat(colour):
    """A picture of one colour, ignoring the position."""
    return lambda x, y: colour


def drawn_form(x, y):
    """A form-like picture: a frame, a caption bar, tabs, fields and text.

    Nine colours, which is what even a sparse form costs: the page, the frame,
    the caption, a field, a field border, its text, a required marker, the tab
    strip and a scrollbar.
    """
    if x < 2 or y < 2 or x >= 318 or y >= 198:
        return (0x00, 0x00, 0x00)
    if y < 22:
        return (0x2F, 0x54, 0x96)
    if y < 26:
        return (0xE8, 0xE8, 0xE8)
    if x >= 306 and y >= 26:
        return (0xC8, 0xC8, 0xC8)
    field = (y - 28) // 40
    within = (y - 28) % 40
    if field < 4 and within < 24 and 20 <= x < 300:
        if within < 2 or x < 22 or x >= 298:
            return (0x40, 0x40, 0x40)
        if within < 8 and 26 <= x < 120 and (x % 6) < 4:
            return (0x00, 0x00, 0x00)
        if within < 10 and 22 <= x < 30:
            return (0xFF, 0x00, 0x00)
        return (0xF5, 0xF5, 0xF5)
    return (0xFF, 0xFF, 0xFF)


def black_with_one_row_at_the_top(x, y):
    """The frame the defect produced: black, with a strip of something at its top."""
    return (0x80, 0x80, 0x80) if y == 0 else (0x00, 0x00, 0x00)


class PictureVarietyTests(unittest.TestCase):
    def test_flat_frame_is_not_a_picture(self):
        for colour in [(0xFF, 0xFF, 0xFF), (0x00, 0x00, 0x00), (0x80, 0x80, 0x80)]:
            variety = RUNNER.picture_variety(png(64, 48, flat(colour)))
            self.assertEqual(1, variety.distinct)
            self.assertEqual(1.0, variety.dominant_share)
            self.assertFalse(variety.is_picture(), f"one colour {colour} is a blank surface")

    def test_the_defect_frame_is_not_a_picture(self):
        variety = RUNNER.picture_variety(png(640, 480, black_with_one_row_at_the_top))
        self.assertLessEqual(variety.distinct, 2)
        self.assertGreater(variety.dominant_share, 0.99)
        self.assertFalse(
            variety.is_picture(),
            "a frame 99.79 per cent black with one row at its top is what the tool used to hand "
            "over as a form")
        # The row is one in 480, and the share has to read it as one in 480 rather
        # than as a whole sampled row - otherwise a strip of several colours would
        # pass at one per cent.
        self.assertAlmostEqual(479 / 480, variety.dominant_share, places=3)

    def test_a_drawn_form_is_a_picture(self):
        variety = RUNNER.picture_variety(png(320, 200, drawn_form))
        self.assertGreaterEqual(variety.distinct, RUNNER.MIN_PICTURE_COLOURS)
        self.assertLess(variety.dominant_share, 0.9)
        self.assertTrue(variety.is_picture())
        self.assertEqual((320, 200), (variety.width, variety.height))

    def test_one_per_cent_of_content_is_kept(self):
        # A hundred-row frame with one row of seven colours on black: exactly the
        # threshold, which the check keeps because a whole row of something else is
        # a thin picture rather than an empty surface.
        stripes = [(0xFF, 0x00, 0x00), (0x00, 0xFF, 0x00), (0x00, 0x00, 0xFF),
                   (0xFF, 0xFF, 0x00), (0xFF, 0x00, 0xFF), (0x00, 0xFF, 0xFF),
                   (0xFF, 0xFF, 0xFF)]

        def content_row(x, y):
            return stripes[(x // 12) % len(stripes)] if y == 99 else (0x00, 0x00, 0x00)

        variety = RUNNER.picture_variety(png(100, 100, content_row))
        self.assertGreaterEqual(variety.distinct, RUNNER.MIN_PICTURE_COLOURS)
        self.assertLessEqual(variety.dominant_share, RUNNER.MAX_ONE_COLOUR_SHARE)
        self.assertTrue(variety.is_picture())

    def test_filtered_scanlines_decode_to_the_same_pixels(self):
        unfiltered = RUNNER.picture_variety(png(320, 200, drawn_form))
        filtered = RUNNER.picture_variety(
            png(320, 200, drawn_form, filters=lambda row: 4 if row % 2 else 2))
        self.assertEqual((unfiltered.distinct, unfiltered.dominant_share),
                         (filtered.distinct, filtered.dominant_share))

    def test_a_picture_that_is_not_rgb_or_rgba_is_refused(self):
        # A palette PNG (colour type 3) is not decoded: a guess at it would report
        # colours the picture does not have. The tool never writes one.
        header = struct.pack(">IIBBBBB", 4, 4, 8, 3, 0, 0, 0)

        def chunk(kind, data):
            return (struct.pack(">I", len(data)) + kind + data
                    + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF))

        palette_png = (RUNNER.PNG_SIGNATURE + chunk(b"IHDR", header)
                       + chunk(b"IDAT", zlib.compress(bytes(4 * (1 + 4))))
                       + chunk(b"IEND", b""))
        with self.assertRaises(ValueError):
            RUNNER.picture_variety(palette_png)

        with self.assertRaises(ValueError):
            RUNNER.picture_variety(b"not a png at all")


if __name__ == "__main__":
    unittest.main()
