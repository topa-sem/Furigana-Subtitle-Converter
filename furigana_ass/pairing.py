"""Find the translation subtitle (e.g. English) that belongs to each Japanese subtitle.

Files are told apart by their text (Japanese subtitles contain kana) and matched by name
(``ep01.ja.srt`` <-> ``ep01.en.srt``) or, failing that, by episode number
(``[Group] Show - 01.srt`` <-> ``Show.S01E01.1080p.WEB.en.srt``).
"""

from __future__ import annotations

import os
import re

from .converter import find_srt_files
from .srt import parse_srt, read_text_file

__all__ = ["is_japanese_subtitle", "base_key", "episode_key", "pair_subtitles"]

_LANG_TAGS = {
    "ja", "jp", "jpn", "jap", "japanese", "日本語",
    "en", "eng", "english", "en-us", "en-gb",
    "zh", "chi", "chs", "cht", "zho", "chinese", "ko", "kor", "korean", "es", "spa", "spanish",
    "fr", "fre", "fra", "french", "de", "ger", "deu", "german", "pt", "por", "pt-br", "it", "ita",
    "ru", "rus", "id", "ind", "indonesian", "ms", "may", "msa", "malay", "vi", "vie", "th", "tha",
    "ar", "ara", "nl", "pl", "tr", "sv", "fi", "da", "no",
    "sdh", "cc", "hi", "forced", "full", "default", "sub", "subs", "subtitle", "subtitles",
}
_TAG_RE = "|".join(sorted((re.escape(t) for t in _LANG_TAGS), key=len, reverse=True))
_SECOND_DIRS = {"en", "eng", "english", "subs", "subtitles", "sub"}

_lang_cache: dict[tuple[str, float, int], bool] = {}


def is_japanese_subtitle(path: str) -> bool:
    """True if the subtitle text is Japanese (has kana and mostly Japanese script)."""
    try:
        st = os.stat(path)
    except OSError:
        return False
    key = (os.path.abspath(path), st.st_mtime, st.st_size)
    if key not in _lang_cache:
        try:
            text = "".join(c.text for c in parse_srt(read_text_file(path)))
        except OSError:
            text = ""
        kana = sum(1 for ch in text if "ぁ" <= ch <= "ヿ")
        kanji = sum(1 for ch in text if "一" <= ch <= "鿿")
        latin = sum(1 for ch in text if ch.isascii() and ch.isalpha())
        _lang_cache[key] = kana > 0 and (kana + kanji) / max(1, kana + kanji + latin) >= 0.2
    return _lang_cache[key]


def base_key(path: str) -> str:
    """File name without extension and language/caption tags: "Ep 01.en.sdh.srt" -> "ep 01"."""
    stem = os.path.splitext(os.path.basename(path))[0].lower()
    parts = stem.split(".")
    while len(parts) > 1 and (parts[-1] in _LANG_TAGS or re.fullmatch(r"[a-z]{2}(-[a-z]{2,4})?", parts[-1])):
        parts.pop()
    key = ".".join(parts)
    # "Show - 01 [eng]", "Show 01 (English)", "Show_01_jpn"
    key = re.sub(rf"[\s._\-]*[\[(](?:{_TAG_RE})[\])]$", "", key)
    key = re.sub(rf"[\s._\-]+(?:{_TAG_RE})$", "", key)
    return re.sub(r"[\s._\-]+", " ", key).strip()


def episode_key(path: str) -> tuple[int | None, int] | None:
    """(season, episode) found in a file name, e.g. S01E05 -> (1, 5), "Show - 05" -> (None, 5)."""
    name = os.path.splitext(os.path.basename(path))[0].lower()
    name = re.sub(r"\[[^\]]*\]|\([^)]*\)", " ", name)  # [Group] [1080p] (CRC32) ...
    m = re.search(r"s(\d{1,2})\s*[._-]?\s*e(\d{1,4})", name)
    if m:
        return int(m.group(1)), int(m.group(2))
    m = re.search(r"(?<!\d)(\d{1,2})x(\d{2,3})(?!\d)", name)
    if m:
        return int(m.group(1)), int(m.group(2))
    m = re.search(r"第\s*(\d+)\s*[話话回集]", name)
    if m:
        return None, int(m.group(1))
    m = re.search(r"(?:^|[^a-z])(?:episode|ep|e)\s*[._-]?\s*(\d{1,4})(?!\d)", name)
    if m:
        return None, int(m.group(1))
    # Last stand-alone 1-3 digit number, ignoring codecs/audio/resolution (H.264, AAC2.0, 720p, 10bit).
    name = re.sub(r"[xh]\.?26[45]|(?:aac|ac3|e?ac-?3|ddp?|dts|flac|opus)\s*\d(?:\.\d)?", " ", name)
    nums = re.findall(r"(?<![\da-z])(\d{1,3})(?!\d|p\b|bit|x\d)", name)
    return (None, int(nums[-1])) if nums else None


def _same_episode(a, b) -> bool:
    return a is not None and b is not None and a[1] == b[1] and (a[0] is None or b[0] is None or a[0] == b[0])


def _second_candidates_near(folder: str, cache: dict) -> list[str]:
    """Non-Japanese .srt files next to a Japanese one (and in sub-folders like en/, English/, Subs/)."""
    if folder not in cache:
        found = find_srt_files(folder)
        try:
            for d in os.listdir(folder):
                if d.lower() in _SECOND_DIRS and os.path.isdir(os.path.join(folder, d)):
                    found += find_srt_files(os.path.join(folder, d), recursive=True)
        except OSError:
            pass
        cache[folder] = [f for f in found if not is_japanese_subtitle(f)]
    return cache[folder]


def _best(ja: str, candidates: list[str]) -> str | None:
    if not candidates:
        return None
    ja_dir = os.path.dirname(os.path.abspath(ja))

    def prefer_same_folder(matches: list[str]) -> str | None:
        if not matches:
            return None
        near = [m for m in matches if os.path.dirname(os.path.abspath(m)) == ja_dir]
        pool = near or matches
        return pool[0] if len(pool) == 1 else None  # ambiguous: don't guess

    key = base_key(ja)
    hit = prefer_same_folder([c for c in candidates if base_key(c) == key])
    if hit:
        return hit
    ep = episode_key(ja)
    return prefer_same_folder([c for c in candidates if _same_episode(ep, episode_key(c))])


def pair_subtitles(japanese: list[str], source: str | None) -> dict[str, str | None]:
    """Map each Japanese .srt to its translation .srt (or None).

    ``source`` is "auto" (look next to each Japanese file), a folder of translation subtitles,
    or a single translation .srt file.
    """
    result: dict[str, str | None] = {ja: None for ja in japanese}
    if not source or not japanese:
        return result
    if source == "auto":
        cache: dict[str, list[str]] = {}
        per_folder: dict[str, int] = {}
        for ja in japanese:
            d = os.path.dirname(os.path.abspath(ja))
            per_folder[d] = per_folder.get(d, 0) + 1
        for ja in japanese:
            d = os.path.dirname(os.path.abspath(ja))
            near = _second_candidates_near(d, cache)
            # One Japanese + one other subtitle in a folder (e.g. a movie): they belong together.
            result[ja] = near[0] if per_folder[d] == 1 and len(near) == 1 else _best(ja, near)
        return result
    if os.path.isfile(source):
        candidates = [source]  # chosen explicitly: no language check
    elif os.path.isdir(source):
        candidates = [f for f in find_srt_files(source, recursive=True) if not is_japanese_subtitle(f)]
    else:
        return result
    if len(japanese) == 1 and len(candidates) == 1:
        return {japanese[0]: candidates[0]}
    for ja in japanese:
        result[ja] = _best(ja, candidates)
    return result
