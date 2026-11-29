@echo off
rem Drag and drop .srt files or whole folders onto this file to convert them.
rem Folders are converted including their sub-folders; each .ass is written next to its .srt.
rem Run it with no files to open the converter window.
chcp 65001 >nul
set "PYTHONPATH=%~dp0;%PYTHONPATH%"
if "%~1"=="" (
    start "" pythonw "%~dp0Furigana Converter.pyw"
    exit /b
)
python -m furigana_ass -r %*
echo.
pause
