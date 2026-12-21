# PS5 / PS4 PKG Renamer — Version 2

This project upgrades the original V1 Android app with:
- Multiple individual PKG file selection and folder scanning
- Configurable filename tags (add, remove, reorder, enable/disable)
- Custom separator and optional custom text
- Bracket, title, and package-type options
- Default and compact presets
- Filename preview
- CSV and JSON rename-list export
- Confirmation before renaming and duplicate-name handling

Known limitations: region detection is currently a placeholder (Unknown); some PS5 package layouts and update/DLC classification are not fully supported. The Android project has not been build-tested in this environment.

## 2.2.3b scan optimization
- FIH container marker detection reads 64 KB blocks instead of seeking once per byte.
- A 3-byte overlap preserves detection when the 4-byte marker crosses a block boundary.
- Debug log copy/save/clear controls are retained.
- Android metadata remains versionName 2.2.3 and versionCode 223.


### Sequential filename prefix
Enable **Add sequential order prefix (1. ...)** in Filename format to prefix names in Game → Update → DLC order, while preserving the formatted filename and `.pkg` extension. The preference is saved between app launches.
\n\n### Filename fixes\n- Renaming now stages selected files under temporary names before applying final names, skips files already at the requested name, and refuses duplicate/conflicting targets rather than allowing document providers to append `(1)` suffixes.\n- Long filename formats reserve room for the package-type tag so `[DLC]` remains visible when Content ID is enabled.\n
## 2.2.4 build fix
- Fixes the 2.2.3d design-refresh compile errors: `pageBg` was used before it was declared, and `surface()`, `styleField()` and `styleCheck()` were local to `onCreate()` but also needed by `rebuildTagRows()`.
- The theme colours and styling helpers are now class-level members of `MainActivity`.
- Uses `setAllCaps(false)` instead of the `isAllCaps` property (the getter needs API 28; minSdk is 26).
- Android metadata is versionName 2.2.4 and versionCode 224.

## 2.2.5 game folders
- New "Game folders" section with a "Move files into a folder per game" checkbox (off by default).
- Files are grouped by Game ID, so a base game, its updates and its DLC end up together.
- Folder name tags (Game name, Game ID, Console) can each be ticked and reordered, with their own separator and a bracket option.
- The folder name is shown in the preview, and a "folder" column is added to the CSV and JSON exports.
- Files are renamed first, then moved. Folders are created inside the folder chosen with "Select folder". Files without a Game ID, or picked individually, are not moved.
- Android metadata is versionName 2.2.5 and versionCode 225.

## 2.2.6 game folder placement
- The game-folder option now lives in "2. Filename format", directly under "Add sequential order prefix", as a "Make game folder" checkbox.
- Ticking it reveals the folder name tags (Game name, Game ID, Console, reorderable), the folder separator and the bracket option. Unticking hides them again.
- The separate "Game folders" section is removed, and the other sections are numbered 1 to 5 again.
- Android metadata is versionName 2.2.6 and versionCode 226.

## 2.2.7 numbering fix
- Sequential order numbers are now handed out game by game (Game, Update, DLC for one game before the next game), instead of across all games by package type.
- With "Make game folder" ticked, numbering restarts at 1 inside each game folder.
- Android metadata is versionName 2.2.7 and versionCode 227.

## 2.2.8 Game+Update packages
- New package type "Game+Update" for 2-in-1 packages: a full game (category gd) that also contains patch data.
- It sorts and groups as the base game (numbered first, used for the folder name).
- The Debug log now records a PKG_KIND line per file (category, patch entries, size, result) to help classify unusual packages.
- Android metadata is versionName 2.2.8 and versionCode 228.

## 2.2.9 numbering restarts per game
- With "Add sequential order prefix" ticked, numbering now restarts at 1 for every game (Game, Update, DLC), with or without "Make game folder".
- Files without a Game ID share one separate running number.
- Android metadata is versionName 2.2.9 and versionCode 229.

## 2.2.10 merged package hint
- A package that reads as a full game (category gd) and whose file name contains a hint such as "Merged", "2in1" or "Base+Update" is labelled "Game+Update".
- The Debug log now records a PKG_FIELDS line per file listing the PKG's metadata fields (version fields included), to help classify merged packages.
- Android metadata is versionName 2.2.10 and versionCode 230.


## 2.2.11 undo send to folder
- New **Undo send to folder (move files back)** button in 5. Debug.
- Every file moved into a game folder is remembered (and saved, so it survives closing the app). Undo moves each file back to the folder it was sent from, after a confirmation.
- Filenames are not changed by Undo (renames are not reverted). Game folders created by the app are removed if they end up empty; folders that already existed are left alone.
- If a file cannot be moved back (name already exists in the original folder, folder gone, provider error) it stays recorded so Undo can be pressed again. The Debug log records UNDO_MOVE_* lines.
- Android metadata is versionName 2.2.11 and versionCode 231.
- Buttons, the small up/down controls, "Add tag" and the section headers now show a ripple while pressed.
\n\n## 2.2.12 unsupported PS5 FIH fallback\n- When a PS5 FIH wrapper cannot be mapped to an embedded CNT header, scanning now recovers the platform, title ID, and readable title from the PKG filename instead of creating an empty metadata item.\n- Package type remains explicitly Unknown when the container metadata cannot be read; the file remains available for renaming.\n- Android metadata is versionName 2.2.12 and versionCode 232.\n

## 2.2.12 parser correction

- PS4 packages continue to be parsed from a CNT header at offset 0.
- PS5 FIH packages now read the embedded SC/CNT segment offset (little-endian u64 at
  `0x58`) and size (little-endian u64 at `0xA0`) from the FIH header. The parser no
  longer assumes the CNT marker is near the start of the file.
- CNT entry-table and metadata payload reads are bounded to the selected CNT segment.
- PS5 platform detection is based on the actual FIH header (plus metadata identifiers),
  not the filename extension or filename label.
- Diagnostic log version is read from Android PackageManager, avoiding a stale
  hard-coded `2.2.11 (231)` string.
- App version remains `2.2.12`, versionCode `232`.


Current project release: **2.2.12 (versionCode 232)**. The older 2.2.11 notes above are historical; the app's visible label and exported diagnostic version are now driven by the current build configuration / Android PackageManager.

## 2.3.0 live preview
- New pinned **Live preview** bar at the bottom of the screen while "2. Filename format" is open. It shows the final name of one file and updates on every keystroke and tick (no delay), so you can see the effect of tags, order, separator, brackets and custom text while you edit.
- Also shows the game folder name (when "Make game folder" is ticked) and the "1." sequential prefix.
- With no files selected it shows a built-in sample file; with files loaded it shows one of your files, and ◀ ▶ switch between them.
- The bar stays above the keyboard while typing in the separator and custom text fields.
- "3. Preview all files & export list" is unchanged.
- Android metadata is versionName 2.3.0 and versionCode 234.

### 2.3.0 update: placeholder preview
- "2. Filename format" now starts with a preview box showing the filename built from placeholders (Game Title, PPSA00000, 00.000.000, PS5, Game ...). It follows the ticked tags, their order, separator, brackets, custom text, the "1." prefix and the game folder name, and updates as you type.
- The pinned real-file bar is now optional: tick **Show floating live preview** (off by default, remembered).
- Versions in filenames are now shortened (01.002.000 becomes 1.2.0). The CSV/JSON "version" field still holds the original value.
- New "Add "v" before version" checkbox under "Bracket tags" (on by default, remembered): names show v1.0.0.
- "Bracket tags" checkbox is now also a button: tapping it opens a prompt to pick [ ], ( ) or { } (or no brackets); the chosen style is shown next to the label and remembered. Folder-name brackets stay [ ].
- The single "Bracket tags" checkbox is replaced by a bracket button on every tag row. Tap it to choose [ ], ( ), { } or no brackets for that tag (Title can now be bracketed too). Defaults: Title none, all other tags [ ]. Presets reset them to the defaults. Settings from older versions carry over. Folder-name brackets are unchanged.
- "Separator" and "Custom text" now have checkboxes; the text field is shown and used only while ticked. Unticked separator = a single space; unticked custom text adds nothing.
- Closing the keyboard (back, swipe, or the Done key) now also removes focus from the text box, so the blinking cursor goes away.
- Separator and Folder separator boxes: a line such as "Separator: space, dash, space" is kept up to date under the box.
