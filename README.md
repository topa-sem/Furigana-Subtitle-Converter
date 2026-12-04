# Furigana Subtitle Converter (SRT → ASS)

Turns Japanese `.srt` subtitles into `.ass` subtitles with **furigana**: small hiragana
printed above every kanji. Any player that renders ASS shows them: mpv, VLC, MPC-HC/BE,
PotPlayer and others.

## Preview

<p align="center">
  <img src="docs/images/preview-could-you-come-again.jpg" width="49%"
       alt="Video frame with the English line 'could you come again?' at the top and the Japanese line また来てもらえますか？ at the bottom, with the furigana き above 来">
  <img src="docs/images/preview-what-are-you-drawing.jpg" width="49%"
       alt="Video frame with the English line 'What are you drawing?' at the top and the Japanese line 何を描いているのですか？ at the bottom, with furigana なに above 何 and えが above 描">
</p>
<p align="center"><em>Played in VLC: Japanese with furigana at the bottom, English subtitles merged in at the top.</em></p>

<p align="center">
  <img src="docs/images/app-window.png" width="85%"
       alt="The converter window: a list of subtitle files, settings tabs for appearance, English subtitles and readings, a live preview of the subtitle style, and the conversion log">
</p>
<p align="center"><em>The app: add files or whole folders, adjust the style with a live preview, then convert.</em></p>

## Install

Requires Python 3.10+. The Python dependencies are **SudachiPy** with its core dictionary
(readings), **fontTools** (font measurement) and **Pillow** (the live preview).

### Windows

```
pip install -r requirements.txt
```

For a Desktop shortcut, right-click `create_shortcut.ps1` and choose **Run with PowerShell**.
Run it again if you move the folder.

### Arch Linux

```
bash install.sh
```

The script:
1. Installs any missing system packages with pacman, after asking: `python`, `tk` for the window,
   and `noto-fonts-cjk` if no Japanese font is installed.
2. Creates a private Python environment in `./.venv`. Arch's system Python is externally
   managed, so nothing is installed into it.
3. Adds the `furigana-ass` and `furigana-ass-gui` commands to `~/.local/bin`.
4. Adds a **Furigana Subtitle Converter** entry to the application menu, so `.srt` files can also
   be opened with it from the file manager.

Run `bash install.sh` again to update. `bash install.sh --uninstall` removes everything it created.

Other Linux distributions work too: install Python 3, Tk and a Japanese font with your package
manager, then run `bash install.sh`. If you use pipx, `pipx install .` also works.

### Android

An Android app (Android 8.0 or newer) is in [`android/`](android/README.md). It is this converter
ported to Kotlin: same readings, same layout, and for the same settings and font the same `.ass`
files. It has the same settings, the live preview and the English track. Download the APK from
the [latest release](https://github.com/topa-sem/Furigana-Subtitle-Converter/releases/latest);
[android/README.md](android/README.md) explains how to install, use and build it.

<p align="center">
  <img src="docs/images/android-app.png" width="70%"
       alt="The Android app: the Files tab with two subtitles and their English matches and the conversion log, and the Style tab with a preview of Japanese text with furigana under an English line">
</p>

## Use

**Window:**
- Windows: use the **Furigana Converter** Desktop shortcut, or double-click `Furigana Converter.pyw`.
- Linux: run `furigana-ass-gui`, or open it from the application menu.
- Either: run `python -m furigana_ass` with no arguments.

Add `.srt` files and click **Convert**.

**To convert a whole folder at once,** use any of these:
- Click **Add folder…**.
- Drop the folder onto the Desktop shortcut (Windows).
- Open the folder with the app from your file manager (Linux).

If the folder has sub-folders with subtitles (e.g. `Season 1/`, `Season 2/`), the app asks
whether to include them. Files are converted in episode order (2 before 10). A file that fails
is reported and skipped, and the rest still convert. When writing to an output **Folder**, the
sub-folder layout is kept, so episodes with the same name in different seasons don't overwrite
each other.

The **Preview** on the right redraws as you change the font, size, colours, outline or shadow:
- It uses the same font file and layout as the converter, so it matches what your player will show.
- Type your own **Sample text**.
- Switch between **Close-up** and **Whole screen**.
- Choose a **Background**. **Picture…** lets you use a screenshot from your video to judge readability.

**Drag and drop (Windows):** drop `.srt` files or whole folders (sub-folders included) onto
`convert.bat`. Each file's `.ass` is written next to it.

**Command line** (`furigana-ass` on Linux after `install.sh`, or `python -m furigana_ass`):

```
furigana-ass episode01.srt                 # writes episode01.ass
furigana-ass ~/Videos/MyShow               # every .srt in the folder
furigana-ass ~/Videos/MyShow -r            # ...and in its sub-folders (Season 1/, Season 2/, ...)
furigana-ass ~/Videos/MyShow -r -o ~/subs  # write into ~/subs, keeping the sub-folders
furigana-ass "season1/*.srt" -o out/       # wildcards work too
furigana-ass ep01.srt --user-dict names.tsv --size 70 --ruby-color "#FFE08A"
furigana-ass --list-fonts                  # installed Japanese fonts
furigana-ass --help                        # all options
```

Useful options:

| Option | Default | Meaning |
|---|---|---|
| `-r`, `--recursive` | off | Also convert `.srt` files in sub-folders of the given folders. |
| `-o`, `--output` | next to each `.srt` | Output folder, or an `.ass` file name when converting one file. |
| `--font` | automatic | Font family. It must be installed (see `--list-fonts`). The default is the first installed of Yu Gothic, Meiryo, Hiragino Sans, Noto Sans CJK JP, Source Han Sans JP, IPAexGothic, … |
| `--no-bold` | bold | Use the regular weight. |
| `--size` | `64` | Text size in pixels at 1080p. |
| `--ruby-ratio` | `0.5` | Furigana size relative to the text. |
| `--res` | `1920x1080` | Script resolution. Only the aspect ratio needs to match the video (e.g. `1440x1080` for 4:3). |
| `--engine` | `auto` | `sudachi`, or `pykakasi` if you install it (`pip install pykakasi`; lighter but makes more mistakes). |
| `--user-dict` | none | Your own readings (see below). |
| `--katakana` | off | Furigana in katakana. |
| `--color`, `--ruby-color`, `--outline-color`, `--outline`, `--shadow` | | Styling. |
| `--ruby-gap`, `--line-gap`, `--margin-v`, `--margin-h` | | Spacing. |

## English subtitles at the top

You can merge a second subtitle, such as English (any language works), into the same `.ass`. It
is shown at the top of the screen, while the Japanese with furigana stays at the bottom.

**In the window:** open the **English (top)** tab, tick **Add English subtitles at the top**, and
choose where to find them:
- **Find automatically:** looks next to each Japanese file, and in an `en/`, `English/` or `Subs/`
  sub-folder.
- **From:** pick one English `.srt` file, or a folder of English subtitles.

The file list shows which English file was matched to each Japanese one (`＋ EN: …`), so you can
check before converting. Font, size and colour of the English text are set on the same tab, and
the preview shows both.

**Command line:**

```
furigana-ass ep01.ja.srt --english ep01.en.srt
furigana-ass ~/Videos/MyShow -r --english auto           # matches every episode automatically
furigana-ass ~/Videos/MyShow -r --english ~/Subs/English --english-color "#FFE08A"
```

**How files are matched**, first rule that fits:
1. **Same name** apart from language tags: `ep01.ja.srt` ↔ `ep01.en.srt`, `Show 01 [jpn].srt` ↔
   `Show 01 [eng].srt`.
2. **Same episode number:** `[Group] Show - 05 (1080p).srt` ↔ `Show.S01E05.WEB.en.srt`. When both
   names have a season number, it must match too.
3. **One of each:** a single Japanese file with a single English file, e.g. a movie.

Which file is Japanese is decided by its text, not its name. When you add a folder, English
`.srt` files in it are not converted on their own. The two subtitles keep their own timings.
English lines are wrapped into evenly balanced lines. If a Japanese subtitle also uses the top
of the screen (e.g. a sign), the two never overlap.

## Fixing readings: the user dictionary

Automatic readings are good but not perfect, especially for character names and invented
words (炭治郎, 鬼殺隊). Put corrections in a UTF-8 text file, one `word<TAB>reading` per line
(see `user_dict.example.tsv`):

```
炭治郎	たんじろう
鬼殺隊	きさつたい
```

These entries always win. Okurigana is handled automatically: `承る	うけたまわる` puts
うけたまわ above 承.

On top of the dictionary engine, built-in rules choose readings from the surrounding words.

**Numbers with counters.** A counter's sound depends on the number in front of it, so the reading
is worked out for the whole expression:

| | |
|---|---|
| 分 / 本 / 匹 / 杯 | 1分 いっぷん, 3分 さんぷん, 2分 にふん · 3本 さんぼん, 6本 ろっぽん · 3匹 さんびき · 1杯 いっぱい |
| 回 / 階 / 個 / ヶ月 | 6回 ろっかい · 3階 さんがい · 10個 じゅっこ · 6ヶ月 ろっかげつ |
| 歳 / 足 / 軒 / 泊 | 8歳 はっさい, 20歳 はたち · 3足 さんぞく · 3軒 さんげん · 3泊 さんぱく |
| 日 / 月 / 時 / 人 | 2日 ふつか, 20日 はつか, 4月1日 ついたち · 4月 しがつ, 9月 くがつ · 4時 よじ · 1人 ひとり, 4人 よにん |
| Compounds | 4時間 よじかん · 1週間 いっしゅうかん · 2日間 ふつかかん · 3人分 さんにんぶん · 2回目 にかいめ |
| Other forms | 何本 なんぼん, 何分 なんぷん · 1000本 せんぼん · 三分の一 さんぶんのいち · ２０２４年, 1,000円 |

Numbers written with digits up to 99 get one reading over the whole expression (`10分` → じゅっぷん).
Bigger numbers get it over the counter only (`2024年` → ねん). Kanji numbers are split
(三[さん]本[ぼん]) unless the reading can't be split (二日 → ふつか, 一人 → ひとり). Words where a
number isn't a count keep their dictionary reading: 十分だ (じゅうぶん, "enough"), 一人前, 三日月.

**Other words read by context:**
- 何 → なに / なん (何を, 何で).
- 何時 → なんじ / いつ (今何時？, 何時から).
- 開く → あく / ひらく (ドアが開いた, 店を開いた).
- 中 → じゅう / ちゅう (世界中, 一年中, 会議中).
- 人気 → ひとけ in 人気のない場所.
- 辛い → からい when the line is about food, otherwise つらい.
- Dialogue-style readings: 私 わたし, 明日 あした, 明後日 あさって, 日本 にほん, 言う い, 一昨日 おととい.

Some readings can't be decided from the words alone; add those to the user dictionary.
`--no-fixes` turns all of these rules off.

## How it works

1. **Parse** the SRT: auto-detects UTF-8/UTF-16/Shift-JIS, strips `<i>`/`<font>` tags, and
   keeps `{\an8}` (top) and other position tags.
2. **Read** each line with SudachiPy (morphological analysis in long-unit mode). Each word's
   reading is split from its okurigana, so 食べる gets た over 食 only.
3. **Lay out.** ASS has no ruby (furigana) feature, so every line is placed with `\pos`. Each
   furigana is a separate small event centred over its kanji. Positions come from the real
   glyph advance widths of the font, in the same units libass and VSFilter use (font size =
   `usWinAscent + usWinDescent`). The script sets `Kerning: no`, which matches both renderers,
   so the computed and rendered positions agree to the pixel.
   - Furigana wider than their kanji are pushed apart so they never overlap.
   - Lines too wide for the screen are shrunk to fit.
   - Subtitles shown at the same time are stacked instead of drawn on top of each other.

## Preview without a video

`tools/preview.py` renders a picture of each subtitle using ffmpeg (needs a build with libass):

```
python tools/preview.py episode01.ass                     # plain background
python tools/preview.py episode01.ass --video episode01.mkv
```

## Things to know

- **The font must be installed on the machine that plays the video.** Positions are computed
  for that exact font. If the player substitutes another font, furigana will drift. Yu Gothic
  ships with Windows. On Arch, `noto-fonts-cjk` provides Noto Sans CJK JP. If you make
  subtitles on Windows and watch on Linux (or the reverse), pick a font installed on both,
  e.g. install Noto Sans CJK JP on Windows too.
- **Don't let the player override subtitle styles.** For example, VLC's "force subtitle style"
  or mpv's `--sub-ass-override=force` replace the font and break the alignment. Default player
  settings are fine.
- Italic, bold and colour tags from the SRT are removed, because they would change glyph widths.
- Each output event is positioned explicitly. To restyle, re-run the converter with new options
  instead of editing the `Main`/`Ruby` styles in Aegisub.

## Tests

```
python -m pytest tests
```

The Android version has its own tests, which compare its results with this converter's; see
[android/README.md](android/README.md#tests).

Output was verified by rendering with libass (the engine in mpv, VLC and ffmpeg), on Windows
and on Arch Linux.
