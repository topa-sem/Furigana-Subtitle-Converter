"""Kanji reading lookup (SudachiPy / pykakasi) and furigana alignment.

The public entry point is :class:`Furiganizer`, which turns a line of Japanese text into a
list of :class:`Segment` objects: runs of text, each optionally carrying a ruby (furigana)
reading.  Okurigana is split off, so 食べる becomes [食(た)][べる].
"""

from __future__ import annotations

import re
import unicodedata
from dataclasses import dataclass

__all__ = [
    "Segment",
    "Token",
    "Furiganizer",
    "available_engines",
    "has_kanji",
    "is_kanji",
    "to_hiragana",
    "to_katakana",
    "align_reading",
    "load_user_dict",
]


# --- character classes -------------------------------------------------------------

def is_kanji(ch: str) -> bool:
    o = ord(ch)
    return (
        0x4E00 <= o <= 0x9FFF        # CJK Unified Ideographs
        or 0x3400 <= o <= 0x4DBF     # Extension A
        or 0xF900 <= o <= 0xFAFF     # Compatibility Ideographs
        or 0x20000 <= o <= 0x3FFFF   # Extensions B..
        or ch in "々〆〇ヶ"           # iteration mark, shime, zero, small ke (一ヶ月)
    )


def has_kanji(s: str) -> bool:
    return any(is_kanji(c) for c in s)


def _is_kana(ch: str) -> bool:
    o = ord(ch)
    return 0x3041 <= o <= 0x309F or 0x30A0 <= o <= 0x30FF or 0x31F0 <= o <= 0x31FF or 0xFF66 <= o <= 0xFF9F


_KATA_TO_HIRA = {c: c - 0x60 for c in range(0x30A1, 0x30F7)}
_HIRA_TO_KATA = {c - 0x60: c for c in range(0x30A1, 0x30F7)}


def to_hiragana(s: str) -> str:
    # NFKC first so half-width katakana (ｶﾀｶﾅ) is handled too.
    return unicodedata.normalize("NFKC", s).translate(_KATA_TO_HIRA)


def to_katakana(s: str) -> str:
    return s.translate(_HIRA_TO_KATA)


def _is_kana_string(s: str) -> bool:
    return bool(s) and all(_is_kana(c) or c in "ー〜～" for c in s)


# --- data types --------------------------------------------------------------------

@dataclass
class Segment:
    text: str
    ruby: str | None = None


@dataclass
class Token:
    surface: str
    reading: str  # katakana or hiragana; may be empty when unknown
    pos: str = ""  # coarse part of speech (Sudachi only), e.g. 名詞, 接尾辞


# --- reading alignment -------------------------------------------------------------

_KANJI, _KANA, _OTHER = 0, 1, 2


def _runs(surface: str) -> list[tuple[int, str]]:
    runs: list[tuple[int, str]] = []
    for ch in surface:
        kind = _KANJI if is_kanji(ch) else _KANA if _is_kana(ch) else _OTHER
        if runs and runs[-1][0] == kind:
            runs[-1] = (kind, runs[-1][1] + ch)
        else:
            runs.append((kind, ch))
    return runs


def align_reading(surface: str, reading: str) -> list[Segment]:
    """Split ``surface`` into segments, giving each kanji run its part of ``reading``.

    >>> align_reading("食べる", "タベル")
    [Segment(text='食', ruby='た'), Segment(text='べる', ruby=None)]
    """
    if not has_kanji(surface):
        return [Segment(surface)]
    hira = to_hiragana(reading or "")
    if not _is_kana_string(hira):
        return [Segment(surface)]  # reading unknown: no furigana rather than a wrong one

    runs = _runs(surface)

    def match(other: str):
        pattern = []
        for kind, text in runs:
            if kind == _KANJI:
                pattern.append("(.+?)")
            elif kind == _KANA:
                pattern.append("(" + re.escape(to_hiragana(text)) + ")")
            else:  # digits/latin/symbols: consume their pronunciation, no furigana
                pattern.append(other)
        m = re.fullmatch("".join(pattern), hira)
        return m.groups() if m else None

    lazy = match("(.*?)")
    # With digits/latin next to kanji (3人 → さんにん) the split point is unknowable; only accept
    # the match if lazy and greedy matching agree, otherwise use one group ruby (below).
    if lazy is not None and (all(k != _OTHER for k, _ in runs) or lazy == match("(.*)")):
        return [Segment(text, lazy[i] if kind == _KANJI else None) for i, (kind, text) in enumerate(runs)]

    # Fallback: peel off matching kana at both ends, put the rest of the reading over the middle.
    surf_h = to_hiragana(surface)
    p = 0
    while p < len(surface) and p < len(hira) and not is_kanji(surface[p]) and surf_h[p] == hira[p]:
        p += 1
    s = 0
    while (
        s < len(surface) - p
        and s < len(hira) - p
        and not is_kanji(surface[-1 - s])
        and surf_h[-1 - s] == hira[-1 - s]
    ):
        s += 1
    middle = surface[p:len(surface) - s]
    mid_reading = hira[p:len(hira) - s]
    if not mid_reading:
        return [Segment(surface)]
    out = []
    if p:
        out.append(Segment(surface[:p]))
    out.append(Segment(middle, mid_reading))
    if s:
        out.append(Segment(surface[len(surface) - s:]))
    return out


# --- engines -----------------------------------------------------------------------

class _SudachiEngine:
    name = "sudachi"

    def __init__(self) -> None:
        from sudachipy import Dictionary, SplitMode

        try:
            dictionary = Dictionary(dict="core")
        except Exception:  # pragma: no cover - other dictionary packages
            dictionary = Dictionary()
        if hasattr(dictionary, "tokenizer"):
            self._tok = dictionary.tokenizer(mode=SplitMode.C)
        else:  # pragma: no cover - older SudachiPy
            self._tok = dictionary.create(mode=SplitMode.C)

    def tokenize(self, text: str) -> list[Token]:
        return [
            Token(m.surface(), m.reading_form(), m.part_of_speech()[0])
            for m in self._tok.tokenize(text)
        ]


class _KakasiEngine:
    name = "pykakasi"

    def __init__(self) -> None:
        import pykakasi

        self._k = pykakasi.kakasi()

    def tokenize(self, text: str) -> list[Token]:
        return [Token(item["orig"], item["hira"]) for item in self._k.convert(text)]


_ENGINES = {"sudachi": _SudachiEngine, "pykakasi": _KakasiEngine}


def available_engines() -> list[str]:
    names = []
    for name, mod in (("sudachi", "sudachipy"), ("pykakasi", "pykakasi")):
        try:
            __import__(mod)
            names.append(name)
        except ImportError:
            pass
    return names


def _create_engine(name: str):
    if name == "auto":
        errors = []
        for candidate in ("sudachi", "pykakasi"):
            try:
                return _ENGINES[candidate]()
            except Exception as exc:  # ImportError or missing dictionary
                errors.append(f"{candidate}: {exc}")
        raise RuntimeError(
            "No Japanese reading engine available. Install the requirements "
            "(pip install -r requirements.txt, or bash install.sh on Linux).\n"
            + "\n".join(errors)
        )
    if name not in _ENGINES:
        raise ValueError(f"Unknown engine {name!r}; choose from auto, {', '.join(_ENGINES)}")
    return _ENGINES[name]()


# --- corrections -------------------------------------------------------------------

# Readings that dictionaries commonly get wrong or "technically right but unusual" for dialogue.
# Applied only when the entry matches whole tokens, so 日本語 / 明日香 are not affected.
BUILTIN_FIXES: dict[str, str] = {
    "日本": "にほん",
    "私": "わたし",
    "明日": "あした",
    "一日中": "いちにちじゅう",
    "一晩中": "ひとばんじゅう",
    "今日中": "きょうじゅう",
    "一昨日": "おととい",
    "一昨年": "おととし",
    "二十日": "はつか",
    "一ヶ月": "いっかげつ",
    "一ケ月": "いっかげつ",
    "六ヶ月": "ろっかげつ",
    "六ケ月": "ろっかげつ",
    "十ヶ月": "じゅっかげつ",
    "十ケ月": "じゅっかげつ",
}

# A lone 何 is なん before these (なんだ, なんで, なんの, なんと, なんて, なんなの ...) and before
# counters (何|年 → なんねん); otherwise なに (なにを, なにが, なにか, なにこれ, なに言って, なに？).
_NAN_NEXT = tuple("だでどのとてなねじぞら")


def _apply_builtin_rules(tokens: list[Token]) -> list[Token]:
    out = []
    for i, tok in enumerate(tokens):
        if tok.surface == "何":
            nxt = tokens[i + 1] if i + 1 < len(tokens) else None
            nan = nxt is not None and (nxt.surface.startswith(_NAN_NEXT) or nxt.pos == "接尾辞")
            tok = Token(tok.surface, "なん" if nan else "なに", tok.pos)
        elif tok.surface.startswith("言") and to_hiragana(tok.reading).startswith("ゆ"):
            # Sudachi gives the pronunciation ゆう for 言う; furigana should be い.
            tok = Token(tok.surface, "い" + to_hiragana(tok.reading)[1:], tok.pos)
        out.append(tok)
    return out


def _apply_token_aligned(tokens: list[Token], table: dict[str, str]) -> list[Token]:
    """Replace runs of whole tokens whose concatenated surface is a key of ``table``."""
    if not table:
        return tokens
    maxlen = max(len(k) for k in table)
    text = "".join(t.surface for t in tokens)
    offsets = [0]
    for t in tokens:
        offsets.append(offsets[-1] + len(t.surface))
    token_at = {off: i for i, off in enumerate(offsets)}
    out: list[Token] = []
    i = 0
    while i < len(tokens):
        start = offsets[i]
        for length in range(min(maxlen, len(text) - start), 0, -1):
            end = start + length
            if end in token_at and text[start:end] in table:
                out.append(Token(text[start:end], table[text[start:end]]))
                i = token_at[end]
                break
        else:
            out.append(tokens[i])
            i += 1
    return out


def load_user_dict(path: str) -> dict[str, str]:
    """Load ``surface<TAB>reading`` lines (also accepts ``surface,reading`` or spaces). # comments."""
    from .srt import read_text_file

    table: dict[str, str] = {}
    for raw in read_text_file(path).splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = re.split(r"\t|,|\s+", line, maxsplit=1)
        if len(parts) != 2 or not parts[1].strip():
            continue
        surface, reading = parts[0].strip(), to_hiragana(parts[1].strip())
        if surface:
            table[surface] = reading
    return table


# --- main API ----------------------------------------------------------------------

class Furiganizer:
    """Annotate Japanese text with furigana.

    :param engine: ``"auto"`` (SudachiPy, falling back to pykakasi), ``"sudachi"`` or ``"pykakasi"``.
    :param user_dict: ``{surface: reading}`` entries that always win (e.g. character names).
    :param builtin_fixes: apply the small built-in correction table and 何/言 rules.
    :param katakana: output furigana in katakana instead of hiragana.
    """

    def __init__(
        self,
        engine: str = "auto",
        user_dict: dict[str, str] | None = None,
        builtin_fixes: bool = True,
        katakana: bool = False,
    ) -> None:
        self._engine = _create_engine(engine)
        self.engine_name = self._engine.name
        self.user_dict = {k: to_hiragana(v) for k, v in (user_dict or {}).items() if k}
        self.builtin_fixes = builtin_fixes
        self.katakana = katakana
        self._user_re = (
            re.compile("|".join(re.escape(k) for k in sorted(self.user_dict, key=len, reverse=True)))
            if self.user_dict
            else None
        )

    def tokenize(self, text: str) -> list[Token]:
        """Tokenize with the engine, honouring user-dictionary entries as forced tokens."""
        tokens: list[Token] = []
        pos = 0
        if self._user_re:
            for m in self._user_re.finditer(text):
                if m.start() > pos:
                    tokens += self._engine_tokens(text[pos:m.start()])
                tokens.append(Token(m.group(0), self.user_dict[m.group(0)]))
                pos = m.end()
        if pos < len(text):
            tokens += self._engine_tokens(text[pos:])
        return tokens

    def _engine_tokens(self, text: str) -> list[Token]:
        tokens = self._engine.tokenize(text)
        if "".join(t.surface for t in tokens) != text:
            # Engines should round-trip; if one does not, keep the text intact without furigana.
            return [Token(text, "")]
        if self.builtin_fixes:
            tokens = _apply_builtin_rules(tokens)
            tokens = _apply_token_aligned(tokens, BUILTIN_FIXES)
        return tokens

    def annotate(self, text: str) -> list[Segment]:
        segments: list[Segment] = []
        for tok in self.tokenize(text):
            for seg in align_reading(tok.surface, tok.reading):
                if seg.ruby and self.katakana:
                    seg.ruby = to_katakana(seg.ruby)
                if seg.ruby is None and segments and segments[-1].ruby is None:
                    segments[-1].text += seg.text
                else:
                    segments.append(seg)
        return segments
