"""Position subtitle lines and their furigana in ASS script coordinates.

Every subtitle line becomes one ``{\\an1\\pos(x,y)}`` event (bottom-left anchored, so glyph
origins are exactly where we computed them) and every furigana becomes a ``{\\an2\\pos(x,y)}``
event centred over its kanji.  All coordinates are in PlayResX x PlayResY script pixels.
"""

from __future__ import annotations

from dataclasses import dataclass, field, replace

from .fonts import FontMetrics
from .reading import Segment

__all__ = ["RenderOptions", "Placement", "CueLayout", "Layouter", "wrap_text"]


@dataclass
class RenderOptions:
    play_res_x: int = 1920
    play_res_y: int = 1080
    font_name: str = ""               # "" = first installed of fonts.PREFERRED_FONTS
    font_file: str | None = None      # explicit font file for measuring (else looked up by name)
    font_index: int = 0               # face index inside a .ttc collection
    bold: bool = True
    font_size: float = 64.0           # main text Fontsize (script pixels)
    ruby_ratio: float = 0.5           # furigana size relative to the main text
    margin_v: int = 40                # bottom (or top) margin
    margin_h: int = 60                # left/right margin
    ruby_gap: float = 0.05            # gap between kanji and furigana, x font_size
    line_gap: float = 0.10            # gap between a line and the furigana of the line below, x font_size
    primary_color: str = "#FFFFFF"
    ruby_color: str | None = None     # None: same as primary_color
    outline_color: str = "#000000"
    shadow_color: str = "#000000"
    shadow_alpha: int = 0x80          # 0 = opaque, 255 = invisible
    outline: float = 3.5
    shadow: float = 1.5
    ruby_outline: float | None = None  # None: scaled from outline
    ruby_shadow: float | None = None   # None: scaled from shadow
    # Second subtitle track (e.g. English), shown at the top of the screen.
    second_font: str = ""              # "" = same font as the Japanese text
    second_size: float = 52.0
    second_color: str = "#FFFFFF"

    def at_resolution(self, width: int, height: int) -> "RenderOptions":
        """Copy of these options (sizes given for a 1080-line frame) scaled for a width x height script."""
        k = height / 1080
        return replace(
            self,
            play_res_x=width,
            play_res_y=height,
            font_size=round(self.font_size * k, 2),
            second_size=round(self.second_size * k, 2),
            margin_v=round(self.margin_v * k),
            margin_h=round(self.margin_h * k),
            outline=round(self.outline * k, 2),
            shadow=round(self.shadow * k, 2),
            ruby_outline=None if self.ruby_outline is None else round(self.ruby_outline * k, 2),
            ruby_shadow=None if self.ruby_shadow is None else round(self.ruby_shadow * k, 2),
        )

    @property
    def ruby_size(self) -> float:
        return self.font_size * self.ruby_ratio

    @property
    def effective_ruby_outline(self) -> float:
        if self.ruby_outline is not None:
            return self.ruby_outline
        return round(max(1.0, self.outline * max(self.ruby_ratio, 0.55)), 2) if self.outline else 0.0

    @property
    def effective_ruby_shadow(self) -> float:
        if self.ruby_shadow is not None:
            return self.ruby_shadow
        return round(self.shadow * max(self.ruby_ratio, 0.6), 2)


@dataclass
class Placement:
    kind: str       # "main", "ruby", or "second" (top track; text lines joined with "\n", y = top)
    text: str
    x: float
    y: float
    scale: float = 1.0  # extra \fscx/\fscy factor (used to shrink over-long lines)


@dataclass
class CueLayout:
    placements: list[Placement] = field(default_factory=list)
    top: float = 0.0      # visual extent, used to avoid overlapping simultaneous cues
    bottom: float = 0.0


def _spread(items: list[tuple[float, float]], lo: float, hi: float, gap: float) -> list[float]:
    """Move intervals (centre, width), given in left-to-right order, so none overlap.

    Overlapping neighbours are merged into clusters laid out edge to edge, each cluster placed
    where it best matches its members' desired positions (least squares), then clamped to [lo, hi].
    """
    clusters: list[dict] = []
    for i, (centre, width) in enumerate(items):
        clusters.append({"idx": [i], "width": width, "sum": centre - width / 2, "left": centre - width / 2})
        while len(clusters) > 1:
            a, b = clusters[-2], clusters[-1]
            if a["left"] + a["width"] + gap <= b["left"] + 1e-6:
                break
            shift = a["width"] + gap
            a["sum"] += b["sum"] - shift * len(b["idx"])
            a["idx"] += b["idx"]
            a["width"] += gap + b["width"]
            a["left"] = a["sum"] / len(a["idx"])
            clusters.pop()
    centres = [0.0] * len(items)
    for cl in clusters:
        left = max(lo, min(cl["left"], hi - cl["width"]))
        for j in cl["idx"]:
            w = items[j][1]
            centres[j] = left + w / 2
            left += w + gap
    return centres


def _avoid_shift(top: float, bottom: float, avoid, gap: float, downward: bool) -> float:
    """How far to move [top, bottom] so it doesn't overlap any (top, bottom) in ``avoid``."""
    dy = 0.0
    for _ in range(64):
        hits = [(t, b) for t, b in (avoid or []) if t < bottom + dy + gap and b > top + dy - gap]
        if not hits:
            break
        if downward:
            dy = max(b for _t, b in hits) + gap - top
        else:
            dy = min(t for t, _b in hits) - gap - bottom
    return dy


def wrap_text(m: FontMetrics, text: str, size: float, max_width: float) -> list[str]:
    """Break ``text`` into lines no wider than ``max_width``, as evenly long as possible.

    Words are split at spaces; text without spaces (e.g. Chinese) is split between characters.
    """
    if m.width(text, size) <= max_width:
        return [text]
    words, joiner = (text.split(), " ") if " " in text.strip() else (list(text), "")
    if len(words) < 2:
        return [text]
    widths = [m.width(w, size) for w in words]
    space = m.width(joiner, size) if joiner else 0.0

    def greedy(limit: float) -> list[list[str]]:
        lines, cur, cur_w = [], [], 0.0
        for w, ww in zip(words, widths):
            grown = ww if not cur else cur_w + space + ww
            if cur and grown > limit:
                lines.append(cur)
                cur, cur_w = [w], ww
            else:
                cur.append(w)
                cur_w = grown
        lines.append(cur)
        return lines

    count = len(greedy(max_width))
    lo, hi = max(widths), max_width  # narrowest width that still needs only `count` lines
    for _ in range(24):
        mid = (lo + hi) / 2
        if len(greedy(mid)) <= count:
            hi = mid
        else:
            lo = mid
    return [joiner.join(line) for line in greedy(hi)]


class Layouter:
    def __init__(
        self, opts: RenderOptions, main: FontMetrics, ruby: FontMetrics, second: FontMetrics | None = None
    ) -> None:
        self.opts, self.main, self.ruby = opts, main, ruby
        self.second = second or main

    def layout_second(self, lines: list[str], avoid: list[tuple[float, float]] | None = None) -> CueLayout:
        """Lay out a cue of the second (e.g. English) track at the top of the screen."""
        o, m = self.opts, self.second
        max_w = o.play_res_x - 2 * o.margin_h
        wrapped = [w for line in lines for w in wrap_text(m, line, o.second_size, max_w)]
        if not wrapped:
            return CueLayout()
        widest = max(m.width(t, o.second_size) for t in wrapped)
        s = min(1.0, max_w / widest) if widest > 0 else 1.0  # a single over-long word
        top = float(o.margin_v)
        bottom = top + len(wrapped) * o.second_size * s
        dy = _avoid_shift(top, bottom, avoid, o.line_gap * o.font_size, downward=True)
        return CueLayout([Placement("second", "\n".join(wrapped), o.play_res_x / 2, top + dy, s)],
                         top + dy, bottom + dy)

    def _vertical(self, s: float) -> dict[str, float]:
        """Vertical offsets relative to the bottom of a line's main text box (y grows downward)."""
        o, m, r = self.opts, self.main, self.ruby
        size_m = o.font_size * s
        size_r = size_m * o.ruby_ratio
        km, kr = m.scale(size_m), r.scale(size_r)
        kanji_ink_top = -size_m + (m.ascent - m.kanji_top) * km
        main_ink_bottom = -(m.descent + m.kanji_bottom) * km
        ruby_ink_bottom = kanji_ink_top - o.ruby_gap * size_m
        ruby_baseline = ruby_ink_bottom + r.kana_bottom * kr
        ruby_box_bottom = ruby_baseline + r.descent * kr
        ruby_ink_top = ruby_baseline - r.kana_top * kr
        return {
            "ruby_y": ruby_box_bottom,
            "top": ruby_ink_top,
            "bottom": main_ink_bottom,
            "pitch": main_ink_bottom - ruby_ink_top + o.line_gap * size_m,
            "gap": o.line_gap * size_m,
        }

    def layout_cue(
        self,
        lines: list[list[Segment]],
        alignment: int = 2,
        avoid: list[tuple[float, float]] | None = None,
    ) -> CueLayout:
        o = self.opts
        if not lines:
            return CueLayout()
        texts = ["".join(seg.text for seg in segs) for segs in lines]

        # Shrink the whole cue if its longest line would not fit on screen.
        max_w = o.play_res_x - 2 * o.margin_h
        widest = max(self.main.width(t, o.font_size) for t in texts)
        s = min(1.0, max_w / widest) if widest > 0 else 1.0
        size_m, size_r = o.font_size * s, o.ruby_size * s
        v = self._vertical(s)

        n = len(lines)
        valign = "top" if alignment in (7, 8, 9) else "middle" if alignment in (4, 5, 6) else "bottom"
        halign = "left" if alignment in (1, 4, 7) else "right" if alignment in (3, 6, 9) else "center"
        if valign == "bottom":
            first_y = o.play_res_y - o.margin_v - (n - 1) * v["pitch"]
        elif valign == "top":
            first_y = o.margin_v - v["top"]
        else:
            block = (n - 1) * v["pitch"] + v["bottom"] - v["top"]
            first_y = (o.play_res_y - block) / 2 - v["top"]
        ys = [first_y + i * v["pitch"] for i in range(n)]
        top, bottom = ys[0] + v["top"], ys[-1] + v["bottom"]

        # Move out of the way of other subtitles that are on screen at the same time.
        dy = _avoid_shift(top, bottom, avoid, v["gap"], downward=valign == "top")

        layout = CueLayout(top=top + dy, bottom=bottom + dy)
        for segs, text, y in zip(lines, texts, ys):
            y += dy
            pos = self.main.positions(text, size_m)
            width = pos[-1]
            if halign == "left":
                left = o.margin_h
            elif halign == "right":
                left = o.play_res_x - o.margin_h - width
            else:
                left = (o.play_res_x - width) / 2
            layout.placements.append(Placement("main", text, left, y, s))

            rubies: list[tuple[str, float, float]] = []
            i = 0
            for seg in segs:
                j = i + len(seg.text)
                if seg.ruby:
                    centre = left + (pos[i] + pos[j]) / 2
                    rubies.append((seg.ruby, centre, self.ruby.width(seg.ruby, size_r)))
                i = j
            if rubies:
                # Keep neighbouring furigana from running together (a quarter of a kana apart).
                centres = _spread([(c, w) for _r, c, w in rubies], 2.0, o.play_res_x - 2.0, 0.25 * size_r)
                for (ruby, _c, _w), cx in zip(rubies, centres):
                    layout.placements.append(Placement("ruby", ruby, cx, y + v["ruby_y"], s))
        return layout
