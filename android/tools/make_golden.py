"""Reference results from the Python converter, for the Android port's tests.

The Android app re-implements the converter in Kotlin (android/core). Its tests compare the
Kotlin results with these files, so both versions read, measure and lay out text the same way.

    python android/tools/make_golden.py FONT_DIR

FONT_DIR holds the font files named in FONTS (copied from Windows, Android and Android Studio);
missing ones are skipped. Writes android/core/src/test/resources/golden/*.json. Then run the
Kotlin tests with the same folder and the Sudachi dictionary:

    cd android
    ./gradlew :core:test -Pfurigana.fontDir=FONT_DIR -Pfurigana.dict=.../sudachidict_core/resources/system.dic
"""

from __future__ import annotations

import dataclasses
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
sys.path.insert(0, ROOT)

from furigana_ass import numbers  # noqa: E402
from furigana_ass.converter import Converter, natural_key  # noqa: E402
from furigana_ass.fonts import FontMetrics, _read_faces  # noqa: E402
from furigana_ass.layout import RenderOptions  # noqa: E402
from furigana_ass.pairing import base_key, episode_key  # noqa: E402
from furigana_ass.reading import Furiganizer  # noqa: E402
from furigana_ass.srt import read_text_file  # noqa: E402

OUT = os.path.join(ROOT, "android", "core", "src", "test", "resources", "golden")

# (file, face index, ASS font name). Outline formats: TrueType (Yu Gothic, MS Gothic, Roboto),
# CFF (Inter), CID-keyed CFF (Noto Serif CJK on Android) and CFF2 (Noto Sans CJK on Android).
FONTS = [
    ("YuGothB.ttc", 0, "Yu Gothic"),
    ("YuGothR.ttc", 1, "Yu Gothic UI"),
    ("msgothic.ttc", 0, "MS Gothic"),
    ("msgothic.ttc", 2, "MS PGothic"),
    ("NotoSansCJK-Regular.ttc", 0, "Noto Sans CJK JP"),
    ("NotoSansCJK-Regular.ttc", 3, "Noto Sans CJK TC"),
    ("NotoSerifCJK-Regular.ttc", 0, "Noto Serif CJK JP"),
    ("Roboto-Regular.ttf", 0, "Roboto"),
    ("Inter-Regular.otf", 0, "Inter"),
]

WIDTH_TEXTS = [
    "今日は一人で東京へ行った。", "I went to Tokyo by myself today.", "［ナレーター］承りました。",
    "ｶﾀｶﾅ", "😀👍", "áe​", "𠮷野家", "",
]

CORPUS = """
今日は一人で東京へ行った。
お母さんは台所で料理を作っている
何をしているの？
何でそうなるの
何これ？
私は日本人です
一日中
そう言うと思った
大丈夫？　怪我はない？
あと1分だけ
3階に住んでる
4月1日は休み
1日中寝てた
20日に帰る
30分かかる
1000本の桜
三本の矢
二日も寝てない
四人で行こう
一年中暑い
十分だよ
十分待ってくれ
三分の一
何年かかった？
20歳の誕生日
三日月が綺麗
一人前の大人
4月中に終わらせる
明後日また来て
今何時？
何時からいたの
ドアが開いた
店を開いた
人気のない場所
彼は人気がある
辛いカレーが好き
辛い思い出
部屋中探した
会議中です
上の階
会議を行った
学校に行った
炭治郎が来た
承りました。少々お待ちください。
私は昨日、一ヶ月ぶりに
二十歳の誕生日を祝った
日本語を勉強しています。
［ナレーター］
また来てもらえますか？
何を描いているのですか？
2024年に始まった
1,000円しか持ってない
１２３４５円
二〇二四年の春
百本のバラ
三百円です
六百人が集まった
八千メートルの山
一万二千人
5時半に会おう
3時間目の授業
2回目のデート
1週間後に帰る
6ヶ月ぶりだね
10個ください
8歳の時に
3足の靴
3軒目の店
4泊5日の旅行
何本ある？
何分待った？
何人いるの？
何回も言ったでしょ
2人で行こう
1人じゃない
3匹の子豚
1杯どう？
7時に起きた
9月9日
4日後
14日の金曜日
24日はクリスマスイブ
第3話
二十人
二十
五十嵐さん
一緒に行こう
一番好きな食べ物
一つ、二つ、三つ
最初の一歩
三回戦で負けた
3位になった
100点満点
世界中の人々
一晩中泣いていた
今日中に終わらせる
体中が痛い
家中を掃除した
日本中が注目した
一年生になった
明日は雨だ
一昨日の夜
彼女は笑った
「早く来い！」と叫んだ
もう我慢できない
ありがとうございます
すみません、遅れました
お腹が空いた
雨が降ってきた
窓を開けて
花が開いた
目を開けて
口を開いた
人々は集まった
時々思い出す
山々が美しい
ＡＢＣ商事に勤めている
Tシャツを買った
CDを3枚買った
iPhoneを落とした
ｶﾀｶﾅの文字
ﾃﾞﾊﾟｰﾄに行く
𠮷野家で食べた
魑魅魍魎
薔薇が咲いた
檸檬を齧る
鬱陶しい
飛んで火に入る夏の虫
猿も木から落ちる
言ってることが分からない
何言ってんの？
何だよ、それ
何のために
何と言っても
何て言った？
何なの？
何か用？
何が欲しい？
何も知らない
何回目？
何曜日？
何時頃来る？
何時ですか
何時までいる？
何時に会う？
3時に会う
三時
鬼殺隊の剣士
""".strip().splitlines()

USER_DICT = {"炭治郎": "たんじろう", "鬼殺隊": "キサツタイ", "承る": "うけたまわる"}

SRT_EXTRA = """1
00:00:01,000 --> 00:00:03,000
漢字を読む

2
00:00:02,000 --> 00:00:04,000
同時の字幕

3
00:00:01,500 --> 00:00:02,500
{\\an8}看板の文字

4
00:00:05,000 --> 00:00:06,000
{\\an7}左上の字幕

5
00:00:05,000 --> 00:00:06,000
{\\an9}右上

6
00:00:06,100 --> 00:00:07,000
{\\an4}左の真ん中
二行目

7
00:00:06,100 --> 00:00:07,000
{\\a10}真ん中

8
00:00:07,100 --> 00:00:08,000
{\\an3}右下の字幕です

9
00:00:07,100 --> 00:00:08,000
{\\an1}<i>左下</i>&amp;<font color="#ff0000">赤</font>

10
00:00:08,100 --> 00:00:09,000
これはとても長い字幕です。画面の幅に収まらないので、自動的に縮小されるはずです。本当に長いですね。

11
00:00:09,000 --> 00:00:09,200
連続した字幕の一つ目

12
00:00:09,100 --> 00:00:10,000
連続した字幕の二つ目（少し重なる）

13
00:00:10,000 --> 00:00:11,000
𠮷野家で１０００円の牛丼を3杯食べた

14
00:00:11,000 --> 00:00:12,000
{\\an6}右の真ん中\\N{\\an5}もう一行
"""

EN_EXTRA = """1
00:00:00,500 --> 00:00:03,000
I read the kanji.

2
00:00:05,000 --> 00:00:06,500
This is a very long English subtitle line that will certainly need to be wrapped onto two lines.

3
00:00:08,000 --> 00:00:09,500
Supercalifragilisticexpialidocious-and-even-longer-without-any-spaces-at-all-to-break-it-on-whatsoever

4
00:00:10,000 --> 00:00:12,000
Two lines
on purpose
"""


def opts_dict(o: RenderOptions) -> dict:
    return dataclasses.asdict(o)


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__)
        return 2
    font_dir = sys.argv[1]
    os.makedirs(OUT, exist_ok=True)
    present = [f for f in FONTS if os.path.exists(os.path.join(font_dir, f[0]))]
    missing = sorted({f[0] for f in FONTS} - {f[0] for f in present})
    if missing:
        print("missing fonts (skipped):", ", ".join(missing))

    # --- fonts ---------------------------------------------------------------------------
    fonts = []
    for file, index, _name in present:
        path = os.path.join(font_dir, file)
        m = FontMetrics(path, index)
        faces = [dataclasses.asdict(f) for f in _read_faces(path)]
        for f in faces:
            f["path"] = file
        fonts.append({
            "file": file, "index": index, "upm": m.upm, "ascent": m.ascent, "descent": m.descent,
            "kanji_top": m.kanji_top, "kanji_bottom": m.kanji_bottom,
            "kana_top": m.kana_top, "kana_bottom": m.kana_bottom,
            "faces": faces,
            "positions": {t: m.positions(t, 64.0) for t in WIDTH_TEXTS},
        })
    write("fonts.json", fonts)

    # --- readings ------------------------------------------------------------------------
    def run(fz):
        return [[line, [[s.text, s.ruby] for s in fz.annotate(line)]] for line in CORPUS]

    write("readings.json", {
        "plain": run(Furiganizer("sudachi")),
        "katakana_user": run(Furiganizer("sudachi", USER_DICT, True, True)),
        "no_fixes": run(Furiganizer("sudachi", None, False, False)),
        "user_dict": USER_DICT,
    })

    # --- numbers -------------------------------------------------------------------------
    ns = [None, *range(0, 31), 34, 40, 44, 45, 50, 66, 77, 88, 99, 100, 101, 108, 110, 200, 300, 333, 600,
          800, 1000, 1001, 3000, 6000, 8000, 10000, 10010, 12000, 30000, 100000, 1000000, 100000000,
          10 ** 12, 3 * 10 ** 12 + 8]
    counters = list(numbers.COUNTERS) + list(numbers._COMPOUND)
    readings = []
    for c in counters:
        for n in ns:
            for date in ((False, True) if c == "日" else (False,)):
                readings.append([n, c, date, list(numbers.counter_reading(n, c, date=date))])
    parse = []
    for t in ["21", "２１", "1,000", "二十一", "二〇二四", "一万二千", "何", "十", "百五", "三千四百五十六",
              "一億二千万", "九千九百九十九兆", "〇", "零", "十万", "千", "万", "123456789012"]:
        try:
            parse.append([t, numbers.parse_number(t)])
        except ValueError:
            parse.append([t, "error"])
    write("numbers.json", {
        "counter_readings": readings,
        "parse": parse,
        "number_readings": [[n, numbers.number_reading(n)] for n in ns if n is not None],
        "counter_pattern": numbers.COUNTER_PATTERN,
    })

    # --- file names ----------------------------------------------------------------------
    names = [
        "ep01.ja.srt", "ep01.en.srt", "Ep 01.en.sdh.srt", "[Group] Show - 02 (1080p).srt",
        "Show.S01E02.1080p.WEB.AAC2.0.H.264.eng.srt", "Show 1x01.srt", "Show 01 [eng].srt",
        "Show 01 (English).srt", "Show_01_jpn.srt", "第12話.srt", "Movie.2019.1080p.x265.10bit.srt",
        "show.episode.7.srt", "Show - 05v2 [ABCD1234].srt", "ep2.srt", "ep10.srt", "notes.srt",
        "S2E3.srt", "Season 2 - E04.ja-JP.srt", "Ｓｈｏｗ　０５.srt", ".srt", "no_numbers_here.srt",
    ]
    write("names.json", {
        "base_key": [[n, base_key(n)] for n in names],
        "episode_key": [[n, list(episode_key(n)) if episode_key(n) else None] for n in names],
        "natural_sorted": sorted(names, key=natural_key),
    })

    # --- whole files -----------------------------------------------------------------------
    sample = read_text_file(os.path.join(ROOT, "samples", "sample.srt"))
    sample_en = read_text_file(os.path.join(ROOT, "samples", "sample.en.srt"))
    variants = [
        ("default", RenderOptions(), False),
        ("720p_colours", RenderOptions(primary_color="#FFE08A", ruby_color="#8AE0FF", outline_color="#202020",
                                       outline=2.0, shadow=0.0, font_size=70, ruby_ratio=0.45,
                                       second_size=40, second_color="#C0FFC0").at_resolution(1280, 720), False),
        ("4x3_regular_katakana", RenderOptions(bold=False, font_size=58, ruby_ratio=0.55)
         .at_resolution(1440, 1080), True),
    ]
    ass = []
    for file, index, name in present:
        if name in ("Roboto", "Inter"):
            continue
        path = os.path.join(font_dir, file)
        for label, base, katakana in variants:
            opts = dataclasses.replace(base, font_name=name, font_file=path, font_index=index)
            conv = Converter(opts, Furiganizer("sudachi", USER_DICT if katakana else None, True, katakana))
            for srt_name, srt, en in (("sample", sample, sample_en), ("extra", SRT_EXTRA, EN_EXTRA),
                                      ("extra_ja_only", SRT_EXTRA, None)):
                text, n_cues, n_ruby, n_second = conv.convert_text(srt, srt_name, en)
                o = opts_dict(opts)
                o["font_file"] = file
                ass.append({"font": file, "variant": label, "srt": srt_name, "katakana": katakana,
                            "user_dict": bool(katakana), "options": o, "cues": n_cues, "furigana": n_ruby,
                            "second_cues": n_second, "ass": text})
    write("ass.json", ass)
    write("inputs.json", {"extra_srt": SRT_EXTRA, "extra_en": EN_EXTRA})
    print("wrote", OUT)
    return 0


def write(name: str, data) -> None:
    big = name in ("numbers.json", "ass.json")  # compact; the others stay readable in diffs
    with open(os.path.join(OUT, name), "w", encoding="utf-8", newline="\n") as fh:
        json.dump(data, fh, ensure_ascii=False, indent=None if big else 1, separators=(",", ":") if big else None)
        fh.write("\n")


if __name__ == "__main__":
    sys.exit(main())
