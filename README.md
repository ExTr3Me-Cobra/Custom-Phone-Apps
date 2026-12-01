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
2. Click **Scan Now** (or press F5). It finds empty folders and empty files together, whichever
   tab is open. A popup shows the progress. Click **Stop** (or press Esc) to stop early. What was
   found up to then is still correct. When it's done, a popup shows how many of each it found.
3. Look through the **Empty Folders** and **Empty Files** tabs. Tick what you want to delete, or use
   **Mark All** / **Clear Mark**. Double-click an item to show it in File Explorer. Click a column
   header to sort.
   **Mark All** and **Delete** work on the tab that's open.
4. Click **Delete Folders** / **Delete Files** and confirm. Deleted items go to the Recycle Bin. A popup shows the delete progress (you
   can cancel it), then a summary of what was deleted.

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
* **Checked again before deleting.** Each item is re-checked with the same rules just before it's
  deleted, and anything that isn't empty any more is left alone.
* **Deleted items go to the Recycle Bin**, so you can restore them. If a drive has no Recycle Bin
  (some USB sticks and network drives), Windows asks before deleting anything for good.
* Folders it isn't allowed to open count as not empty.

## Speed

It lists each folder with a single direct Windows call that fetches names, attributes and sizes
in large batches, and reads every folder only once. It searches many branches at the same time
(up to twice as many threads as your CPU has cores), deletes several items at once, and runs at
raised priority while it works. It also handles paths longer than 260 characters.

The real limit is how fast the drive can list folders. The graphics card can't help with that, and
memory use stays small even for whole drives.

The scan progress bar is an estimate. It moves as each branch of the folder tree finishes, so it
can speed up or slow down. Windows can't say how many folders there are without counting them
all first, and that would double the scan time.

## Building it yourself

GitHub Actions builds it on every push to this branch (`.github/workflows/build-empty-folder-finder.yml`).
To build locally, install the .NET SDK and run:

```
dotnet build EmptyFolderFinder/EmptyFolderFinder.csproj -c Release -o out
```
