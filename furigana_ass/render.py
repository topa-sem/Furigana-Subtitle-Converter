"""Draw subtitles the way an ASS renderer will, for the GUI's live preview.

Uses the same font file, metrics and layout as the converter and draws each character at the
exact position written to the .ass file, with libass-style shadow -> outline -> fill passes.
Requires Pillow.
"""

from __future__ import annotations

from PIL import Image, ImageDraw, ImageFont, ImageOps

from .fonts import FontMetrics
from .layout import Placement, RenderOptions

__all__ = ["render_frame", "text_bbox", "make_background"]


def _rgb(hex_rgb: str) -> tuple[int, int, int]:
    h = hex_rgb.strip().lstrip("#")
    if len(h) == 3:
        h = "".join(c * 2 for c in h)
    return int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16)


def make_background(width: int, height: int, mode: str = "dark", image_path: str | None = None) -> Image.Image:
    """A plain gradient ("dark"/"light") or a picture cropped to fill the frame."""
    if mode == "image" and image_path:
        with Image.open(image_path) as im:
            return ImageOps.fit(im.convert("RGB"), (width, height), Image.LANCZOS)
    top, bottom = ((34, 44, 58), (78, 92, 110)) if mode != "light" else ((236, 238, 240), (190, 196, 204))
    grad = Image.linear_gradient("L").resize((width, height))
    return Image.composite(Image.new("RGB", (width, height), bottom), Image.new("RGB", (width, height), top), grad)


def _style(opts: RenderOptions, p: Placement):
    if p.kind == "second":
        return opts.second_size * p.scale, opts.outline * p.scale, opts.shadow * p.scale, opts.second_color
    main = p.kind == "main"
    size = (opts.font_size if main else opts.ruby_size) * p.scale
    outline = (opts.outline if main else opts.effective_ruby_outline) * p.scale
    shadow = (opts.shadow if main else opts.effective_ruby_shadow) * p.scale
    color = opts.primary_color if main else (opts.ruby_color or opts.primary_color)
    return size, outline, shadow, color


def _lines(m: FontMetrics, p: Placement, size: float):
    """Yield (text, pen positions, left, right, box_top, box_bottom) for each line of a placement.

    main:   \\an1, (x, y) = bottom-left of the line box
    ruby:   \\an2, (x, y) = bottom-centre
    second: \\an8, (x, y) = top-centre of a block of "\\n"-separated lines, one box height apart
    """
    k = m.scale(size)
    rows = p.text.split("\n") if p.kind == "second" else [p.text]
    for i, row in enumerate(rows):
        pos = m.positions(row, size)
        if p.kind == "second":
            top = p.y + i * size
            bottom = top + size
            left = p.x - pos[-1] / 2
        else:
            top, bottom = p.y - size, p.y
            left = p.x if p.kind == "main" else p.x - pos[-1] / 2
        baseline = bottom - m.descent * k
        yield row, [(left + pos[j], baseline) for j in range(len(row))], left, left + pos[-1], top, bottom


def text_bbox(opts: RenderOptions, m: FontMetrics, placements: list[Placement],
              m2: FontMetrics | None = None) -> tuple[float, float, float, float]:
    """Bounding box (left, top, right, bottom) of all line boxes, in script pixels."""
    boxes = []
    for p in placements:
        size, outline, shadow, _c = _style(opts, p)
        pad = outline + shadow
        fm = (m2 or m) if p.kind == "second" else m
        for _row, _origins, left, right, top, bottom in _lines(fm, p, size):
            boxes.append((left - pad, top - pad, right + pad, bottom + pad))
    if not boxes:
        return 0, 0, opts.play_res_x, opts.play_res_y
    return min(b[0] for b in boxes), min(b[1] for b in boxes), max(b[2] for b in boxes), max(b[3] for b in boxes)


def render_frame(
    opts: RenderOptions,
    m: FontMetrics,
    placements: list[Placement],
    background: Image.Image | None = None,
    m2: FontMetrics | None = None,
) -> Image.Image:
    """Return a PlayResX x PlayResY RGB image with the placements drawn on ``background``.

    ``m`` is the Japanese font, ``m2`` the font of the second (English) track (default: ``m``).
    """
    if m.path is None:
        raise ValueError("font file not found")
    m2 = m2 if m2 is not None and m2.path is not None else m
    w, h = opts.play_res_x, opts.play_res_y
    frame = (background.copy() if background is not None else make_background(w, h)).convert("RGBA")
    shadow_alpha = 255 - opts.shadow_alpha
    fonts: dict[tuple, ImageFont.FreeTypeFont] = {}

    # Layer 0 (lines, English) is drawn before layer 1 (furigana), as in the .ass file.
    for kind in ("second", "main", "ruby"):
        group = [p for p in placements if p.kind == kind]
        if not group:
            continue
        shadow_layer = Image.new("L", (w, h), 0)
        outline_layer = Image.new("RGBA", (w, h), (0, 0, 0, 0))
        fill_layer = Image.new("RGBA", (w, h), (0, 0, 0, 0))
        ds, do, df = ImageDraw.Draw(shadow_layer), ImageDraw.Draw(outline_layer), ImageDraw.Draw(fill_layer)
        any_shadow = False
        fm = m2 if kind == "second" else m
        for p in group:
            size, outline, shadow, color = _style(opts, p)
            em = size * fm.upm / (fm.ascent + fm.descent)
            font = fonts.get((fm.path, fm.index, em))
            if font is None:
                font = fonts[(fm.path, fm.index, em)] = ImageFont.truetype(
                    fm.path, em, index=fm.index, layout_engine=ImageFont.Layout.BASIC)
            fill = _rgb(color) + (255,)
            border = _rgb(opts.outline_color) + (255,)
            for row, origins, *_box in _lines(fm, p, size):
                for ch, (x, y) in zip(row, origins):
                    if ch.isspace():
                        continue
                    if shadow > 0:
                        ds.text((x + shadow, y + shadow), ch, font=font, anchor="ls", fill=255,
                                stroke_width=outline, stroke_fill=255)
                        any_shadow = True
                    if outline > 0:
                        do.text((x, y), ch, font=font, anchor="ls", fill=border, stroke_width=outline,
                                stroke_fill=border)
                    df.text((x, y), ch, font=font, anchor="ls", fill=fill)
        if any_shadow:
            shade = Image.new("RGBA", (w, h), _rgb(opts.shadow_color) + (0,))
            shade.putalpha(shadow_layer.point(lambda v: v * shadow_alpha // 255))
            frame.alpha_composite(shade)
        frame.alpha_composite(outline_layer)
        frame.alpha_composite(fill_layer)
    return frame.convert("RGB")
