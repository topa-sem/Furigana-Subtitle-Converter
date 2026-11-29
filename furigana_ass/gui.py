"""Tkinter front-end for the converter, with a live preview of the subtitle appearance."""

from __future__ import annotations

import json
import os
import queue
import subprocess
import sys
import threading
import tkinter as tk
from dataclasses import replace
from tkinter import colorchooser, filedialog, messagebox, ttk
from tkinter.scrolledtext import ScrolledText

from . import __version__
from .layout import RenderOptions

RESOLUTIONS = ["1920x1080", "1280x720", "3840x2160", "1440x1080", "1280x960", "640x480"]
BACKGROUNDS = ["Dark", "Light", "Picture…"]
SAMPLE_TEXT = "今日は一人で東京へ行った。\n日本語を勉強しています。"
EN_SAMPLE_TEXT = "I went to Tokyo by myself today."
SAME_FONT = "(same as Japanese)"
_DEFAULTS = RenderOptions()
_SRT_TYPES = [("SubRip subtitles", "*.srt *.SRT"), ("All files", "*")]


def _settings_path() -> str:
    if sys.platform == "win32" and os.environ.get("LOCALAPPDATA"):
        base = os.environ["LOCALAPPDATA"]
    else:
        base = os.environ.get("XDG_CONFIG_HOME") or os.path.expanduser("~/.config")
    return os.path.join(base, "furigana-ass", "settings.json")


class App:
    def __init__(self, root: tk.Tk, initial_files: list[str] | None = None) -> None:
        self.root = root
        root.title(f"Furigana Subtitle Converter {__version__}")
        self.queue: queue.Queue = queue.Queue()
        self.worker: threading.Thread | None = None
        self.last_output_dir: str | None = None
        self.files: list[str] = []  # full paths, parallel to the listbox rows

        from .reading import available_engines

        self.engines = ["auto"] + available_engines()
        self.fonts_ready = False
        self._fz_cache: dict = {}
        self._fz_loading: set = set()
        self._bg_cache: tuple | None = None
        self._preview_job: str | None = None
        self._photo = None

        s = self._load_settings()
        self.v_out_mode = tk.StringVar(value=s.get("out_mode", "same"))
        self.v_out_dir = tk.StringVar(value=s.get("out_dir", ""))
        self.v_font = tk.StringVar(value=s.get("font", ""))
        self.v_bold = tk.BooleanVar(value=s.get("bold", _DEFAULTS.bold))
        self.v_size = tk.StringVar(value=str(s.get("size", int(_DEFAULTS.font_size))))
        self.v_ratio = tk.StringVar(value=str(s.get("ratio", int(_DEFAULTS.ruby_ratio * 100))))
        self.v_res = tk.StringVar(value=s.get("res", "1920x1080"))
        self.v_outline = tk.StringVar(value=str(s.get("outline", _DEFAULTS.outline)))
        self.v_shadow = tk.StringVar(value=str(s.get("shadow", _DEFAULTS.shadow)))
        self.v_color = tk.StringVar(value=s.get("color", _DEFAULTS.primary_color))
        self.v_ruby_color = tk.StringVar(value=s.get("ruby_color", _DEFAULTS.primary_color))
        self.v_outline_color = tk.StringVar(value=s.get("outline_color", _DEFAULTS.outline_color))
        engine = s.get("engine", "auto")
        self.v_engine = tk.StringVar(value=engine if engine in self.engines else "auto")
        self.v_katakana = tk.BooleanVar(value=s.get("katakana", False))
        self.v_dict = tk.StringVar(value=s.get("user_dict", ""))
        self.v_view = tk.StringVar(value=s.get("preview_view", "closeup"))
        self.v_bg = tk.StringVar(value=s.get("preview_bg", "Dark"))
        self.bg_image = s.get("preview_bg_image", "")
        self._last_bg = self.v_bg.get()
        # English (second) subtitles at the top
        self.v_en_on = tk.BooleanVar(value=s.get("en_on", False))
        self.v_en_mode = tk.StringVar(value=s.get("en_mode", "auto"))  # "auto" or "path"
        self.v_en_path = tk.StringVar(value=s.get("en_path", ""))
        self.v_en_font = tk.StringVar(value=s.get("en_font", "") or SAME_FONT)
        self.v_en_size = tk.StringVar(value=str(s.get("en_size", int(_DEFAULTS.second_size))))
        self.v_en_color = tk.StringVar(value=s.get("en_color", _DEFAULTS.second_color))
        self.v_en_sample = tk.StringVar(value=s.get("en_sample", EN_SAMPLE_TEXT))
        self.pairs: dict[str, str | None] = {}
        self._pair_job: str | None = None

        self._build(s.get("sample", SAMPLE_TEXT))
        # Size the window to its contents: widget fonts (and so sizes) differ between platforms.
        root.update_idletasks()
        screen_w, screen_h = root.winfo_screenwidth(), root.winfo_screenheight()
        req_w, req_h = root.winfo_reqwidth(), root.winfo_reqheight()
        width = min(max(1180, req_w + 220), screen_w - 40)
        height = min(max(680, req_h), screen_h - 80)
        root.geometry(f"{width}x{height}")
        root.minsize(min(req_w, width), min(req_h, height))
        # Files or folders dropped on the Desktop shortcut / opened from the Linux menu.
        root.after(200, lambda: [self._add_path(f) for f in initial_files or []])
        for var in (self.v_font, self.v_bold, self.v_size, self.v_ratio, self.v_res, self.v_outline,
                    self.v_shadow, self.v_color, self.v_ruby_color, self.v_outline_color, self.v_engine,
                    self.v_katakana, self.v_dict, self.v_view, self.v_en_on, self.v_en_font, self.v_en_size,
                    self.v_en_color, self.v_en_sample):
            var.trace_add("write", lambda *_a: self._schedule_preview())
        for var in (self.v_en_on, self.v_en_mode, self.v_en_path):
            var.trace_add("write", lambda *_a: self._schedule_pairing())
        self.v_bg.trace_add("write", lambda *_a: self._on_background())

        threading.Thread(target=self._load_fonts, daemon=True).start()
        root.after(100, self._poll)
        root.protocol("WM_DELETE_WINDOW", self._on_close)

    # --- layout ------------------------------------------------------------------
    def _build(self, sample: str) -> None:
        pad = {"padx": 6, "pady": 4}
        main = ttk.Frame(self.root, padding=6)
        main.pack(fill="both", expand=True)
        main.columnconfigure(1, weight=1)
        main.rowconfigure(0, weight=1)
        left = ttk.Frame(main)
        left.grid(row=0, column=0, sticky="nsew")
        left.rowconfigure(0, weight=1)
        left.columnconfigure(0, weight=1)
        right = ttk.Frame(main)
        right.grid(row=0, column=1, sticky="nsew")
        right.columnconfigure(0, weight=1)
        right.rowconfigure(0, weight=3)
        right.rowconfigure(1, weight=1)

        # Files
        files = self.files_frame = ttk.LabelFrame(left, text="Subtitle files (.srt)")
        files.grid(row=0, column=0, sticky="nsew", **pad)
        files.columnconfigure(0, weight=1)
        files.rowconfigure(0, weight=1)
        self.listbox = tk.Listbox(files, selectmode="extended", height=4, width=50)
        self.listbox.grid(row=0, column=0, sticky="nsew", padx=(6, 0), pady=(6, 2))
        sb = ttk.Scrollbar(files, orient="vertical", command=self.listbox.yview)
        sb.grid(row=0, column=1, sticky="ns", padx=(0, 6), pady=(6, 2))
        self.listbox.configure(yscrollcommand=sb.set)
        btns = ttk.Frame(files)
        btns.grid(row=1, column=0, columnspan=2, sticky="w", padx=4, pady=(2, 6))
        ttk.Button(btns, text="Add files…", command=self._browse_files).pack(side="left", padx=2)
        ttk.Button(btns, text="Add folder…", command=self._browse_folder).pack(side="left", padx=2)
        ttk.Button(btns, text="Remove", command=self._remove_selected).pack(side="left", padx=2)
        ttk.Button(btns, text="Clear", command=self._clear).pack(side="left", padx=2)

        # Output
        out = ttk.LabelFrame(left, text="Output")
        out.grid(row=1, column=0, sticky="ew", **pad)
        out.columnconfigure(1, weight=1)
        ttk.Radiobutton(out, text="Next to each .srt file", value="same", variable=self.v_out_mode).grid(
            row=0, column=0, columnspan=3, sticky="w", padx=6, pady=(4, 0))
        ttk.Radiobutton(out, text="Folder:", value="dir", variable=self.v_out_mode).grid(
            row=1, column=0, sticky="w", padx=6, pady=4)
        ttk.Entry(out, textvariable=self.v_out_dir).grid(row=1, column=1, sticky="ew", pady=4)
        ttk.Button(out, text="Browse…", command=self._browse_out).grid(row=1, column=2, padx=6, pady=4)

        # Settings tabs: Appearance | English (top) | Readings
        tabs = self.tabs = ttk.Notebook(left)
        tabs.grid(row=2, column=0, sticky="ew", **pad)
        look = ttk.Frame(tabs, padding=(2, 4))
        en = ttk.Frame(tabs, padding=(2, 4))
        rd = ttk.Frame(tabs, padding=(2, 4))
        tabs.add(look, text="Appearance")
        tabs.add(en, text="English (top)")
        tabs.add(rd, text="Readings")
        look.columnconfigure(1, weight=1)
        look.columnconfigure(3, weight=1)
        ttk.Label(look, text="Font").grid(row=0, column=0, sticky="w", padx=6, pady=4)
        self.font_box = ttk.Combobox(look, textvariable=self.v_font, values=[])
        self.font_box.grid(row=0, column=1, columnspan=2, sticky="ew", pady=4)
        ttk.Checkbutton(look, text="Bold", variable=self.v_bold).grid(row=0, column=3, sticky="w", padx=6)

        def spin(row, col, label, var, lo, hi, step):
            ttk.Label(look, text=label).grid(row=row, column=col, sticky="w", padx=6, pady=4)
            ttk.Spinbox(look, from_=lo, to=hi, increment=step, textvariable=var, width=7).grid(
                row=row, column=col + 1, sticky="w", pady=4)

        spin(1, 0, "Text size", self.v_size, 16, 240, 2)
        spin(1, 2, "Furigana %", self.v_ratio, 25, 90, 5)
        spin(2, 0, "Outline", self.v_outline, 0, 12, 0.5)
        spin(2, 2, "Shadow", self.v_shadow, 0, 12, 0.5)
        ttk.Label(look, text="Resolution").grid(row=3, column=0, sticky="w", padx=6, pady=4)
        ttk.Combobox(look, textvariable=self.v_res, values=RESOLUTIONS, width=11).grid(
            row=3, column=1, sticky="w", pady=4)
        colours = ttk.Frame(look)
        colours.grid(row=4, column=0, columnspan=4, sticky="w", padx=4, pady=(2, 4))
        self.colour_buttons = []
        for text, var in (("Text colour", self.v_color), ("Furigana colour", self.v_ruby_color),
                          ("Outline colour", self.v_outline_color)):
            b = tk.Button(colours, text=text, width=13, relief="groove")
            b.configure(command=lambda v=var, btn=b: self._pick(v, btn))
            b.pack(side="left", padx=2)
            self._paint(b, var.get())
            var.trace_add("write", lambda *_a, btn=b, v=var: self._paint(btn, v.get()))
            self.colour_buttons.append((b, var))
        ttk.Label(look, text="Sizes are pixels at 1080p and scale with the resolution, which only needs to "
                             "match the video's aspect ratio.", foreground="#666", wraplength=430).grid(
            row=5, column=0, columnspan=4, sticky="w", padx=6, pady=(0, 4))

        # English (second subtitle at the top of the screen)
        en.columnconfigure(1, weight=1)
        ttk.Checkbutton(en, text="Add English subtitles at the top of the screen", variable=self.v_en_on).grid(
            row=0, column=0, columnspan=4, sticky="w", padx=6, pady=(2, 4))
        ttk.Radiobutton(en, text="Find automatically next to each Japanese file", value="auto",
                        variable=self.v_en_mode).grid(row=1, column=0, columnspan=4, sticky="w", padx=6)
        ttk.Radiobutton(en, text="From:", value="path", variable=self.v_en_mode).grid(
            row=2, column=0, sticky="w", padx=6, pady=4)
        ttk.Entry(en, textvariable=self.v_en_path).grid(row=2, column=1, sticky="ew", pady=4)
        ttk.Button(en, text="File…", width=6, command=self._browse_en_file).grid(row=2, column=2, padx=(4, 0))
        ttk.Button(en, text="Folder…", width=8, command=self._browse_en_folder).grid(row=2, column=3, padx=(2, 6))
        style_row = ttk.Frame(en)
        style_row.grid(row=3, column=0, columnspan=4, sticky="ew", padx=6, pady=4)
        style_row.columnconfigure(1, weight=1)
        ttk.Label(style_row, text="Font").grid(row=0, column=0, sticky="w")
        self.en_font_box = ttk.Combobox(style_row, textvariable=self.v_en_font, values=[SAME_FONT])
        self.en_font_box.grid(row=0, column=1, sticky="ew", padx=(6, 8))
        ttk.Label(style_row, text="Size").grid(row=0, column=2)
        ttk.Spinbox(style_row, from_=16, to=200, increment=2, textvariable=self.v_en_size, width=5).grid(
            row=0, column=3, padx=(4, 8))
        en_btn = tk.Button(style_row, text="Colour", width=8, relief="groove")
        en_btn.configure(command=lambda: self._pick(self.v_en_color, en_btn))
        en_btn.grid(row=0, column=4)
        self._paint(en_btn, self.v_en_color.get())
        self.v_en_color.trace_add("write", lambda *_a: self._paint(en_btn, self.v_en_color.get()))
        ttk.Label(en, text="Files are matched by name (ep01.ja.srt ↔ ep01.en.srt) or episode number; "
                           "the file list shows each match. Any language works.",
                  foreground="#666", wraplength=430).grid(row=4, column=0, columnspan=4, sticky="w", padx=6)

        # Readings
        rd.columnconfigure(1, weight=1)
        ttk.Label(rd, text="Engine").grid(row=0, column=0, sticky="w", padx=6, pady=4)
        eng = ttk.Frame(rd)
        eng.grid(row=0, column=1, columnspan=2, sticky="w")
        ttk.Combobox(eng, textvariable=self.v_engine, values=self.engines, width=10, state="readonly").pack(
            side="left", pady=4)
        ttk.Checkbutton(eng, text="Katakana furigana", variable=self.v_katakana).pack(side="left", padx=12)
        ttk.Label(rd, text="User dictionary").grid(row=1, column=0, sticky="w", padx=6, pady=4)
        ttk.Entry(rd, textvariable=self.v_dict).grid(row=1, column=1, sticky="ew", pady=4)
        ttk.Button(rd, text="Browse…", command=self._browse_dict).grid(row=1, column=2, padx=6, pady=4)

        # Preview
        pv = ttk.LabelFrame(right, text="Preview")
        pv.grid(row=0, column=0, sticky="nsew", **pad)
        pv.columnconfigure(0, weight=1)
        pv.rowconfigure(0, weight=1)
        self.canvas = tk.Canvas(pv, background="#1e1e1e", highlightthickness=0, height=240)
        self.canvas.grid(row=0, column=0, sticky="nsew", padx=6, pady=(6, 2))
        self.canvas.bind("<Configure>", lambda _e: self._schedule_preview())
        self.preview_status = ttk.Label(pv, text="", foreground="#666")
        self.preview_status.grid(row=1, column=0, sticky="w", padx=6)
        bar = ttk.Frame(pv)
        bar.grid(row=2, column=0, sticky="ew", padx=6, pady=(2, 0))
        ttk.Label(bar, text="View").pack(side="left", padx=(0, 4))
        ttk.Radiobutton(bar, text="Close-up", value="closeup", variable=self.v_view).pack(side="left", padx=4)
        ttk.Radiobutton(bar, text="Whole screen", value="screen", variable=self.v_view).pack(side="left", padx=4)
        ttk.Combobox(bar, textvariable=self.v_bg, values=BACKGROUNDS, width=10, state="readonly").pack(
            side="right")
        ttk.Label(bar, text="Background").pack(side="right", padx=4)
        smp = ttk.Frame(pv)
        smp.grid(row=3, column=0, sticky="ew", padx=6, pady=(4, 6))
        smp.columnconfigure(1, weight=1)
        ttk.Label(smp, text="Sample text").grid(row=0, column=0, sticky="nw", padx=(0, 6))
        self.sample = tk.Text(smp, height=2, width=30, wrap="none", undo=True)
        self.sample.grid(row=0, column=1, sticky="ew")
        self.sample.insert("1.0", sample)
        self.sample.bind("<<Modified>>", self._on_sample_modified)
        ttk.Label(smp, text="English sample").grid(row=1, column=0, sticky="w", padx=(0, 6), pady=(4, 0))
        ttk.Entry(smp, textvariable=self.v_en_sample).grid(row=1, column=1, sticky="ew", pady=(4, 0))

        self.log = ScrolledText(right, height=6, state="disabled", font="TkFixedFont")
        self.log.grid(row=1, column=0, sticky="nsew", **pad)

        # Run bar
        run = ttk.Frame(main)
        run.grid(row=1, column=0, columnspan=2, sticky="ew", **pad)
        run.columnconfigure(0, weight=1)
        self.progress = ttk.Progressbar(run, mode="determinate")
        self.progress.grid(row=0, column=0, sticky="ew")
        self.open_btn = ttk.Button(run, text="Open output folder", command=self._open_output, state="disabled")
        self.open_btn.grid(row=0, column=1, padx=(8, 0))
        self.convert_btn = ttk.Button(run, text="Convert", command=self._start)
        self.convert_btn.grid(row=0, column=2, padx=(8, 0))

    # --- helpers -----------------------------------------------------------------
    def _paint(self, btn: tk.Button, color: str) -> None:
        try:
            r, g, b = (int(color.lstrip("#")[i:i + 2], 16) for i in (0, 2, 4))
            fg = "#000000" if (r * 299 + g * 587 + b * 114) / 1000 > 128 else "#FFFFFF"
            btn.configure(bg=color, fg=fg, activebackground=color, activeforeground=fg)
        except (ValueError, tk.TclError):
            pass

    def _pick(self, var: tk.StringVar, btn: tk.Button) -> None:
        _rgb, hexcolor = colorchooser.askcolor(color=var.get(), parent=self.root)
        if hexcolor:
            var.set(hexcolor.upper())

    def _write(self, text: str) -> None:
        self.log.configure(state="normal")
        self.log.insert("end", text + "\n")
        self.log.see("end")
        self.log.configure(state="disabled")

    def _row_text(self, path: str) -> str:
        """List row: end of the path (folder + file name), plus the English match when enabled."""
        parent = os.path.basename(os.path.dirname(path))
        text = os.path.join("…", parent, os.path.basename(path)) if parent else path
        if self.v_en_on.get():
            partner = self.pairs.get(path)
            text += f"   ＋ EN: {os.path.basename(partner)}" if partner else "   ＋ EN: (none found)"
        return text

    def _refresh_rows(self) -> None:
        selected = self.listbox.curselection()
        self.listbox.delete(0, "end")
        for path in self.files:
            self.listbox.insert("end", self._row_text(path))
        for i in selected:
            self.listbox.selection_set(i)
        self._update_count()

    def _add_file(self, path: str) -> None:
        path = os.path.normpath(os.path.abspath(path))
        if path not in self.files:
            self.files.append(path)
            self.listbox.insert("end", self._row_text(path))
        self._update_count()
        self._schedule_pairing()

    def _add_path(self, path: str) -> None:
        if os.path.isdir(path):
            self._add_folder(path)
        elif os.path.isfile(path):
            self._add_file(path)

    def _add_folder(self, folder: str) -> None:
        """Add every Japanese .srt in ``folder``; offer to include sub-folders (e.g. one per season) too."""
        from .converter import find_srt_files
        from .pairing import is_japanese_subtitle

        top = find_srt_files(folder)
        deeper = [f for f in find_srt_files(folder, recursive=True) if f not in set(top)]
        if deeper:
            subdirs = len({os.path.dirname(f) for f in deeper})
            if messagebox.askyesno(
                "Include sub-folders?",
                f"{os.path.basename(folder) or folder} has {len(top)} .srt file(s), and its sub-folders "
                f"({subdirs}) have {len(deeper)} more.\n\nAdd the ones in sub-folders too?",
                parent=self.root,
            ):
                top = find_srt_files(folder, recursive=True)
        japanese = [f for f in top if is_japanese_subtitle(f)]
        skipped = len(top) - len(japanese)
        if not japanese:
            what = "Japanese .srt files" if top else ".srt files"
            messagebox.showinfo("No subtitles", f"No {what} found in\n{folder}", parent=self.root)
        for f in japanese:
            self._add_file(f)
        if japanese:
            self._write(f"Added {len(japanese)} file(s) from {folder}"
                        + (f"; skipped {skipped} non-Japanese .srt (usable on the English tab)" if skipped else ""))

    def _update_count(self) -> None:
        n = self.listbox.size()
        self.files_frame.configure(text="Subtitle files (.srt)" + (f" — {n}" if n else ""))

    def _english_source(self) -> str | None:
        if not self.v_en_on.get():
            return None
        if self.v_en_mode.get() == "auto":
            return "auto"
        return self.v_en_path.get().strip() or None

    def _schedule_pairing(self) -> None:
        if self._pair_job:
            self.root.after_cancel(self._pair_job)
        self._pair_job = self.root.after(250, self._update_pairing)

    def _update_pairing(self) -> None:
        self._pair_job = None
        from .pairing import pair_subtitles

        source = self._english_source()
        self.pairs = pair_subtitles(self.files, source) if source and self.files else {}
        self._refresh_rows()

    def _browse_en_file(self) -> None:
        f = filedialog.askopenfilename(parent=self.root, title="English subtitle", filetypes=_SRT_TYPES)
        if f:
            self.v_en_path.set(os.path.normpath(f))
            self.v_en_mode.set("path")
            self.v_en_on.set(True)

    def _browse_en_folder(self) -> None:
        d = filedialog.askdirectory(parent=self.root, title="Folder with the English subtitles")
        if d:
            self.v_en_path.set(os.path.normpath(d))
            self.v_en_mode.set("path")
            self.v_en_on.set(True)

    def _browse_files(self) -> None:
        for f in filedialog.askopenfilenames(parent=self.root, title="Choose subtitle files", filetypes=_SRT_TYPES):
            self._add_file(f)

    def _browse_folder(self) -> None:
        d = filedialog.askdirectory(parent=self.root, title="Convert all .srt files in a folder")
        if d:
            self._add_folder(d)

    def _remove_selected(self) -> None:
        for i in reversed(self.listbox.curselection()):
            self.listbox.delete(i)
            self.pairs.pop(self.files.pop(i), None)
        self._update_count()

    def _clear(self) -> None:
        self.listbox.delete(0, "end")
        self.files.clear()
        self.pairs.clear()
        self._update_count()

    def _browse_out(self) -> None:
        d = filedialog.askdirectory(parent=self.root, title="Output folder")
        if d:
            self.v_out_dir.set(d)
            self.v_out_mode.set("dir")

    def _browse_dict(self) -> None:
        f = filedialog.askopenfilename(parent=self.root, title="User dictionary (word<TAB>reading)",
                                       filetypes=[("Text / TSV", "*.tsv *.txt *.csv *.TSV *.TXT"), ("All files", "*")])
        if f:
            self.v_dict.set(f)

    def _open_output(self) -> None:
        if not self.last_output_dir:
            return
        if sys.platform == "win32":
            os.startfile(self.last_output_dir)  # noqa: S606 - opening a folder the user produced
        else:
            subprocess.Popen(["open" if sys.platform == "darwin" else "xdg-open", self.last_output_dir])

    def _load_fonts(self) -> None:
        try:
            from .fonts import all_families, default_font_name, japanese_families

            self.queue.put(("fonts", (japanese_families(), default_font_name(), all_families())))
        except Exception as exc:  # font scanning is best-effort
            self.queue.put(("log", f"Could not list fonts: {exc}"))
            self.queue.put(("fonts", ([], "", [])))

    # --- preview -----------------------------------------------------------------
    def _on_sample_modified(self, _event=None) -> None:
        if self.sample.edit_modified():
            self.sample.edit_modified(False)
            self._schedule_preview()

    def _on_background(self) -> None:
        if self.v_bg.get() == "Picture…":
            f = filedialog.askopenfilename(
                parent=self.root, title="Background picture (e.g. a screenshot of your video)",
                filetypes=[("Pictures", "*.png *.jpg *.jpeg *.bmp *.webp *.PNG *.JPG *.JPEG"), ("All files", "*")])
            if f:
                self.bg_image = f
            elif not self.bg_image:
                self.v_bg.set(self._last_bg)
                return
        self._last_bg = self.v_bg.get()
        self._schedule_preview()

    def _schedule_preview(self) -> None:
        if self._preview_job:
            self.root.after_cancel(self._preview_job)
        self._preview_job = self.root.after(120, self._update_preview)

    def _preview_message(self, text: str) -> None:
        self.canvas.delete("all")
        w, h = max(self.canvas.winfo_width(), 50), max(self.canvas.winfo_height(), 50)
        self.canvas.create_text(w / 2, h / 2, text=text, fill="#bbbbbb", width=w - 40, justify="center")
        self.preview_status.configure(text="")

    def _furiganizer(self):
        """Furiganizer for the current reading settings; built in the background on first use."""
        path = self.v_dict.get().strip()
        try:
            mtime = os.path.getmtime(path) if path else 0
        except OSError:
            mtime = -1
        key = (self.v_engine.get(), self.v_katakana.get(), path, mtime)
        if key in self._fz_cache:
            return self._fz_cache[key]
        if key not in self._fz_loading:
            self._fz_loading.add(key)

            def build():
                try:
                    from .reading import Furiganizer, load_user_dict

                    user = load_user_dict(path) if path and mtime >= 0 else None
                    self.queue.put(("fz", (key, Furiganizer(key[0], user, True, key[1]))))
                except Exception as exc:
                    self.queue.put(("fz", (key, exc)))

            threading.Thread(target=build, daemon=True).start()
        return None

    def _update_preview(self) -> None:
        self._preview_job = None
        try:
            from PIL import ImageTk

            from . import render
        except ImportError:
            self._preview_message("Preview needs Pillow:  pip install pillow")
            return
        if not self.fonts_ready:
            self._preview_message("Loading fonts…")
            return
        try:
            opts = self._options()
        except ValueError:
            self._preview_message("Check the size, furigana %, outline, shadow and resolution fields.")
            return
        from .fonts import default_font_name, metrics_for
        from .layout import Layouter
        from .reading import Segment
        from .srt import _ASS_UNSAFE

        if not opts.font_name:
            opts = replace(opts, font_name=default_font_name())
        metrics = metrics_for(opts.font_name, opts.bold)
        if metrics.approximate:
            self._preview_message(f"Font “{opts.font_name}” is not installed.\nChoose one from the Font list.")
            return
        lines = [ln.strip().translate(_ASS_UNSAFE) for ln in self.sample.get("1.0", "end").split("\n")]
        lines = [ln for ln in lines if ln] or ["今日は一人で東京へ行った。"]
        fz = self._furiganizer()
        if isinstance(fz, Exception):
            segs, note = [[Segment(ln)] for ln in lines], f"Readings unavailable: {fz}"
        elif fz is None:
            segs, note = [[Segment(ln)] for ln in lines], "Loading dictionary…"
        else:
            segs, note = [fz.annotate(ln) for ln in lines], ""
        en_metrics = metrics
        if opts.second_font and opts.second_font.lower() != opts.font_name.lower():
            en_metrics = metrics_for(opts.second_font, opts.bold)
            if en_metrics.approximate:
                note = note or f"English font “{opts.second_font}” is not installed; showing the Japanese font."
                en_metrics = metrics
        layouter = Layouter(opts, metrics, metrics, en_metrics)
        layout = layouter.layout_cue(segs, 2)
        groups = [layout.placements]  # each group gets its own close-up crop
        en_text = self.v_en_sample.get().strip().translate(_ASS_UNSAFE)
        if self.v_en_on.get() and en_text:
            groups.insert(0, layouter.layout_second([en_text]).placements)
        background = self._background(opts.play_res_x, opts.play_res_y, render)

        from PIL import Image

        cw, ch = max(self.canvas.winfo_width(), 50), max(self.canvas.winfo_height(), 50)
        if self.v_view.get() == "screen":
            image = render.render_frame(opts, metrics, [p for g in groups for p in g], background, en_metrics)
            zoom = min(cw / image.width, ch / image.height)
        else:
            crops = []
            for group in groups:
                l, t, r, b = render.text_bbox(opts, metrics, group, en_metrics)
                margin = opts.font_size * 0.4
                l, t = max(0, int(l - margin)), max(0, int(t - margin))
                r, b = min(opts.play_res_x, int(r + margin)), min(opts.play_res_y, int(b + margin))
                shifted = [replace(p, x=p.x - l, y=p.y - t) for p in group]
                crop_opts = replace(opts, play_res_x=r - l, play_res_y=b - t)
                crops.append(render.render_frame(crop_opts, metrics, shifted, background.crop((l, t, r, b)),
                                                 en_metrics))
            if len(crops) == 1:
                image = crops[0]
            else:  # English close-up above the Japanese one, with a thin divider
                image = Image.new("RGB", (max(c.width for c in crops), sum(c.height for c in crops) + 6), "#1e1e1e")
                y = 0
                for c in crops:
                    image.paste(c, ((image.width - c.width) // 2, y))
                    y += c.height + 6
            zoom = min(cw / image.width, ch / image.height, 1.0)
        if zoom != 1.0:
            image = image.resize((max(1, round(image.width * zoom)), max(1, round(image.height * zoom))),
                                 Image.LANCZOS)
        self._photo = ImageTk.PhotoImage(image)
        self.canvas.delete("all")
        self.canvas.create_image(cw / 2, ch / 2, image=self._photo)
        weight = " Bold" if opts.bold else ""
        self.preview_status.configure(
            text=note or f"{opts.font_name}{weight} · shown at {zoom:.0%} of {opts.play_res_x}×{opts.play_res_y}")

    def _background(self, w: int, h: int, render):
        mode = {"Dark": "dark", "Light": "light"}.get(self.v_bg.get(), "image")
        key = (mode, self.bg_image if mode == "image" else "", w, h)
        if self._bg_cache and self._bg_cache[0] == key:
            return self._bg_cache[1]
        try:
            bg = render.make_background(w, h, mode, self.bg_image)
        except OSError:
            bg = render.make_background(w, h, "dark")
        self._bg_cache = (key, bg)
        return bg

    # --- settings ----------------------------------------------------------------
    def _settings(self) -> dict:
        return {
            "out_mode": self.v_out_mode.get(), "out_dir": self.v_out_dir.get(), "font": self.v_font.get(),
            "bold": self.v_bold.get(), "size": self.v_size.get(), "ratio": self.v_ratio.get(),
            "res": self.v_res.get(), "outline": self.v_outline.get(), "shadow": self.v_shadow.get(),
            "color": self.v_color.get(), "ruby_color": self.v_ruby_color.get(),
            "outline_color": self.v_outline_color.get(), "engine": self.v_engine.get(),
            "katakana": self.v_katakana.get(), "user_dict": self.v_dict.get(),
            "preview_view": self.v_view.get(), "preview_bg": self.v_bg.get(), "preview_bg_image": self.bg_image,
            "sample": self.sample.get("1.0", "end").rstrip("\n"),
            "en_on": self.v_en_on.get(), "en_mode": self.v_en_mode.get(), "en_path": self.v_en_path.get(),
            "en_font": self._en_font(), "en_size": self.v_en_size.get(), "en_color": self.v_en_color.get(),
            "en_sample": self.v_en_sample.get(),
        }

    def _en_font(self) -> str:
        name = self.v_en_font.get().strip()
        return "" if name == SAME_FONT else name

    def _load_settings(self) -> dict:
        try:
            with open(_settings_path(), encoding="utf-8") as fh:
                return json.load(fh)
        except (OSError, ValueError):
            return {}

    def _save_settings(self) -> None:
        try:
            os.makedirs(os.path.dirname(_settings_path()), exist_ok=True)
            with open(_settings_path(), "w", encoding="utf-8") as fh:
                json.dump(self._settings(), fh, ensure_ascii=False, indent=1)
        except OSError:
            pass

    def _on_close(self) -> None:
        self._save_settings()
        self.root.destroy()

    # --- conversion --------------------------------------------------------------
    def _options(self) -> RenderOptions:
        w, h = (int(x) for x in self.v_res.get().lower().replace("×", "x").split("x"))
        if w < 16 or h < 16:
            raise ValueError("resolution too small")
        return RenderOptions(
            font_name=self.v_font.get().strip(), bold=self.v_bold.get(),
            font_size=float(self.v_size.get()), ruby_ratio=float(self.v_ratio.get()) / 100,
            outline=float(self.v_outline.get()), shadow=float(self.v_shadow.get()),
            primary_color=self.v_color.get(), ruby_color=self.v_ruby_color.get(),
            outline_color=self.v_outline_color.get(),
            second_font=self._en_font(), second_size=float(self.v_en_size.get()),
            second_color=self.v_en_color.get(),
        ).at_resolution(w, h)

    def _start(self) -> None:
        if self.worker and self.worker.is_alive():
            return
        files = list(self.files)
        if not files:
            messagebox.showinfo("Nothing to convert", "Add one or more .srt files first.", parent=self.root)
            return
        try:
            opts = self._options()
        except ValueError:
            messagebox.showerror("Invalid setting", "Check the size, furigana %, outline, shadow and resolution "
                                                    "fields.", parent=self.root)
            return
        out_dir = self.v_out_dir.get().strip() if self.v_out_mode.get() == "dir" else None
        if self.v_out_mode.get() == "dir" and not out_dir:
            messagebox.showerror("Output folder", "Choose an output folder.", parent=self.root)
            return
        english = self._english_source()
        if self.v_en_on.get() and not english:
            messagebox.showerror("English subtitles", "Choose the English subtitle file or folder on the "
                                                      "English tab, or select “Find automatically”.", parent=self.root)
            return
        if english not in (None, "auto") and not os.path.exists(english):
            messagebox.showerror("English subtitles", f"Not found:\n{english}", parent=self.root)
            return
        self._save_settings()
        self.convert_btn.configure(state="disabled")
        self.progress.configure(maximum=len(files), value=0)
        args = (files, opts, out_dir, self.v_engine.get(), self.v_katakana.get(), self.v_dict.get().strip(), english)
        self.worker = threading.Thread(target=self._work, args=args, daemon=True)
        self.worker.start()

    def _work(self, files, opts, out_dir, engine, katakana, user_dict_path, english=None) -> None:
        q = self.queue
        try:
            from .converter import Converter, output_paths
            from .reading import Furiganizer, load_user_dict

            q.put(("log", "Loading Japanese dictionary…"))
            user_dict = load_user_dict(user_dict_path) if user_dict_path else None
            converter = Converter(opts, Furiganizer(engine, user_dict, True, katakana))
            q.put(("log", f"Readings: {converter.furiganizer.engine_name}; font: {converter.opts.font_name}"))
            for w in converter.warnings:
                q.put(("log", "Warning: " + w))
            pairs: dict = {}
            if english:
                from .pairing import pair_subtitles

                pairs = pair_subtitles(files, english)
                q.put(("log", f"English subtitles found for {sum(1 for v in pairs.values() if v)} "
                              f"of {len(files)} file(s)"))
            failed = 0
            outputs = output_paths(files, out_dir)
            for n, (path, out) in enumerate(zip(files, outputs), 1):
                try:
                    res = converter.convert_file(path, out, pairs.get(path))
                    note = "  ⚠ no subtitles found in this file" if res.cues == 0 else ""
                    if res.second_path:
                        note += f"  + EN: {os.path.basename(res.second_path)}"
                    elif english:
                        note += "  (no English found)"
                    q.put(("log", f"✔ [{n}/{len(files)}] {os.path.basename(path)} → {res.output_path}  "
                                  f"({res.cues} subtitles, {res.furigana} furigana){note}"))
                    q.put(("outdir", out_dir or os.path.dirname(os.path.abspath(res.output_path))))
                except Exception as exc:
                    failed += 1
                    q.put(("log", f"✘ [{n}/{len(files)}] {os.path.basename(path)}: {exc}"))
                q.put(("progress", n))
            q.put(("log", f"Converted {len(files) - failed} of {len(files)} file(s)"
                          + (f"; {failed} failed (see ✘ above)." if failed else ".")))
        except Exception as exc:
            q.put(("log", f"Error: {exc}"))
        finally:
            q.put(("done", None))

    def _poll(self) -> None:
        try:
            while True:
                kind, payload = self.queue.get_nowait()
                if kind == "log":
                    self._write(payload)
                elif kind == "progress":
                    self.progress.configure(value=payload)
                elif kind == "outdir":
                    self.last_output_dir = payload
                    self.open_btn.configure(state="normal")
                elif kind == "fonts":
                    families, default, everything = payload
                    self.font_box.configure(values=families)
                    self.en_font_box.configure(values=[SAME_FONT] + everything)
                    self.fonts_ready = True
                    current = self.v_font.get().strip()
                    from .fonts import find_face

                    if default and (not current or find_face(current) is None):
                        if current:
                            self._write(f"Font '{current}' is not installed here; using '{default}'.")
                        self.v_font.set(default)  # triggers a preview update
                    else:
                        self._schedule_preview()
                elif kind == "fz":
                    key, fz = payload
                    self._fz_loading.discard(key)
                    self._fz_cache[key] = fz
                    if isinstance(fz, Exception):
                        self._write(f"Readings unavailable: {fz}")
                    self._schedule_preview()
                elif kind == "done":
                    self.convert_btn.configure(state="normal")
                    self._write("Done.")
        except queue.Empty:
            pass
        self.root.after(100, self._poll)


def run_gui(initial_files: list[str] | None = None) -> None:
    if sys.platform == "win32":
        try:  # crisp text on high-DPI screens
            import ctypes

            ctypes.windll.shcore.SetProcessDpiAwareness(1)
        except Exception:
            pass
    root = tk.Tk(className="furigana-converter")  # class matches the Linux .desktop entry
    try:
        ttk.Style(root).theme_use("vista" if sys.platform == "win32" else "clam")
    except tk.TclError:
        pass
    icon = os.path.join(os.path.dirname(os.path.abspath(__file__)), "icon.png")
    try:
        root.iconphoto(True, tk.PhotoImage(file=icon))
    except tk.TclError:
        pass
    App(root, initial_files)
    root.mainloop()


def main() -> None:
    """Entry point of the ``furigana-ass-gui`` command; files given as arguments are pre-loaded."""
    run_gui(sys.argv[1:])
