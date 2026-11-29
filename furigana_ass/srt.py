"""SRT reading/parsing and subtitle-text cleanup."""

from __future__ import annotations

import codecs
import html
import re
from dataclasses import dataclass, field

__all__ = ["Cue", "read_text_file", "parse_srt", "clean_cue_text"]


@dataclass
class Cue:
    index: int
    start_ms: int
    end_ms: int
    text: str  # raw text, lines separated by "\n"
    # filled by clean_cue_text()
    lines: list[str] = field(default_factory=list)
    alignment: int = 2  # numpad-style ASS alignment (1..9)


_TS = r"(\d+):(\d{1,2}):(\d{1,2})(?:[,.](\d{1,3}))?"
_ARROW_RE = re.compile(_TS + r"\s*-->\s*" + _TS)


def read_text_file(path: str) -> str:
    """Read a subtitle file, guessing the encoding (UTF-8/16 with BOM, UTF-8, Shift-JIS, EUC-JP)."""
    with open(path, "rb") as fh:
        data = fh.read()
    if data.startswith(codecs.BOM_UTF8):
        return data[len(codecs.BOM_UTF8):].decode("utf-8", errors="replace")
    if data.startswith(codecs.BOM_UTF16_LE) or data.startswith(codecs.BOM_UTF16_BE):
        return data.decode("utf-16", errors="replace")
    for enc in ("utf-8", "cp932", "euc_jp"):
        try:
            return data.decode(enc)
        except UnicodeDecodeError:
            continue
    return data.decode("utf-8", errors="replace")


def _to_ms(h: str, m: str, s: str, frac: str | None) -> int:
    ms = int((frac or "0").ljust(3, "0")[:3])
    return ((int(h) * 60 + int(m)) * 60 + int(s)) * 1000 + ms


def parse_srt(text: str) -> list[Cue]:
    """Parse SRT text into cues. Tolerant of missing indices, extra blank lines and odd separators."""
    lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    cues: list[Cue] = []
    i, n = 0, len(lines)
    while i < n:
        m = _ARROW_RE.search(lines[i])
        if not m:
            i += 1
            continue
        g = m.groups()
        start, end = _to_ms(*g[0:4]), _to_ms(*g[4:8])
        i += 1
        body: list[str] = []
        while i < n and lines[i].strip() != "":
            # A new cue started without a separating blank line.
            if _ARROW_RE.search(lines[i]):
                break
            if lines[i].strip().isdigit() and i + 1 < n and _ARROW_RE.search(lines[i + 1]):
                break
            body.append(lines[i])
            i += 1
        cues.append(Cue(len(cues) + 1, start, max(start, end), "\n".join(body)))
    return cues


# --- text cleanup ----------------------------------------------------------------

_HTML_TAG_RE = re.compile(r"</?\s*(?:i|b|u|s|font|span|ruby|rt|rp)\b[^>]*>", re.IGNORECASE)
_ASS_BLOCK_RE = re.compile(r"\{[^}]*\}")
_AN_RE = re.compile(r"\\an([1-9])")
_A_LEGACY_RE = re.compile(r"\\a(\d{1,2})(?!\d)")
_INVISIBLE_RE = re.compile("[\u200b-\u200f\u202a-\u202e\u2060-\u2069\ufeff]")
_LEGACY_ALIGN = {1: 1, 2: 2, 3: 3, 5: 7, 6: 8, 7: 9, 9: 4, 10: 5, 11: 6}
# Characters that would be interpreted by ASS renderers; replaced by look-alikes.
_ASS_UNSAFE = str.maketrans({"{": "｛", "}": "｝", "\\": "＼"})


def clean_cue_text(cue: Cue) -> Cue:
    """Strip formatting, detect {\\anN} alignment and split into display lines."""
    text = cue.text
    alignment = 2
    for block in _ASS_BLOCK_RE.findall(text):
        m = _AN_RE.search(block)
        if m:
            alignment = int(m.group(1))
        else:
            m = _A_LEGACY_RE.search(block)
            if m and int(m.group(1)) in _LEGACY_ALIGN:
                alignment = _LEGACY_ALIGN[int(m.group(1))]
    text = _ASS_BLOCK_RE.sub("", text)
    text = text.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", "\u00a0")
    text = _HTML_TAG_RE.sub("", text)
    text = html.unescape(text)
    text = _INVISIBLE_RE.sub("", text)
    text = text.translate(_ASS_UNSAFE)
    lines = [ln.strip() for ln in text.split("\n")]
    cue.lines = [ln for ln in lines if ln]
    cue.alignment = alignment
    return cue
