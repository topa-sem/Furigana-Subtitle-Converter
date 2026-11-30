"""Readings of numbers with counters (助数詞), including the sound changes between them.

Japanese counters change their sound depending on the number in front of them:
1分 いっぷん, 2分 にふん, 3分 さんぷん; 1本 いっぽん, 3本 さんぼん; 3階 さんがい;
2日 ふつか, 20日 はつか; 4時 よじ, 9月 くがつ; 1人 ひとり, 4人 よにん; 20歳 はたち ...

:func:`counter_reading` returns the reading split into the number part and the counter part,
so furigana can be put over each (三[さん]本[ぼん]) or over the whole expression when the
reading can't be split sensibly (二日[ふつか], 一人[ひとり]).
"""

from __future__ import annotations

import re
import unicodedata

__all__ = ["parse_number", "number_reading", "counter_reading", "COUNTER_PATTERN", "NUMBER_PATTERN"]

_DIGIT = ["", "いち", "に", "さん", "よん", "ご", "ろく", "なな", "はち", "きゅう"]
_KANJI_DIGITS = {"〇": 0, "零": 0, "一": 1, "二": 2, "三": 3, "四": 4, "五": 5,
                 "六": 6, "七": 7, "八": 8, "九": 9}
_SMALL_UNITS = {"十": 10, "百": 100, "千": 1000}
_BIG_UNITS = {"万": 10**4, "億": 10**8, "兆": 10**12}

# Digits (with optional thousands commas), kanji numerals, or 何 (how many).
NUMBER_PATTERN = r"[0-9０-９]+(?:[,，][0-9０-９]{3})*|[〇零一二三四五六七八九十百千万億兆]+|何"


def parse_number(text: str) -> int | None:
    """'21', '２１', '1,000', '二十一', '二〇二四', '一万二千' -> int; '何' -> None. Raises ValueError."""
    if text == "何":
        return None
    t = unicodedata.normalize("NFKC", text).replace(",", "")
    if t.isdigit():
        return int(t)
    if len(t) > 1 and all(c in _KANJI_DIGITS for c in t):  # positional: 二〇二四
        return int("".join(str(_KANJI_DIGITS[c]) for c in t))
    total = section = num = 0
    for c in t:
        if c in _KANJI_DIGITS:
            num = _KANJI_DIGITS[c]
        elif c in _SMALL_UNITS:
            section += (num or 1) * _SMALL_UNITS[c]
            num = 0
        elif c in _BIG_UNITS:
            total += ((section + num) or 1) * _BIG_UNITS[c]
            section = num = 0
        else:
            raise ValueError(text)
    return total + section + num


def _under_10000(n: int) -> str:
    s = ""
    th, n = divmod(n, 1000)
    if th:
        s += {1: "せん", 3: "さんぜん", 8: "はっせん"}.get(th, _DIGIT[th] + "せん")
    hu, n = divmod(n, 100)
    if hu:
        s += {1: "ひゃく", 3: "さんびゃく", 6: "ろっぴゃく", 8: "はっぴゃく"}.get(hu, _DIGIT[hu] + "ひゃく")
    te, n = divmod(n, 10)
    if te:
        s += ("" if te == 1 else _DIGIT[te]) + "じゅう"
    return s + _DIGIT[n]


def number_reading(n: int) -> str:
    """Plain reading of a number: 21 -> にじゅういち, 300 -> さんびゃく, 12000 -> いちまんにせん."""
    if n == 0:
        return "ぜろ"
    out = ""
    for value, kana in ((10**12, "ちょう"), (10**8, "おく"), (10**4, "まん")):
        q, n = divmod(n, value)
        if q:
            out += _under_10000(q) + kana
    return out + (_under_10000(n) if n else "")


# --- counters ----------------------------------------------------------------------

_GEM = {"いち": "いっ", "ろく": "ろっ", "はち": "はっ", "じゅう": "じゅっ"}
_P = {"は": "ぱ", "ひ": "ぴ", "ふ": "ぷ", "へ": "ぺ", "ほ": "ぽ"}
_B = {"は": "ば", "ひ": "び", "ふ": "ぶ", "へ": "べ", "ほ": "ぼ"}
_VOICE = {"か": "が", "き": "ぎ", "く": "ぐ", "け": "げ", "こ": "ご", "さ": "ざ", "し": "じ",
          "す": "ず", "せ": "ぜ", "そ": "ぞ", "た": "だ", "ち": "ぢ", "つ": "づ", "て": "で", "と": "ど"}
_PLAIN_NUM = {1: "いち", 2: "に", 3: "さん", 4: "よん", 5: "ご", 6: "ろく", 7: "なな", 8: "はち", 9: "きゅう",
              10: "じゅう"}


def _make(base: str, kind: str, after_san: str | None = None, four: str = "よん", seven: str = "なな",
          nine: str = "きゅう", hyaku_gem: bool | None = None, after_n: str | None = None,
          four_p: bool = False) -> dict:
    """Build the readings 1-10 and 何 for a counter.

    kind: "plain" (no change), "k" (か行: 1/6/8/10 geminate), "s"/"t" (さ/た行: 1/8/10 geminate),
          "h" (は行: 1/6/8/10 geminate and become ぱ行).
    after_san: how the counter sounds after さん and なん ("voiced", "p" or None).
    after_n: how it sounds after せん/まん (h-row only: "b" or "p").
    """
    forms: dict = {}
    for d, num in _PLAIN_NUM.items():
        num = {4: four, 7: seven, 9: nine}.get(d, num)
        c = base
        gem_digits = {"k": (1, 6, 8, 10), "h": (1, 6, 8, 10), "s": (1, 8, 10), "t": (1, 8, 10)}.get(kind, ())
        if d in gem_digits:
            num = _GEM[num]
            if kind == "h":
                c = _P[c[0]] + c[1:]
        elif d == 3 and after_san:
            c = _voiced(c, after_san)
        elif d == 4 and four_p:  # よんぷん, よんぱく
            c = _P[c[0]] + c[1:]
        forms[d] = (num, c)
    forms[None] = ("なん", _voiced(base, after_san) if after_san else base)
    forms["hyaku_gem"] = kind in ("k", "h") if hyaku_gem is None else hyaku_gem
    forms["after_n"] = after_n
    forms["kind"] = kind
    forms["base"] = base
    return forms


def _voiced(c: str, how: str) -> str:
    if how == "p" and c[0] in _P:
        return _P[c[0]] + c[1:]
    if how == "voiced" and c[0] in _B:
        return _B[c[0]] + c[1:]
    if how == "voiced" and c[0] in _VOICE:
        return _VOICE[c[0]] + c[1:]
    return c


COUNTERS: dict[str, dict] = {
    # は行 counters
    "分": _make("ふん", "h", after_san="p", after_n="p", four_p=True),
    "本": _make("ほん", "h", after_san="voiced", after_n="b"),
    "匹": _make("ひき", "h", after_san="voiced", after_n="b"),
    "杯": _make("はい", "h", after_san="voiced", after_n="b"),
    "泊": _make("はく", "h", after_san="p", after_n="p", four_p=True),
    "発": _make("はつ", "h", after_san="p", after_n="p", four_p=True),
    "歩": _make("ほ", "h", after_san="p", after_n="p"),
    "票": _make("ひょう", "h", after_san="voiced", after_n="b"),
    "敗": _make("はい", "h", after_san="p", after_n="p"),
    # か行
    "個": _make("こ", "k"), "回": _make("かい", "k"), "課": _make("か", "k"), "曲": _make("きょく", "k"),
    "件": _make("けん", "k"), "缶": _make("かん", "k"), "巻": _make("かん", "k"), "校": _make("こう", "k"),
    "階": _make("かい", "k", after_san="voiced"), "軒": _make("けん", "k", after_san="voiced"),
    "か月": _make("かげつ", "k"), "ヶ月": _make("かげつ", "k"), "ヵ月": _make("かげつ", "k"),
    "カ月": _make("かげつ", "k"), "ケ月": _make("かげつ", "k"), "箇月": _make("かげつ", "k"),
    "箇所": _make("かしょ", "k"), "か所": _make("かしょ", "k"), "ヶ所": _make("かしょ", "k"),
    "カ所": _make("かしょ", "k"), "か国": _make("かこく", "k"), "ヶ国": _make("かこく", "k"),
    "カ国": _make("かこく", "k"),
    # さ行 / た行
    "歳": _make("さい", "s"), "才": _make("さい", "s"), "冊": _make("さつ", "s"),
    "足": _make("そく", "s", after_san="voiced"), "週": _make("しゅう", "s"), "周": _make("しゅう", "s"),
    "章": _make("しょう", "s"), "隻": _make("せき", "s"), "席": _make("せき", "s"), "社": _make("しゃ", "s"),
    "種類": _make("しゅるい", "s"), "勝": _make("しょう", "s"), "戦": _make("せん", "s"),
    "頭": _make("とう", "t"), "通": _make("つう", "t"), "点": _make("てん", "t"), "着": _make("ちゃく", "t"),
    "丁": _make("ちょう", "t"), "等": _make("とう", "t"), "棟": _make("とう", "t"),
    # no sound change (but 4/7/9 may be read よ/しち/く)
    "時": _make("じ", "plain", four="よ", seven="しち", nine="く"),
    "月": _make("がつ", "plain", four="し", seven="しち", nine="く"),
    "年": _make("ねん", "plain", four="よ"),
    "円": _make("えん", "plain", four="よ"),
    "枚": _make("まい", "plain"), "台": _make("だい", "plain"), "番": _make("ばん", "plain"),
    "度": _make("ど", "plain"), "秒": _make("びょう", "plain"), "号": _make("ごう", "plain"),
    "名": _make("めい", "plain"), "位": _make("い", "plain"), "代": _make("だい", "plain"),
    "倍": _make("ばい", "plain"), "部": _make("ぶ", "plain"), "話": _make("わ", "plain"),
    "列": _make("れつ", "plain"), "割": _make("わり", "plain"), "組": _make("くみ", "plain"),
    "人": _make("にん", "plain", four="よ"),
    "日": _make("にち", "plain"),
    "羽": _make("わ", "plain"),
    "晩": _make("ばん", "plain"),
}
COUNTERS["羽"][None] = ("なん", "ば")  # 何羽 なんば

# Readings that don't follow any rule: (number part, counter part), and whether they are
# "fused" (furigana should go over number and counter together).
_SPECIAL: dict[tuple[str, int], tuple[str, str]] = {
    ("人", 1): ("ひと", "り"), ("人", 2): ("ふた", "り"),
    ("日", 2): ("ふつ", "か"), ("日", 3): ("みっ", "か"), ("日", 4): ("よっ", "か"), ("日", 5): ("いつ", "か"),
    ("日", 6): ("むい", "か"), ("日", 7): ("なの", "か"), ("日", 8): ("よう", "か"), ("日", 9): ("ここの", "か"),
    ("日", 10): ("とお", "か"), ("日", 14): ("じゅうよっ", "か"), ("日", 20): ("はつ", "か"),
    ("日", 24): ("にじゅうよっ", "か"),
    ("歳", 20): ("はた", "ち"), ("才", 20): ("はた", "ち"),
    ("羽", 3): ("さん", "ば"), ("羽", 6): ("ろっ", "ぱ"), ("羽", 8): ("はっ", "ぱ"), ("羽", 10): ("じゅっ", "ぱ"),
    ("晩", 1): ("ひと", "ばん"), ("晩", 2): ("ふた", "ばん"),
}
_FUSED = {("人", 1), ("人", 2), ("歳", 20), ("才", 20), ("晩", 1), ("晩", 2)} | {
    ("日", n) for n in (2, 3, 4, 5, 6, 7, 8, 9, 10, 14, 20, 24)}

# Compound counters: base counter + kana suffix (時間 = 時 + かん, 回目 = 回 + め ...).
_COMPOUND = {
    "時間": ("時", "かん"), "週間": ("週", "かん"), "年間": ("年", "かん"), "日間": ("日", "かん"),
    "分間": ("分", "かん"), "秒間": ("秒", "かん"), "年生": ("年", "せい"), "年目": ("年", "め"),
    "回目": ("回", "め"), "番目": ("番", "め"), "人目": ("人", "め"), "日目": ("日", "め"),
    "度目": ("度", "め"), "個目": ("個", "め"), "杯目": ("杯", "め"), "本目": ("本", "め"),
    "人分": ("人", "ぶん"), "丁目": ("丁", "め"), "時半": ("時", "はん"),
}
# Day-of-month numbers that differ from durations: only 1日 (ついたち vs いちにち).
_DATE_SPECIAL = {1: ("つい", "たち")}

COUNTER_PATTERN = "|".join(sorted((re.escape(c) for c in list(COUNTERS) + list(_COMPOUND)), key=len, reverse=True))


def _tail_split(n: int) -> tuple[int, int, str]:
    """Split n into (head, tail value, tail class) where the counter attaches to the tail."""
    if n % 10:
        return n - n % 10, n % 10, "digit"
    if n % 100:
        return n - n % 100, n % 100, "tens"
    if n % 1000:
        return n - n % 1000, n % 1000, "hundreds"
    return 0, n, "big"


def counter_reading(n: int | None, counter: str, date: bool = False) -> tuple[str, str, bool]:
    """Reading of number ``n`` (None = 何) with ``counter``: (number part, counter part, fused).

    >>> counter_reading(1, "分")
    ('いっ', 'ぷん', False)
    >>> counter_reading(3, "本")
    ('さん', 'ぼん', False)
    >>> counter_reading(20, "日")
    ('はつ', 'か', True)
    """
    if counter in _COMPOUND:
        base, suffix = _COMPOUND[counter]
        num, cnt, fused = counter_reading(n, base, date=False)
        return num, cnt + suffix, fused
    spec = COUNTERS[counter]
    if n is None:
        num, cnt = spec[None]
        return num, cnt, False
    if counter == "日" and date and n in _DATE_SPECIAL:
        return (*_DATE_SPECIAL[n], True)
    if (counter, n) in _SPECIAL:
        return (*_SPECIAL[(counter, n)], (counter, n) in _FUSED)
    if 1 <= n <= 10:
        num, cnt = spec[n]
        return num, cnt, False
    if n == 0:
        return "ぜろ", spec["base"], False

    head, tail, cls = _tail_split(n)
    head_kana = number_reading(head) if head else ""
    if cls == "digit":
        if counter == "日":  # 11日 じゅういちにち, 17日 じゅうしちにち, 19日 じゅうくにち
            num = {7: "しち", 9: "く", 4: "よっ"}.get(tail, _PLAIN_NUM[tail])
            return head_kana + num, ("か" if tail == 4 else "にち"), tail == 4
        num, cnt = spec[tail]
        return head_kana + num, cnt, False
    if cls == "tens":
        tens = tail // 10
        num10, cnt = spec[10]
        return head_kana + ("" if tens == 1 else _PLAIN_NUM[tens]) + num10, cnt, False
    # Ends in hundreds / thousands / 万: e.g. 100本 ひゃっぽん, 300本 さんびゃっぽん, 1000本 せんぼん.
    num = number_reading(n)
    cnt = spec["base"]
    if cls == "hundreds" and num.endswith("く") and spec["hyaku_gem"]:
        num = num[:-1] + "っ"
        if spec["kind"] == "h":
            cnt = _P[cnt[0]] + cnt[1:]
    elif num.endswith("ん") and spec.get("after_n"):
        cnt = _voiced(cnt, "p" if spec["after_n"] == "p" else "voiced")
    return num, cnt, False
