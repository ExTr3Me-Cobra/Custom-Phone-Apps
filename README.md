# Empty Folder Finder

A small Windows program that finds **empty folders** and **empty (0-byte) files** and lets you
delete them. It's one portable `.exe` with nothing to install, so it runs straight from a USB stick.

## Download

1. Open this repository on GitHub, tap **Releases**, and open the newest **Empty Folder Finder** build.
2. Download **EmptyFolderFinder.exe** and run it. Needs Windows 10 or 11.
3. Windows may show "Windows protected your PC" the first time, because the program isn't signed.
   Click **More info**, then **Run anyway**.

## How to use it

1. Drag folders onto the gray box, or click **Add Path** (hold Ctrl to pick several). You can also
   drop folders onto the `.exe` itself.
2. Click **Scan Now** (or press F5). Click **Stop** (or press Esc) to stop early. Results found so
   far are still correct.
3. Look through the **Empty Folders** and **Empty Files** tabs. Tick what you want to delete, or use
   **Mark All** / **Clear Mark**. Double-click an item to show it in File Explorer. Click a column
   header to sort.
4. Click **Delete Folders** / **Delete Files** and confirm.

## What counts as empty

* A folder is empty if it holds no files and every folder inside it is empty too. Only the top-most
  folder of each empty tree is listed, and the **Inside** column says how many empty folders it
  holds. Deleting it removes them as well.
* A folder that holds **anything hidden or system** (like `desktop.ini` or `Thumbs.db`) is **not**
  empty and is left alone. Hidden and system files and folders are never listed or deleted.
* A folder that contains an empty file isn't empty. Delete the empty files first, then scan again
  to catch the folders they leave behind.

## Safety

* **Never opened or touched:** Windows, Program Files, ProgramData, AppData, `$Recycle.Bin`,
  System Volume Information, Recovery, Boot/EFI, and anything else marked hidden or system.
* **Searched inside, but never deleted:** drive roots, the folders you added, `C:\Users`, each user's
  profile, and the standard folders in it (Desktop, Documents, Downloads, Pictures, OneDrive, ...).
* **Links are never followed.** Junctions and symbolic links count as content, so the scan can't wander
  outside the folders you chose.
* **Online-only cloud folders** (OneDrive and similar) count as content, because their files may
  not be on the disk.
* **Empty files programs need** (`__init__.py`, `.gitkeep`, `.nomedia`, lock files) are not offered
  for deleting.
* **Checked again before deleting.** Each folder is re-checked with the same rules, then removed
  deepest first with the Windows call that only removes empty folders. If something was added
  since the scan, it's left alone. Deleting is permanent (not the Recycle Bin), and you always get
  a confirmation first.
* Folders it isn't allowed to open count as not empty.

## Speed

It lists each folder with a single direct Windows call that fetches names, attributes and sizes
in large batches, reads every folder only once, and searches several branches at the same time.
It also handles paths longer than 260 characters.

## Building it yourself

GitHub Actions builds it on every push to this branch (`.github/workflows/build-empty-folder-finder.yml`).
To build locally, install the .NET SDK and run:

```
dotnet build EmptyFolderFinder/EmptyFolderFinder.csproj -c Release -o out
```
