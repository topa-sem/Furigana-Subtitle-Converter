# Creates a "Furigana Converter" shortcut on your Desktop (Windows).
# Run it again if you move this folder:  right-click > Run with PowerShell
$ErrorActionPreference = "Stop"
$app = $PSScriptRoot
$pythonw = (Get-Command pythonw.exe -ErrorAction SilentlyContinue).Source
if (-not $pythonw) {
    $python = (Get-Command python.exe -ErrorAction Stop).Source
    $pythonw = Join-Path (Split-Path $python) "pythonw.exe"
}
$desktop = [Environment]::GetFolderPath("Desktop")
$link = Join-Path $desktop "Furigana Converter.lnk"

$shortcut = (New-Object -ComObject WScript.Shell).CreateShortcut($link)
$shortcut.TargetPath = $pythonw
$shortcut.Arguments = '"' + (Join-Path $app "Furigana Converter.pyw") + '"'
$shortcut.WorkingDirectory = $app
$shortcut.IconLocation = (Join-Path $app "furigana_ass\icon.ico") + ",0"
$shortcut.Description = "Convert Japanese .srt subtitles to .ass with furigana"
$shortcut.Save()
Write-Output "Created $link"
