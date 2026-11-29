"""Advanced SubStation Alpha (.ass) output."""

from __future__ import annotations

from dataclasses import dataclass

from .layout import Placement, RenderOptions

__all__ = ["AssEvent", "build_ass", "ass_time", "ass_color"]


@dataclass
class AssEvent:
    start_ms: int
    end_ms: int
    placement: Placement


def ass_time(ms: int) -> str:
    cs = max(0, int(round(ms / 10)))
    h, rem = divmod(cs, 360000)
    m, rem = divmod(rem, 6000)
    s, c = divmod(rem, 100)
    return f"{h}:{m:02d}:{s:02d}.{c:02d}"


def ass_color(hex_rgb: str, alpha: int = 0) -> str:
    """``#RRGGBB`` -> ``&HAABBGGRR``."""
    h = hex_rgb.strip().lstrip("#")
    if len(h) == 3:
        h = "".join(c * 2 for c in h)
    if len(h) != 6:
        raise ValueError(f"Colour must look like #RRGGBB, got {hex_rgb!r}")
    r, g, b = h[0:2], h[2:4], h[4:6]
    return f"&H{alpha:02X}{b}{g}{r}".upper()


def _num(v: float) -> str:
    s = f"{v:.2f}".rstrip("0").rstrip(".")
    return "0" if s == "-0" else s


def build_ass(events: list[AssEvent], opts: RenderOptions, title: str = "", comments: list[str] | None = None) -> str:
    bold = "-1" if opts.bold else "0"
    ruby_color = opts.ruby_color or opts.primary_color
    out = ["[Script Info]"]
    out += [f"; {c}" for c in (comments or [])]
    out += [
        f"Title: {title}",
        "ScriptType: v4.00+",
        "WrapStyle: 2",
        "ScaledBorderAndShadow: yes",
        "Kerning: no",
        "YCbCr Matrix: None",
        f"PlayResX: {opts.play_res_x}",
        f"PlayResY: {opts.play_res_y}",
        "",
        "[V4+ Styles]",
        "Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, "
        "Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, "
        "Alignment, MarginL, MarginR, MarginV, Encoding",
    ]
    common = f"{ass_color(opts.outline_color)},{ass_color(opts.shadow_color, opts.shadow_alpha)},{bold},0,0,0,100,100,0,0,1"
    out.append(
        f"Style: Main,{opts.font_name},{_num(opts.font_size)},{ass_color(opts.primary_color)},&H000000FF,"
        f"{common},{_num(opts.outline)},{_num(opts.shadow)},2,{opts.margin_h},{opts.margin_h},{opts.margin_v},1"
    )
    out.append(
        f"Style: Ruby,{opts.font_name},{_num(opts.ruby_size)},{ass_color(ruby_color)},&H000000FF,"
        f"{common},{_num(opts.effective_ruby_outline)},{_num(opts.effective_ruby_shadow)},2,0,0,0,1"
    )
    if any(ev.placement.kind == "second" for ev in events):
        out.append(
            f"Style: Second,{opts.second_font or opts.font_name},{_num(opts.second_size)},"
            f"{ass_color(opts.second_color)},&H000000FF,{common},{_num(opts.outline)},{_num(opts.shadow)},"
            f"8,{opts.margin_h},{opts.margin_h},{opts.margin_v},1"
        )
    out += [
        "",
        "[Events]",
        "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text",
    ]
    for ev in events:
        p = ev.placement
        scale = f"\\fscx{_num(p.scale * 100)}\\fscy{_num(p.scale * 100)}" if p.scale < 0.9999 else ""
        text = p.text
        if p.kind == "main":
            layer, style, tags = 0, "Main", f"\\an1\\pos({_num(p.x)},{_num(p.y)}){scale}"
        elif p.kind == "second":
            # Top-centre anchored; lines are pre-wrapped, the renderer stacks them one box-height apart.
            layer, style, tags = 0, "Second", f"\\an8\\pos({_num(p.x)},{_num(p.y)}){scale}"
            text = text.replace("\n", "\\N")
        else:
            layer, style, tags = 1, "Ruby", f"\\an2\\pos({_num(p.x)},{_num(p.y)}){scale}"
        out.append(
            f"Dialogue: {layer},{ass_time(ev.start_ms)},{ass_time(ev.end_ms)},{style},,0,0,0,,{{{tags}}}{text}"
        )
    return "\n".join(out) + "\n"
