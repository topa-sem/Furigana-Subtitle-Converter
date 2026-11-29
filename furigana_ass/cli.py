"""Command-line interface."""

from __future__ import annotations

import argparse
import glob
import os
import sys

from . import __version__
from .layout import RenderOptions

DEFAULTS = RenderOptions()


def _resolution(value: str) -> tuple[int, int]:
    try:
        w, h = value.lower().replace("×", "x").split("x")
        return int(w), int(h)
    except ValueError:
        raise argparse.ArgumentTypeError("resolution must look like 1920x1080")


def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(
        prog="furigana-ass",
        description="Convert Japanese .srt subtitles into .ass subtitles with furigana above the kanji.",
        epilog="Run without arguments to open the graphical interface.",
    )
    p.add_argument("inputs", nargs="*", help=".srt files and/or folders of .srt files (wildcards allowed)")
    p.add_argument("-r", "--recursive", action="store_true",
                   help="also convert .srt files in sub-folders of the given folders")
    p.add_argument("-o", "--output",
                   help="output folder (sub-folders are mirrored), or an .ass file name for a single input; "
                        "default: next to each .srt")
    p.add_argument("--engine", default="auto", choices=["auto", "sudachi", "pykakasi"],
                   help="reading engine (default: auto = SudachiPy, else pykakasi)")
    p.add_argument("--user-dict", metavar="FILE",
                   help="TSV of 'word<TAB>reading' overrides, e.g. character names")
    p.add_argument("--no-fixes", action="store_true", help="disable the built-in reading corrections")
    p.add_argument("--katakana", action="store_true", help="write furigana in katakana")

    g = p.add_argument_group("appearance")
    g.add_argument("--font", default="",
                   help="font family (default: first installed of Yu Gothic, Meiryo, Hiragino Sans, "
                        "Noto Sans CJK JP, Source Han Sans JP, IPAexGothic, ...)")
    g.add_argument("--font-file", help="font file to measure, if the font is not installed system-wide")
    g.add_argument("--font-index", type=int, default=0, help="face index inside a .ttc file")
    g.add_argument("--no-bold", action="store_true", help="use the regular weight")
    g.add_argument("--size", type=float, default=DEFAULTS.font_size,
                   help=f"main text size in script pixels (default: {DEFAULTS.font_size:g} at 1080p)")
    g.add_argument("--ruby-ratio", type=float, default=DEFAULTS.ruby_ratio,
                   help=f"furigana size relative to the main text (default: {DEFAULTS.ruby_ratio})")
    g.add_argument("--res", type=_resolution, default=(DEFAULTS.play_res_x, DEFAULTS.play_res_y),
                   help="script resolution; match your video's aspect ratio (default: 1920x1080). "
                        "Sizes, margins and outline are always given for 1080p and scaled to this")
    g.add_argument("--margin-v", type=int, default=DEFAULTS.margin_v, help="bottom margin (at 1080p)")
    g.add_argument("--margin-h", type=int, default=DEFAULTS.margin_h, help="left/right margin (at 1080p)")
    g.add_argument("--ruby-gap", type=float, default=DEFAULTS.ruby_gap,
                   help="space between kanji and furigana, as a fraction of --size")
    g.add_argument("--line-gap", type=float, default=DEFAULTS.line_gap,
                   help="space between lines, as a fraction of --size")
    g.add_argument("--color", default=DEFAULTS.primary_color, help="text colour (#RRGGBB)")
    g.add_argument("--ruby-color", help="furigana colour (default: same as --color)")
    g.add_argument("--outline-color", default=DEFAULTS.outline_color, help="outline colour (#RRGGBB)")
    g.add_argument("--outline", type=float, default=DEFAULTS.outline, help="outline thickness")
    g.add_argument("--shadow", type=float, default=DEFAULTS.shadow, help="shadow distance")

    e = p.add_argument_group("English (second) subtitles at the top of the screen")
    e.add_argument("--english", metavar="auto|FILE|FOLDER",
                   help="merge a second subtitle (English or any language) shown at the top: 'auto' finds it "
                        "next to each Japanese file (ep01.en.srt, same episode number, en/ sub-folder...), "
                        "or give one .srt file, or a folder to match by name/episode number")
    e.add_argument("--english-font", default="", help="font for the English text (default: same as --font)")
    e.add_argument("--english-size", type=float, default=DEFAULTS.second_size,
                   help=f"English text size at 1080p (default: {DEFAULTS.second_size:g})")
    e.add_argument("--english-color", default=DEFAULTS.second_color, help="English text colour (#RRGGBB)")

    p.add_argument("--list-fonts", action="store_true", help="list installed Japanese fonts and exit")
    p.add_argument("--version", action="version", version=f"%(prog)s {__version__}")
    return p


def options_from_args(args: argparse.Namespace) -> RenderOptions:
    # Sizes, margins and outline are given for a 1080p frame and scaled to --res.
    return RenderOptions(
        font_name=args.font,
        font_file=args.font_file,
        font_index=args.font_index,
        bold=not args.no_bold,
        font_size=args.size,
        ruby_ratio=args.ruby_ratio,
        margin_v=args.margin_v,
        margin_h=args.margin_h,
        ruby_gap=args.ruby_gap,
        line_gap=args.line_gap,
        primary_color=args.color,
        ruby_color=args.ruby_color,
        outline_color=args.outline_color,
        outline=args.outline,
        shadow=args.shadow,
        second_font=args.english_font,
        second_size=args.english_size,
        second_color=args.english_color,
    ).at_resolution(*args.res)


def _expand(patterns: list[str], recursive: bool) -> tuple[list[str], list[str]]:
    """Turn files, folders and wildcards into a list of .srt files. Returns (files, messages).

    Files found by scanning a folder are kept only if they are Japanese, so English (or other)
    subtitles lying next to them are not converted; files named explicitly are always kept.
    """
    from .converter import find_srt_files, natural_key
    from .pairing import is_japanese_subtitle

    files: list[str] = []
    problems: list[str] = []
    skipped = 0
    for pat in patterns:
        if any(ch in pat for ch in "*?[") and not os.path.exists(pat):
            matches = sorted(glob.glob(pat, recursive=recursive), key=natural_key)
            if not matches:
                problems.append(f"warning: nothing matches {pat}")
        else:
            matches = [pat]
        for m in matches:
            if os.path.isdir(m):
                found = find_srt_files(m, recursive)
                japanese = [f for f in found if is_japanese_subtitle(f)]
                skipped += len(found) - len(japanese)
                if not japanese:
                    deeper = not recursive and find_srt_files(m, True)
                    what = "Japanese .srt files" if found else ".srt files"
                    problems.append(f"warning: no {what} in {m}" + (" (sub-folders have some: add -r)" if deeper else ""))
                files.extend(japanese)
            elif os.path.isfile(m):
                files.append(m)
            else:
                problems.append(f"warning: file not found: {m}")
    if skipped:
        problems.append(f"note: skipped {skipped} non-Japanese .srt file(s) found in the folder(s); "
                        "use --english to show them at the top")
    seen: set[str] = set()
    unique = []
    for f in files:
        key = os.path.normcase(os.path.abspath(f))
        if key not in seen:
            seen.add(key)
            unique.append(f)
    return unique, problems


def main(argv: list[str] | None = None) -> int:
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except (AttributeError, ValueError):
            pass
    args = build_parser().parse_args(argv)

    if args.list_fonts:
        from .fonts import japanese_families

        for fam in japanese_families():
            print(fam)
        return 0

    if not args.inputs:
        from .gui import run_gui

        run_gui()
        return 0

    from .converter import Converter, output_paths
    from .reading import Furiganizer, load_user_dict

    inputs, problems = _expand(args.inputs, args.recursive)
    for p in problems:
        print(p, file=sys.stderr)
    if not inputs:
        print("No .srt files to convert.", file=sys.stderr)
        return 2

    pairs: dict[str, str | None] = {}
    if args.english:
        from .pairing import pair_subtitles

        source = "auto" if args.english.lower() == "auto" else args.english
        if source != "auto" and not os.path.exists(source):
            print(f"English subtitle not found: {source}", file=sys.stderr)
            return 2
        pairs = pair_subtitles(inputs, source)
        print(f"English subtitles found for {sum(1 for v in pairs.values() if v)} of {len(inputs)} file(s)")
    single_file_out = (
        args.output and len(inputs) == 1 and args.output.lower().endswith(".ass") and not os.path.isdir(args.output)
    )
    outputs = [args.output] if single_file_out else output_paths(inputs, args.output)

    user_dict = load_user_dict(args.user_dict) if args.user_dict else None
    try:
        furiganizer = Furiganizer(args.engine, user_dict, not args.no_fixes, args.katakana)
    except (RuntimeError, ValueError) as exc:
        print(exc, file=sys.stderr)
        return 1
    converter = Converter(options_from_args(args), furiganizer)
    print(f"Font: {converter.opts.font_name}{' Bold' if converter.opts.bold else ''}")
    for w in converter.warnings:
        print("warning:", w, file=sys.stderr)

    print(f"Converting {len(inputs)} file{'s' if len(inputs) != 1 else ''} (readings: {furiganizer.engine_name})")
    failed = 0
    width = len(str(len(inputs)))
    for n, (path, out) in enumerate(zip(inputs, outputs), 1):
        try:
            res = converter.convert_file(path, out, pairs.get(path))
            note = "  warning: no subtitles found in this file" if res.cues == 0 else ""
            if res.second_path:
                note += f"  + English: {os.path.basename(res.second_path)} ({res.second_cues} cues)"
            elif args.english:
                note += "  (no English subtitle found)"
            print(f"[{n:>{width}}/{len(inputs)}] {res.input_path} -> {res.output_path}  "
                  f"({res.cues} cues, {res.furigana} furigana){note}")
        except Exception as exc:  # keep going: one broken file shouldn't stop a whole season
            failed += 1
            print(f"[{n:>{width}}/{len(inputs)}] FAILED {path}: {exc}", file=sys.stderr)
    if len(inputs) > 1 or failed:
        print(f"Done: {len(inputs) - failed} converted" + (f", {failed} failed" if failed else "") + ".")
    return 1 if failed else 0
