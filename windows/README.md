# Bar Photo Cleaner (Windows)

Finds photos with a white info bar across the top or bottom (the brand / date / time stamp
trail cameras print) in a folder and all its subfolders, and lets you delete them all.

## Run it

Open **PowerShell** (Start menu, type "PowerShell") and paste:

```
[Net.ServicePointManager]::SecurityProtocol='Tls12'; irm https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/claude/epic-cerf-lx7mth/windows/BarPhotoCleaner.ps1 | iex
```

Nothing to install. That line always runs the newest version.

## Use it

1. **Browse...** to the folder, then **Search**.
2. Every photo with a bar is listed and checked. Click one to preview it, uncheck any to keep.
3. **Delete checked photos**. They go to the Recycle Bin unless you untick that box.
   Memory cards, USB sticks and network drives usually have no Recycle Bin, so photos deleted
   from those are gone for good (the app warns you first).
