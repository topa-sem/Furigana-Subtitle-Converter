"""SRT -> furigana ASS conversion pipeline."""

from __future__ import annotations

import os
import re
from dataclasses import dataclass, field, replace
from functools import lru_cache

from .ass import AssEvent, build_ass
from .fonts import FontMetrics, default_font_name, metrics_for
from .layout import Layouter, RenderOptions
from .reading import Furiganizer, Segment
from .srt import clean_cue_text, parse_srt, read_text_file

__all__ = ["Converter", "ConvertResult", "find_srt_files", "output_paths", "natural_key"]

_DIGITS = re.compile(r"(\d+)")


def natural_key(path: str) -> list:
    """Sort key that puts "ep2" before "ep10"."""
    return [int(t) if t.isdigit() else t.lower() for t in _DIGITS.split(path)]


def find_srt_files(folder: str, recursive: bool = False) -> list[str]:
    """All .srt files in ``folder`` (and its sub-folders if ``recursive``), in natural order."""
    found: list[str] = []
    if recursive:
        for root, dirs, files in os.walk(folder):
            dirs[:] = [d for d in dirs if not d.startswith(".")]
            found += [os.path.join(root, f) for f in files if f.lower().endswith(".srt")]
    else:
        for f in os.listdir(folder):
            path = os.path.join(folder, f)
            if f.lower().endswith(".srt") and os.path.isfile(path):
                found.append(path)
    return sorted(found, key=natural_key)


def output_paths(inputs: list[str], out_dir: str | None = None) -> list[str]:
    """Where each input's .ass goes.

    Without ``out_dir``: next to the .srt.  With it: inside ``out_dir``, keeping each file's
    sub-folder relative to the folder all inputs share (so Season 1/ep01 and Season 2/ep01 don't
    overwrite each other).
    """
    if not out_dir:
        return [os.path.splitext(p)[0] + ".ass" for p in inputs]
    dirs = [os.path.dirname(os.path.abspath(p)) for p in inputs]
    try:
        base = os.path.commonpath(dirs) if dirs else None
    except ValueError:  # e.g. files on different drives
        base = None
    outs: list[str] = []
    used: set[str] = set()
    for path, d in zip(inputs, dirs):
        rel = os.path.relpath(d, base) if base else "."
        stem = os.path.splitext(os.path.basename(path))[0]
        out = os.path.normpath(os.path.join(out_dir, rel, stem + ".ass"))
        n = 2
        while os.path.normcase(out) in used:  # same name from different drives
            out = os.path.normpath(os.path.join(out_dir, rel, f"{stem} ({n}).ass"))
            n += 1
        used.add(os.path.normcase(out))
        outs.append(out)
    return outs

# Cues that overlap by at most this much are treated as sequential timing jitter: the earlier
# cue is trimmed instead of pushing the later one up the screen.
_JITTER_MS = 250


@dataclass
class ConvertResult:
    input_path: str
    output_path: str
    cues: int = 0
    furigana: int = 0
    warnings: list[str] = field(default_factory=list)
    second_path: str | None = None  # the English/translation .srt merged in, if any
    second_cues: int = 0


class Converter:
    def __init__(self, opts: RenderOptions | None = None, furiganizer: Furiganizer | None = None) -> None:
        opts = opts or RenderOptions()
        if not opts.font_name.strip():
            opts = replace(opts, font_name=default_font_name())
        self.opts = opts
        self.furiganizer = furiganizer or Furiganizer()
        self.warnings: list[str] = []
        self.metrics = self._load_metrics()
        self.second_metrics = self._load_second_metrics()
        self.layouter = Layouter(self.opts, self.metrics, self.metrics, self.second_metrics)
        self._annotate = lru_cache(maxsize=4096)(self._annotate_uncached)

    def _load_metrics(self) -> FontMetrics:
        o = self.opts
        metrics = metrics_for(o.font_name, o.bold, o.font_file, o.font_index)
        if metrics.approximate:
            self.warnings.append(
                f"Font {o.font_name!r} is not installed; furigana positions are estimated and may be "
                "slightly off. Pick an installed Japanese font (see --list-fonts)."
            )
        return metrics

    def _load_second_metrics(self) -> FontMetrics:
        name = self.opts.second_font.strip()
        if not name or name.lower() == self.opts.font_name.lower():
            return self.metrics
        metrics = metrics_for(name, self.opts.bold)
        if metrics.approximate:
            self.warnings.append(f"English font {name!r} is not installed; the player will substitute another.")
        return metrics

    def _annotate_uncached(self, line: str) -> tuple[Segment, ...]:
        return tuple(self.furiganizer.annotate(line))

    @staticmethod
    def _cues(srt_text: str) -> list:
        cues = [clean_cue_text(c) for c in parse_srt(srt_text)]
        cues = [c for c in cues if c.lines and c.end_ms > c.start_ms]
        cues.sort(key=lambda c: (c.start_ms, c.index))
        # Trim tiny overlaps between consecutive cues (sloppy SRT timing).
        last_by_slot: dict[str, object] = {}
        for c in cues:
            slot = "top" if c.alignment in (7, 8, 9) else "bottom"
            prev = last_by_slot.get(slot)
            if prev is not None and prev.start_ms < c.start_ms < prev.end_ms <= c.start_ms + _JITTER_MS:
                prev.end_ms = c.start_ms
            last_by_slot[slot] = c
        return cues

    def convert_text(self, srt_text: str, title: str = "", second_text: str | None = None) -> tuple[str, int, int, int]:
        """Return ``(ass_text, cue_count, furigana_count, second_cue_count)``.

        ``second_text`` is an optional second subtitle (e.g. English) shown at the top of the screen.
        Its timing is independent of the Japanese one.
        """
        cues = self._cues(srt_text)
        second = self._cues(second_text) if second_text else []
        # One timeline for both tracks, so cues on screen together never overlap. On equal start
        # times the Japanese cue is placed first and keeps its usual position.
        timeline = sorted([(c.start_ms, 0, i, c) for i, c in enumerate(cues)]
                          + [(c.start_ms, 1, i, c) for i, c in enumerate(second)], key=lambda t: t[:3])

        events: list[AssEvent] = []
        active: list[tuple[int, float, float]] = []  # (end_ms, top, bottom) of cues on screen
        ruby_count = 0
        for start, track, _i, c in timeline:
            active = [a for a in active if a[0] > start]
            avoid = [(t, b) for _e, t, b in active]
            if track == 0:
                annotated = [list(self._annotate(line)) for line in c.lines]
                layout = self.layouter.layout_cue(annotated, c.alignment, avoid)
            else:
                layout = self.layouter.layout_second(c.lines, avoid)
            active.append((c.end_ms, layout.top, layout.bottom))
            for p in layout.placements:
                events.append(AssEvent(c.start_ms, c.end_ms, p))
                ruby_count += p.kind == "ruby"

        comments = [
            "Furigana subtitles generated by furigana-ass",
            f"Readings: {self.furiganizer.engine_name}",
            "Furigana are positioned for the font below; keep the font installed for correct alignment.",
        ]
        return build_ass(events, self.opts, title, comments), len(cues), ruby_count, len(second)

    def convert_file(self, input_path: str, output_path: str | None = None,
                     second_path: str | None = None) -> ConvertResult:
        if output_path is None:
            output_path = os.path.splitext(input_path)[0] + ".ass"
        title = os.path.splitext(os.path.basename(input_path))[0]
        second_text = read_text_file(second_path) if second_path else None
        ass_text, n_cues, n_ruby, n_second = self.convert_text(read_text_file(input_path), title, second_text)
        out_dir = os.path.dirname(os.path.abspath(output_path))
        os.makedirs(out_dir, exist_ok=True)
        # UTF-8 with BOM: understood by every ASS renderer, including old VSFilter builds.
        with open(output_path, "w", encoding="utf-8-sig", newline="\r\n") as fh:
            fh.write(ass_text)
        return ConvertResult(input_path, output_path, n_cues, n_ruby, list(self.warnings), second_path, n_second)
