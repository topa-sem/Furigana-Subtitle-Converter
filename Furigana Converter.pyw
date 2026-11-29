"""Double-click to open the Furigana Subtitle Converter window."""

import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from furigana_ass.gui import run_gui  # noqa: E402

run_gui(sys.argv[1:])
