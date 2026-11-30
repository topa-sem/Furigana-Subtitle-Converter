import os
import re
import sys

import pytest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from furigana_ass.ass import ass_color, ass_time  # noqa: E402
from furigana_ass.converter import Converter  # noqa: E402
from furigana_ass.fonts import FontMetrics, default_font_name, find_face  # noqa: E402
from furigana_ass.layout import Layouter, RenderOptions, _spread  # noqa: E402
from furigana_ass.reading import Furiganizer, Segment, align_reading, available_engines  # noqa: E402
from furigana_ass.srt import clean_cue_text, parse_srt  # noqa: E402

needs_sudachi = pytest.mark.skipif("sudachi" not in available_engines(), reason="SudachiPy not installed")


def ruby_pairs(segments):
    return [(s.text, s.ruby) for s in segments if s.ruby]


# --- alignment ---------------------------------------------------------------------

@pytest.mark.parametrize(
    "surface, reading, expected",
    [
        ("食べる", "タベル", [("食", "た"), ("べる", None)]),
        ("引き出し", "ひきだし", [("引", "ひ"), ("き", None), ("出", "だ"), ("し", None)]),
        ("お母さん", "おかあさん", [("お", None), ("母", "かあ"), ("さん", None)]),
        ("日本語", "ニホンゴ", [("日本語", "にほんご")]),
        ("3人だ", "サンニンダ", [("3人", "さんにん"), ("だ", None)]),       # ambiguous split: group ruby
        ("Tシャツ屋", "ティーシャツヤ", [("T", None), ("シャツ", None), ("屋", "や")]),
        ("ひらがな", "ひらがな", [("ひらがな", None)]),
        ("漢字", "", [("漢字", None)]),          # unknown reading: no furigana
        ("漢字", "漢字", [("漢字", None)]),      # reading is not kana: no furigana
        ("人々", "ひとびと", [("人々", "ひとびと")]),
    ],
)
def test_align_reading(surface, reading, expected):
    assert [(s.text, s.ruby) for s in align_reading(surface, reading)] == expected


def test_align_reading_fallback_keeps_matching_okurigana():
    # Reading doesn't match the kana inside the word; outer okurigana still split off.
    segs = align_reading("一ケ月だ", "いっかげつだ")
    assert segs[-1] == Segment("だ")
    assert segs[0].ruby == "いっかげつ"


# --- readings ----------------------------------------------------------------------

@pytest.fixture(scope="module")
def fz():
    if "sudachi" not in available_engines():
        pytest.skip("SudachiPy not installed")
    return Furiganizer("sudachi")


@needs_sudachi
@pytest.mark.parametrize(
    "text, expected",
    [
        ("今日は一人で東京へ行った。", [("今日", "きょう"), ("一人", "ひとり"), ("東京", "とうきょう"), ("行", "い")]),
        ("お母さんは台所で料理を作っている", [("母", "かあ"), ("台所", "だいどころ"), ("料理", "りょうり"), ("作", "つく")]),
        ("何をしているの？", [("何", "なに")]),
        ("何でそうなるの", [("何", "なん")]),
        ("何これ？", [("何", "なに")]),
        ("私は日本人です", [("私", "わたし"), ("日本人", "にほんじん")]),
        ("一日中", [("一日中", "いちにちじゅう")]),
        ("そう言うと思った", [("言", "い"), ("思", "おも")]),
        ("大丈夫？　怪我はない？", [("大丈夫", "だいじょうぶ"), ("怪我", "けが")]),
    ],
)
def test_readings(fz, text, expected):
    segs = fz.annotate(text)
    assert "".join(s.text for s in segs) == text
    assert ruby_pairs(segs) == expected


@pytest.mark.parametrize(
    "n, counter, expected",
    [
        (1, "分", "いっぷん"), (2, "分", "にふん"), (3, "分", "さんぷん"), (4, "分", "よんぷん"), (6, "分", "ろっぷん"),
        (10, "分", "じゅっぷん"), (30, "分", "さんじゅっぷん"), (45, "分", "よんじゅうごふん"), (100, "分", "ひゃっぷん"),
        (None, "分", "なんぷん"), (1, "本", "いっぽん"), (3, "本", "さんぼん"), (4, "本", "よんほん"),
        (300, "本", "さんびゃっぽん"), (1000, "本", "せんぼん"), (3, "匹", "さんびき"), (6, "匹", "ろっぴき"),
        (1, "杯", "いっぱい"), (3, "杯", "さんばい"), (3, "泊", "さんぱく"), (3, "階", "さんがい"), (6, "回", "ろっかい"),
        (10, "個", "じゅっこ"), (6, "ヶ月", "ろっかげつ"), (4, "月", "しがつ"), (7, "月", "しちがつ"), (9, "月", "くがつ"),
        (2, "日", "ふつか"), (10, "日", "とおか"), (14, "日", "じゅうよっか"), (17, "日", "じゅうしちにち"),
        (20, "日", "はつか"), (24, "日", "にじゅうよっか"), (1, "人", "ひとり"), (2, "人", "ふたり"), (4, "人", "よにん"),
        (4, "時", "よじ"), (9, "時", "くじ"), (4, "時間", "よじかん"), (2024, "年", "にせんにじゅうよねん"),
        (8, "歳", "はっさい"), (20, "歳", "はたち"), (21, "歳", "にじゅういっさい"), (3, "足", "さんぞく"),
        (3, "軒", "さんげん"), (4, "円", "よえん"), (1500, "円", "せんごひゃくえん"), (3, "羽", "さんば"),
        (1, "週間", "いっしゅうかん"), (2, "日間", "ふつかかん"), (3, "人分", "さんにんぶん"), (1, "回目", "いっかいめ"),
    ],
)
def test_counter_readings(n, counter, expected):
    from furigana_ass.numbers import counter_reading

    num, cnt, _fused = counter_reading(n, counter)
    assert num + cnt == expected


def test_parse_number_and_dates():
    from furigana_ass.numbers import counter_reading, number_reading, parse_number

    assert [parse_number(t) for t in ("21", "２１", "1,000", "二十一", "二〇二四", "一万二千")] == [
        21, 21, 1000, 21, 2024, 12000]
    assert parse_number("何") is None
    assert number_reading(12000) == "いちまんにせん"
    assert counter_reading(1, "日", date=True)[:2] == ("つい", "たち")  # 4月1日
    assert counter_reading(1, "日")[:2] == ("いち", "にち")  # 1日 (one day)


@needs_sudachi
@pytest.mark.parametrize(
    "text, expected",
    [
        # numbers + counters: digits get one reading over the whole expression (up to 99)
        ("あと1分だけ", [("1分", "いっぷん")]),
        ("3階に住んでる", [("3階", "さんがい"), ("住", "す")]),
        ("4月1日は休み", [("4月", "しがつ"), ("1日", "ついたち"), ("休", "やす")]),
        ("1日中寝てた", [("1日", "いちにち"), ("中", "じゅう"), ("寝", "ね")]),
        ("20日に帰る", [("20日", "はつか"), ("帰", "かえ")]),
        ("30分かかる", [("30分", "さんじゅっぷん")]),
        ("1000本の桜", [("本", "ぼん"), ("桜", "さくら")]),  # big numbers: reading over the counter only
        ("三本の矢", [("三", "さん"), ("本", "ぼん"), ("矢", "や")]),
        ("二日も寝てない", [("二日", "ふつか"), ("寝", "ね")]),
        ("四人で行こう", [("四", "よ"), ("人", "にん"), ("行", "い")]),
        ("一年中暑い", [("一", "いち"), ("年", "ねん"), ("中", "じゅう"), ("暑", "あつ")]),
        ("十分だよ", [("十分", "じゅうぶん")]),  # "enough", a dictionary word
        ("十分待ってくれ", [("十", "じゅっ"), ("分", "ぷん"), ("待", "ま")]),  # ten minutes
        ("三分の一", [("三", "さん"), ("分", "ぶん"), ("一", "いち")]),
        ("何年かかった？", [("何", "なん"), ("年", "ねん")]),
        ("20歳の誕生日", [("20歳", "はたち"), ("誕生日", "たんじょうび")]),
        ("三日月が綺麗", [("三日月", "みかづき"), ("綺麗", "きれい")]),
        ("一人前の大人", [("一人前", "いちにんまえ"), ("大人", "おとな")]),
        ("4月中に終わらせる", [("4月", "しがつ"), ("中", "ちゅう"), ("終", "お")]),
        # other context-dependent words
        ("明後日また来て", [("明後日", "あさって"), ("来", "き")]),
        ("今何時？", [("今", "いま"), ("何時", "なんじ")]),
        ("何時からいたの", [("何時", "いつ")]),
        ("ドアが開いた", [("開", "あ")]),
        ("店を開いた", [("店", "みせ"), ("開", "ひら")]),
        ("人気のない場所", [("人気", "ひとけ"), ("場所", "ばしょ")]),
        ("彼は人気がある", [("彼", "かれ"), ("人気", "にんき")]),
        ("辛いカレーが好き", [("辛", "から"), ("好", "す")]),
        ("辛い思い出", [("辛", "つら"), ("思", "おも"), ("出", "で")]),
        ("部屋中探した", [("部屋", "へや"), ("中", "じゅう"), ("探", "さが")]),
        ("会議中です", [("会議", "かいぎ"), ("中", "ちゅう")]),
        ("上の階", [("上", "うえ"), ("階", "かい")]),
        ("会議を行った", [("会議", "かいぎ"), ("行", "おこな")]),
        ("学校に行った", [("学校", "がっこう"), ("行", "い")]),
    ],
)
def test_context_readings(fz, text, expected):
    segs = fz.annotate(text)
    assert "".join(s.text for s in segs) == text
    assert ruby_pairs(segs) == expected


@needs_sudachi
def test_user_dict_overrides_and_katakana():
    f = Furiganizer("sudachi", user_dict={"炭治郎": "タンジロウ"}, katakana=True)
    assert ruby_pairs(f.annotate("炭治郎が来た")) == [("炭治郎", "タンジロウ"), ("来", "キ")]


# --- SRT -----------------------------------------------------------------------------

def test_parse_srt_tolerant():
    text = (
        "﻿1\r\n00:00:01,000 --> 00:00:02,500\r\n<i>こんにちは</i>\r\n\r\n"
        "2\n00:00:03.5 --> 00:00:04,000 X1:0\n{\\an8}上の字幕\\N二行目\n"
        "3\n00:01:00,000 --> 00:01:01,000\n続き\n"
    )
    cues = [clean_cue_text(c) for c in parse_srt(text)]
    assert [(c.start_ms, c.end_ms) for c in cues] == [(1000, 2500), (3500, 4000), (60000, 61000)]
    assert cues[0].lines == ["こんにちは"]
    assert cues[1].lines == ["上の字幕", "二行目"] and cues[1].alignment == 8
    assert cues[2].lines == ["続き"]


def test_ass_unsafe_characters_are_neutralised():
    cue = clean_cue_text(parse_srt("1\n00:00:00,000 --> 00:00:01,000\na{b}c\\d\n")[0])
    assert "{" not in cue.lines[0] and "\\" not in cue.lines[0]


def test_ass_time_and_color():
    assert ass_time(3_723_456) == "1:02:03.46"
    assert ass_color("#FF8000") == "&H000080FF"
    assert ass_color("#000000", 0x80) == "&H80000000"


# --- layout --------------------------------------------------------------------------

def test_spread_removes_overlaps_and_keeps_order():
    items = [(100, 80), (120, 80), (400, 40)]
    centres = _spread(items, 0, 1000, 4)
    left_right = [(c - w / 2, c + w / 2) for c, (_, w) in zip(centres, items)]
    for (l1, r1), (l2, r2) in zip(left_right, left_right[1:]):
        assert r1 + 4 <= l2 + 1e-6
    assert centres[2] == 400  # untouched item stays put
    assert abs((centres[0] + centres[1]) / 2 - 110) < 1e-6  # cluster centred on its members


def _metrics():
    face = find_face(default_font_name(), bold=True)
    return FontMetrics(face.path, face.index) if face else FontMetrics(None)


def test_ruby_centred_over_its_kanji():
    m = _metrics()
    opts = RenderOptions()
    lay = Layouter(opts, m, m).layout_cue([[Segment("今日", "きょう"), Segment("はいい天気")]])
    main = next(p for p in lay.placements if p.kind == "main")
    ruby = next(p for p in lay.placements if p.kind == "ruby")
    pos = m.positions("今日はいい天気", opts.font_size)
    assert ruby.x == pytest.approx(main.x + pos[2] / 2)
    assert main.x + pos[-1] / 2 == pytest.approx(opts.play_res_x / 2)  # line centred
    # Furigana ink sits exactly ruby_gap above the kanji ink, whatever the font's line box looks like.
    kanji_ink_top = main.y - opts.font_size + (m.ascent - m.kanji_top) * m.scale(opts.font_size)
    ruby_ink_bottom = ruby.y - (m.descent + m.kana_bottom) * m.scale(opts.ruby_size)
    assert kanji_ink_top - ruby_ink_bottom == pytest.approx(opts.ruby_gap * opts.font_size)


def test_long_line_is_shrunk_to_fit():
    m = _metrics()
    opts = RenderOptions()
    lay = Layouter(opts, m, m).layout_cue([[Segment("あ" * 60)]])
    main = lay.placements[0]
    assert main.scale < 1
    assert m.width("あ" * 60, opts.font_size * main.scale) <= opts.play_res_x - 2 * opts.margin_h + 1e-6


def test_preview_render_draws_text_where_the_layout_says():
    pytest.importorskip("PIL")
    from furigana_ass import render

    m = _metrics()
    if m.approximate:
        pytest.skip("no Japanese font installed")
    opts = RenderOptions(outline=0, shadow=0, primary_color="#FFFFFF", ruby_color="#FF0000")
    lay = Layouter(opts, m, m).layout_cue([[Segment("漢字", "かんじ")]])
    bg = render.make_background(opts.play_res_x, opts.play_res_y, "dark")
    img = render.render_frame(opts, m, lay.placements, bg)
    assert img.size == (opts.play_res_x, opts.play_res_y)
    l, t, r, b = (int(v) for v in render.text_bbox(opts, m, lay.placements))
    pixels = img.crop((l, t, r, b)).getcolors(1 << 20)
    assert any(c[:3] == (255, 255, 255) for _n, c in pixels)  # white main text
    assert any(c[0] > 200 and c[1] < 60 for _n, c in pixels)  # red furigana
    assert img.crop((0, 0, opts.play_res_x, t - 5)).getextrema() == bg.crop((0, 0, opts.play_res_x, t - 5)).getextrema()


# --- folders -------------------------------------------------------------------------

SRT = "1\n00:00:01,000 --> 00:00:02,000\n漢字を読む\n"


def _make_tree(root):
    for rel in ["ep10.srt", "ep2.srt", "notes.txt", "Season 2/ep1.SRT", "Season 2/ep2.srt", ".hidden/x.srt",
                "[Group] Show - 01.srt"]:
        p = root / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(SRT, encoding="utf-8")


def test_find_srt_files_natural_order_and_recursion(tmp_path):
    from furigana_ass.converter import find_srt_files

    _make_tree(tmp_path)
    names = [os.path.relpath(p, tmp_path).replace(os.sep, "/") for p in find_srt_files(str(tmp_path))]
    assert names == ["[Group] Show - 01.srt", "ep2.srt", "ep10.srt"]
    deep = [os.path.relpath(p, tmp_path).replace(os.sep, "/") for p in find_srt_files(str(tmp_path), True)]
    assert deep == ["[Group] Show - 01.srt", "ep2.srt", "ep10.srt", "Season 2/ep1.SRT", "Season 2/ep2.srt"]


def test_output_paths_mirror_subfolders(tmp_path):
    from furigana_ass.converter import output_paths

    ins = [str(tmp_path / "show" / "S1" / "ep1.srt"), str(tmp_path / "show" / "S2" / "ep1.srt")]
    assert output_paths(ins) == [os.path.splitext(p)[0] + ".ass" for p in ins]
    out = str(tmp_path / "out")
    assert output_paths(ins, out) == [os.path.join(out, "S1", "ep1.ass"), os.path.join(out, "S2", "ep1.ass")]


@needs_sudachi
def test_cli_converts_whole_folder_and_survives_bad_files(tmp_path, capsys, monkeypatch):
    from furigana_ass import cli
    from furigana_ass.converter import Converter as RealConverter

    _make_tree(tmp_path / "in")
    (tmp_path / "in" / "ep2.en.srt").write_text("1\n00:00:01,000 --> 00:00:02,000\nHello\n", encoding="utf-8")
    out = tmp_path / "out"
    assert cli.main([str(tmp_path / "in"), "-r", "-o", str(out)]) == 0
    made = sorted(os.path.relpath(p, out).replace(os.sep, "/") for p in map(str, out.rglob("*.ass")))
    assert made == ["Season 2/ep1.ass", "Season 2/ep2.ass", "[Group] Show - 01.ass", "ep10.ass", "ep2.ass"]
    captured = capsys.readouterr()
    assert "Done: 5 converted." in captured.out
    assert "skipped 1 non-Japanese" in captured.err  # the English file is not converted on its own

    # A file that fails is reported and the others still convert.
    class Flaky(RealConverter):
        def convert_file(self, path, *a, **k):
            if path.endswith("ep10.srt"):
                raise ValueError("boom")
            return super().convert_file(path, *a, **k)

    monkeypatch.setattr("furigana_ass.converter.Converter", Flaky)
    assert cli.main([str(tmp_path / "in"), "-o", str(tmp_path / "out2")]) == 1
    captured = capsys.readouterr()
    assert "FAILED" in captured.err and "Done: 2 converted, 1 failed." in captured.out
    assert cli.main([str(tmp_path / "missing")]) == 2


# --- English (second) track -------------------------------------------------------------

EN = "1\n00:00:01,000 --> 00:00:03,000\nI went to Tokyo by myself today.\n"
ZH = "1\n00:00:01,000 --> 00:00:03,000\n我今天一个人去了东京。\n"


def _write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")
    return str(path)


def test_language_detection(tmp_path):
    from furigana_ass.pairing import is_japanese_subtitle

    assert is_japanese_subtitle(_write(tmp_path / "a.srt", SRT))
    assert not is_japanese_subtitle(_write(tmp_path / "b.srt", EN))
    assert not is_japanese_subtitle(_write(tmp_path / "c.srt", ZH))  # kanji but no kana: Chinese


def test_pairing_by_name_episode_and_folder(tmp_path):
    from furigana_ass.pairing import pair_subtitles

    ja1 = _write(tmp_path / "show" / "ep01.ja.srt", SRT)
    en1 = _write(tmp_path / "show" / "ep01.en.srt", EN)
    ja2 = _write(tmp_path / "show" / "[Group] Show - 02 (1080p).srt", SRT)
    en2 = _write(tmp_path / "show" / "Show.S01E02.1080p.WEB.AAC2.0.H.264.eng.srt", EN)
    ja3 = _write(tmp_path / "show" / "ep03.srt", SRT)
    en3 = _write(tmp_path / "show" / "English" / "ep03.srt", EN)  # en/English/Subs sub-folder
    ja4 = _write(tmp_path / "show" / "ep04.srt", SRT)  # no English
    assert pair_subtitles([ja1, ja2, ja3, ja4], "auto") == {ja1: en1, ja2: en2, ja3: en3, ja4: None}

    # A separate folder of English subtitles, matched by episode number.
    eng_dir = tmp_path / "english"
    e1 = _write(eng_dir / "Show 1x01.srt", EN)
    e2 = _write(eng_dir / "Show 1x02.srt", EN)
    assert pair_subtitles([ja1, ja2], str(eng_dir)) == {ja1: e1, ja2: e2}
    # One Japanese file + one chosen English file always pair.
    assert pair_subtitles([ja4], e2) == {ja4: e2}


def test_wrap_text_is_balanced():
    from furigana_ass.layout import wrap_text

    m = _metrics()
    text = "I never thought I would see you here again after all these years, my old friend."
    lines = wrap_text(m, text, 52, 1200)
    assert len(lines) == 2 and " ".join(lines) == text
    widths = [m.width(line, 52) for line in lines]
    assert max(widths) <= 1200 and min(widths) / max(widths) > 0.7  # evenly split, not greedy


@needs_sudachi
def test_merged_english_track_sits_at_top_and_avoids_japanese_top_cues():
    ja = SRT + "\n2\n00:00:01,500 --> 00:00:02,500\n{\\an8}看板の文字\n"
    en = "1\n00:00:00,500 --> 00:00:03,000\nI read the kanji.\n"
    conv = Converter(RenderOptions(second_color="#FFE08A"), Furiganizer("sudachi"))
    ass, n_cues, _n_ruby, n_second = conv.convert_text(ja, "t", en)
    assert (n_cues, n_second) == (2, 1)
    assert re.search(r"^Style: Second,.*,52,&H008AE0FF,", ass, re.M)
    second = re.search(r"Dialogue: 0,0:00:00\.50,0:00:03\.00,Second,,0,0,0,,\{\\an8\\pos\(960,40\)\}I read the kanji\.", ass)
    assert second
    # The Japanese {\an8} cue starts while the English line is on screen, so it goes below it.
    top_cue_y = float(re.search(r"\\an1\\pos\([\d.]+,([\d.]+)\)\}看板の文字", ass).group(1))
    assert top_cue_y - RenderOptions().font_size > 40 + 52


@needs_sudachi
def test_cli_english_auto(tmp_path, capsys):
    from furigana_ass.cli import main

    ja = _write(tmp_path / "ep01.ja.srt", SRT)
    _write(tmp_path / "ep01.en.srt", EN)
    assert main([str(tmp_path), "--english", "auto"]) == 0
    out = capsys.readouterr().out
    assert "English subtitles found for 1 of 1" in out and "+ English: ep01.en.srt" in out
    with open(os.path.splitext(ja)[0] + ".ass", encoding="utf-8-sig") as fh:
        assert "I went to Tokyo by myself today." in fh.read()


@needs_sudachi
def test_end_to_end_convert_text():
    srt = (
        "1\n00:00:01,000 --> 00:00:03,000\n漢字を読む\n\n"
        "2\n00:00:02,000 --> 00:00:04,000\n同時の字幕\n"
    )
    ass, n_cues, n_ruby, _n2 = Converter(RenderOptions(), Furiganizer("sudachi")).convert_text(srt, "t")
    assert n_cues == 2 and n_ruby == 4  # 漢字 読 / 同時 字幕
    assert "Kerning: no" in ass and "PlayResX: 1920" in ass
    mains = re.findall(r"Dialogue: 0,.*?\\pos\(([\d.]+),([\d.]+)\)", ass)
    # The overlapping second cue is lifted above the first instead of drawing on top of it.
    assert float(mains[1][1]) < float(mains[0][1]) - RenderOptions().font_size
