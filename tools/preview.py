"""Render preview images of a furigana .ass file with ffmpeg (libass).

    python tools/preview.py subs.ass                      # PNGs on a plain background
    python tools/preview.py subs.ass --video episode.mkv  # over the real video
    python tools/preview.py subs.ass --max 20 --out previews

Writes one PNG per subtitle (cropped to the subtitle area unless --full) into a folder next to
the .ass file. Requires an ffmpeg build with libass on PATH.
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import tempfile

_DIALOGUE = re.compile(r"^Dialogue:\s*\d+,(\d+):(\d\d):(\d\d)\.(\d\d),(\d+):(\d\d):(\d\d)\.(\d\d),(\w+),")
_POS = re.compile(r"\\pos\(([-\d.]+),([-\d.]+)\)")


def _secs(h, m, s, cs) -> float:
    return int(h) * 3600 + int(m) * 60 + int(s) + int(cs) / 100


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("ass")
    ap.add_argument("--video", help="video to use as background (default: plain colour)")
    ap.add_argument("--out", help="output folder (default: <ass name>_preview)")
    ap.add_argument("--max", type=int, default=12, help="number of subtitles to render (default 12)")
    ap.add_argument("--full", action="store_true", help="save full frames instead of cropping")
    args = ap.parse_args()

    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        print("ffmpeg not found on PATH", file=sys.stderr)
        return 1

    with open(args.ass, encoding="utf-8-sig") as fh:
        text = fh.read()
    res = re.search(r"PlayResX:\s*(\d+)", text), re.search(r"PlayResY:\s*(\d+)", text)
    width, height = (int(res[0].group(1)), int(res[1].group(1))) if all(res) else (1920, 1080)

    cues: dict[float, list[float]] = {}  # start -> [end, min_y, max_y]
    for line in text.splitlines():
        m = _DIALOGUE.match(line)
        if not m:
            continue
        start, end = _secs(*m.group(1, 2, 3, 4)), _secs(*m.group(5, 6, 7, 8))
        pos = _POS.search(line)
        y = float(pos.group(2)) if pos else height
        c = cues.setdefault(start, [end, y, y])
        c[1], c[2] = min(c[1], y), max(c[2], y)

    out_dir = args.out or os.path.splitext(args.ass)[0] + "_preview"
    os.makedirs(out_dir, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        # Copy the subtitle next to the working dir: ffmpeg filter paths and Windows drive colons don't mix.
        shutil.copy(args.ass, os.path.join(tmp, "subs.ass"))
        for n, (start, (end, top, bottom)) in enumerate(sorted(cues.items())[: args.max], 1):
            t = start + min(0.2, (end - start) / 2)
            name = os.path.join(os.path.abspath(out_dir), f"{n:03d}_{start:08.2f}.png")
            if args.video:
                src = ["-ss", f"{t:.3f}", "-copyts", "-i", os.path.abspath(args.video)]
                vf = f"scale={width}:{height},ass=subs.ass"
            else:
                src = ["-f", "lavfi", "-i", f"color=c=0x2b3a4a:s={width}x{height}:d={t + 1:.3f}", "-ss", f"{t:.3f}"]
                vf = "ass=subs.ass"
            if not args.full:
                y0 = max(0, int(top) - int(height * 0.12))
                y1 = min(height, int(bottom) + int(height * 0.04))
                vf += f",crop={width}:{y1 - y0}:0:{y0}"
            cmd = [ffmpeg, "-hide_banner", "-loglevel", "error", "-y", *src, "-vf", vf, "-frames:v", "1", name]
            subprocess.run(cmd, cwd=tmp, check=True)
            print(name)
    return 0


if __name__ == "__main__":
    sys.exit(main())
