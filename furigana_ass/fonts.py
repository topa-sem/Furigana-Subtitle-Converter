"""Font discovery and text measurement that mirrors how libass / VSFilter size text.

ASS renderers scale a font so that ``usWinAscent + usWinDescent`` (the GDI cell height) equals
the style's Fontsize, and the line box of a ``\\an1``/``\\an2`` event spans exactly that height.
Knowing that, the horizontal advance of every character can be computed from the font's
``hmtx`` table, which lets us place furigana precisely above each kanji with ``\\pos``.
Kerning is disabled in the generated script (``Kerning: no``) so raw advances are exact.
"""

from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
import sys
import unicodedata
from dataclasses import asdict, dataclass
from functools import lru_cache

from fontTools.pens.boundsPen import BoundsPen
from fontTools.ttLib import TTCollection, TTFont

__all__ = [
    "FaceInfo",
    "FontMetrics",
    "scan_fonts",
    "find_face",
    "japanese_families",
    "default_font_name",
    "load_metrics",
    "metrics_for",
    "font_dirs",
]

# Tried in order when no font is chosen: the usual Japanese UI fonts of Windows, macOS and Linux.
PREFERRED_FONTS = [
    "Yu Gothic",
    "Meiryo",
    "Hiragino Sans",
    "Hiragino Kaku Gothic ProN",
    "Noto Sans CJK JP",
    "Noto Sans JP",
    "Source Han Sans JP",
    "Source Han Sans",
    "IPAexGothic",
    "IPAGothic",
    "TakaoPGothic",
    "VL PGothic",
    "MS Gothic",
]

FONT_EXTS = (".ttf", ".otf", ".ttc", ".otc")
_CACHE_VERSION = 1


def font_dirs() -> list[str]:
    dirs: list[str] = []
    if sys.platform == "win32":
        dirs.append(os.path.join(os.environ.get("WINDIR", r"C:\Windows"), "Fonts"))
        if os.environ.get("LOCALAPPDATA"):
            dirs.append(os.path.join(os.environ["LOCALAPPDATA"], "Microsoft", "Windows", "Fonts"))
    elif sys.platform == "darwin":
        dirs += [
            "/System/Library/Fonts",
            "/System/Library/Fonts/Supplemental",
            "/Library/Fonts",
            os.path.expanduser("~/Library/Fonts"),
        ]
    else:
        dirs += [
            "/usr/share/fonts",
            "/usr/local/share/fonts",
            os.path.expanduser("~/.fonts"),
            os.path.expanduser("~/.local/share/fonts"),
        ]
    return [d for d in dirs if os.path.isdir(d)]


def _cache_path() -> str:
    if sys.platform == "win32" and os.environ.get("LOCALAPPDATA"):
        base = os.environ["LOCALAPPDATA"]
    else:
        base = os.environ.get("XDG_CACHE_HOME") or os.path.expanduser("~/.cache")
    return os.path.join(base, "furigana-ass", "fontcache.json")


@dataclass
class FaceInfo:
    path: str
    index: int
    family: str        # legacy family name (name ID 1), what ASS "Fontname" usually refers to
    names: list[str]   # lower-cased family / full / typographic / PostScript names, all languages
    weight: int
    italic: bool
    japanese: bool


def _read_faces(path: str) -> list[FaceInfo]:
    ext = os.path.splitext(path)[1].lower()
    collection = None
    try:
        if ext in (".ttc", ".otc"):
            collection = TTCollection(path, lazy=True)
            fonts = list(enumerate(collection.fonts))
        else:
            fonts = [(0, TTFont(path, lazy=True))]
        faces = []
        for idx, font in fonts:
            try:
                name = font["name"]
                names = set()
                for rec in name.names:
                    if rec.nameID in (1, 4, 6, 16):
                        try:
                            names.add(rec.toUnicode().strip().lower())
                        except Exception:
                            pass
                family = name.getDebugName(1) or ""
                weight, italic, japanese = 400, False, False
                if "OS/2" in font:
                    os2 = font["OS/2"]
                    weight = os2.usWeightClass
                    italic = bool(os2.fsSelection & 1)
                    japanese = bool(os2.ulUnicodeRange2 & (1 << 17))  # Hiragana block
                    if getattr(os2, "version", 0) >= 1:
                        japanese = japanese or bool(os2.ulCodePageRange1 & (1 << 17))  # JIS/Japan
                faces.append(FaceInfo(path, idx, family, sorted(names), weight, italic, japanese))
            except Exception:
                continue
            finally:
                if collection is None:
                    font.close()
        return faces
    except Exception:
        return []
    finally:
        if collection is not None:
            collection.close()


_FACES: list[FaceInfo] | None = None

# fontconfig weight scale -> OpenType usWeightClass
_FC_WEIGHTS = [(0, 100), (40, 200), (50, 300), (55, 350), (75, 380), (80, 400), (100, 500),
               (180, 600), (200, 700), (205, 800), (210, 900), (215, 950)]


def _fc_weight(value: str) -> int:
    nums = re.findall(r"[\d.]+", value)
    if not nums:
        return 400
    w = float(nums[0])  # variable fonts report a range; take its start (the default instance)
    for (f0, o0), (f1, o1) in zip(_FC_WEIGHTS, _FC_WEIGHTS[1:]):
        if w <= f1:
            return round(o0 + (o1 - o0) * (max(w, f0) - f0) / (f1 - f0))
    return 950


def _split_fc(value: str) -> list[str]:
    return [v.replace("\\,", ",").strip() for v in re.split(r"(?<!\\),", value) if v.strip()]


def _scan_fontconfig() -> list[FaceInfo] | None:
    """Ask fontconfig (what libass uses on Linux) for every installed face. None if unavailable."""
    fc_list = shutil.which("fc-list")
    if not fc_list:
        return None
    fmt = "%{file}\t%{index}\t%{family}\t%{fullname}\t%{postscriptname}\t%{weight}\t%{slant}\t%{lang}\n"
    try:
        out = subprocess.run([fc_list, "--format", fmt], capture_output=True, text=True,
                             encoding="utf-8", errors="replace", timeout=60, check=True).stdout
    except (OSError, subprocess.SubprocessError):
        return None
    faces: list[FaceInfo] = []
    seen = set()
    for line in out.splitlines():
        parts = line.split("\t")
        if len(parts) != 8 or not parts[0].lower().endswith(FONT_EXTS):
            continue
        path, index, family, fullname, psname, weight, slant, lang = parts
        families = _split_fc(family)
        if not families:
            continue
        face_index = int(index or 0) & 0xFFFF  # high bits select a variable-font named instance
        names = sorted({n.lower() for n in families + _split_fc(fullname) + _split_fc(psname)})
        italic = bool(re.match(r"\s*[1-9]", slant or ""))
        key = (path, face_index, _fc_weight(weight), italic)
        if key in seen:
            continue
        seen.add(key)
        faces.append(FaceInfo(path, face_index, families[0], names, key[2], italic, "ja" in lang.split("|")))
    return faces


def scan_fonts(refresh: bool = False) -> list[FaceInfo]:
    """Return all installed font faces.

    On Linux/BSD the list comes from fontconfig, exactly as libass sees it; elsewhere the font
    folders are read with fontTools (cached on disk, keyed by file mtime/size).
    """
    global _FACES
    if _FACES is not None and not refresh:
        return _FACES
    if sys.platform not in ("win32", "darwin"):
        faces = _scan_fontconfig()
        if faces is not None:
            _FACES = faces
            return faces
    cache_file = _cache_path()
    cache: dict = {}
    try:
        with open(cache_file, encoding="utf-8") as fh:
            data = json.load(fh)
        if data.get("version") == _CACHE_VERSION:
            cache = data.get("files", {})
    except (OSError, ValueError):
        pass

    new_cache: dict = {}
    faces: list[FaceInfo] = []
    for d in font_dirs():
        for root, _dirs, files in os.walk(d):
            for fn in files:
                if not fn.lower().endswith(FONT_EXTS):
                    continue
                path = os.path.join(root, fn)
                try:
                    st = os.stat(path)
                except OSError:
                    continue
                stamp = [st.st_mtime, st.st_size]
                entry = cache.get(path)
                if entry and entry.get("stamp") == stamp:
                    file_faces = [FaceInfo(**f) for f in entry["faces"]]
                else:
                    file_faces = _read_faces(path)
                new_cache[path] = {"stamp": stamp, "faces": [asdict(f) for f in file_faces]}
                faces.extend(file_faces)
    if new_cache != cache:
        try:
            os.makedirs(os.path.dirname(cache_file), exist_ok=True)
            with open(cache_file, "w", encoding="utf-8") as fh:
                json.dump({"version": _CACHE_VERSION, "files": new_cache}, fh)
        except OSError:
            pass
    _FACES = faces
    return faces


def find_face(name: str, bold: bool = False, italic: bool = False) -> FaceInfo | None:
    """Pick the face a renderer would most likely use for ASS ``Fontname``/``Bold``/``Italic``."""
    key = name.strip().lower()
    want = 700 if bold else 400
    best, best_score = None, None
    for face in scan_fonts():
        if key not in face.names:
            continue
        score = abs(face.weight - want)
        if face.italic != italic:
            score += 1000
        if face.family.lower() != key:
            score += 150  # matched a typographic/full name only (e.g. "Yu Gothic Medium")
        if best_score is None or score < best_score:
            best, best_score = face, score
    return best


def japanese_families() -> list[str]:
    """Family names of installed fonts that cover Japanese, for the GUI dropdown."""
    fams = {f.family for f in scan_fonts() if f.japanese and f.family and not f.family.startswith("@")}
    return sorted(fams, key=str.lower)


def all_families() -> list[str]:
    """Family names of every installed font (for choosing a font for English text)."""
    fams = {f.family for f in scan_fonts() if f.family and not f.family.startswith((".", "@"))}
    return sorted(fams, key=str.lower)


def default_font_name() -> str:
    """The first installed font of PREFERRED_FONTS, else any Japanese font, else "Yu Gothic"."""
    for name in PREFERRED_FONTS:
        if find_face(name) is not None:
            return name
    fams = japanese_families()
    return fams[0] if fams else PREFERRED_FONTS[0]


@lru_cache(maxsize=16)
def load_metrics(path: str | None, index: int = 0) -> "FontMetrics":
    """Cached :class:`FontMetrics` (loading a large CJK font takes a moment)."""
    return FontMetrics(path, index)


def metrics_for(name: str, bold: bool, font_file: str | None = None, font_index: int = 0) -> "FontMetrics":
    """Metrics of the face a renderer would use; approximate metrics if the font isn't installed."""
    if font_file:
        return load_metrics(font_file, font_index)
    face = find_face(name, bold=bold)
    return load_metrics(face.path, face.index) if face else load_metrics(None, 0)


# --- metrics -----------------------------------------------------------------------

_KANJI_SAMPLE = "漢字国語書間"
_KANA_SAMPLE = "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをんがぱぼ"


def _ink_extent(glyphset, cmap, chars):
    tops, bottoms = [], []
    for ch in chars:
        gname = cmap.get(ord(ch))
        if gname is None:
            continue
        pen = BoundsPen(glyphset)
        try:
            glyphset[gname].draw(pen)
        except Exception:
            continue
        if pen.bounds:
            bottoms.append(pen.bounds[1])
            tops.append(pen.bounds[3])
    if not tops:
        return None
    return max(tops), min(bottoms)


class FontMetrics:
    """Advance widths and vertical metrics of one font face, in libass units."""

    def __init__(self, path: str | None, index: int = 0) -> None:
        self.path, self.index = path, index
        if path is None:
            self._init_approximate()
            return
        font = TTFont(path, fontNumber=index, lazy=True)
        try:
            self.upm = font["head"].unitsPerEm
            hhea = font["hhea"]
            asc, desc = hhea.ascent, -hhea.descent
            if "OS/2" in font:
                os2 = font["OS/2"]
                if os2.usWinAscent + os2.usWinDescent:
                    asc, desc = os2.usWinAscent, os2.usWinDescent
            self.ascent, self.descent = asc, desc
            self._cmap = font.getBestCmap() or {}
            hmtx = font["hmtx"].metrics
            self._adv = {cp: hmtx[g][0] for cp, g in self._cmap.items() if g in hmtx}
            glyphset = font.getGlyphSet()
            kanji = _ink_extent(glyphset, self._cmap, _KANJI_SAMPLE)
            kana = _ink_extent(glyphset, self._cmap, _KANA_SAMPLE)
        finally:
            font.close()
        self.kanji_top, self.kanji_bottom = kanji or (0.88 * self.upm, -0.12 * self.upm)
        self.kana_top, self.kana_bottom = kana or (0.85 * self.upm, -0.08 * self.upm)

    def _init_approximate(self) -> None:
        # Used only when no font file can be found: a generic CJK font shape.
        self.upm, self.ascent, self.descent = 1000, 1000, 250
        self._cmap, self._adv = {}, {}
        self.kanji_top, self.kanji_bottom = 880, -120
        self.kana_top, self.kana_bottom = 850, -80

    @property
    def approximate(self) -> bool:
        return self.path is None

    def scale(self, size: float) -> float:
        """Pixels per font unit at ASS Fontsize ``size``."""
        return size / (self.ascent + self.descent)

    def has_char(self, ch: str) -> bool:
        return ord(ch) in self._adv

    def _advance_units(self, ch: str) -> float:
        adv = self._adv.get(ord(ch))
        if adv is not None:
            return adv
        o = ord(ch)
        if unicodedata.category(ch) in ("Mn", "Me", "Cf") or 0xFE00 <= o <= 0xFE0F:
            return 0.0
        # Not in this font: the renderer will use a fallback font; estimate.
        return self.upm if unicodedata.east_asian_width(ch) in "WF" else 0.55 * self.upm

    def positions(self, text: str, size: float) -> list[float]:
        """x offset (px) of the start of each character, plus the total width at the end."""
        k = self.scale(size)
        out, x = [0.0], 0.0
        for ch in text:
            x += self._advance_units(ch) * k
            out.append(x)
        return out

    def width(self, text: str, size: float) -> float:
        return self.positions(text, size)[-1]
