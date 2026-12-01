using System;
using System.Collections.Generic;
using System.IO;
using System.Runtime.InteropServices;

namespace EmptyFolderFinder
{
    internal enum FolderKind
    {
        /// <summary>An ordinary folder: scanned, and can be listed and deleted if empty.</summary>
        Normal,
        /// <summary>Scanned inside, but never listed or deleted itself (drive roots, user folders).</summary>
        Keep,
        /// <summary>Never opened at all (Windows, Program Files, AppData...). Counts as content.</summary>
        Protected,
    }

    /// <summary>The rules that keep the app away from anything Windows or installed programs need.</summary>
    internal static class Safety
    {
        private static readonly StringComparer Cmp = StringComparer.OrdinalIgnoreCase;

        // Never opened, wherever they are.
        private static readonly HashSet<string> ProtectedNames = new HashSet<string>(Cmp)
        {
            "AppData", "System Volume Information", "WindowsApps", "Config.Msi", "WinSxS",
        };

        // Never opened when they sit directly on a drive (C:\Windows, D:\Program Files, ...).
        private static readonly HashSet<string> ProtectedAtDriveRoot = new HashSet<string>(Cmp)
        {
            "Windows", "Program Files", "Program Files (x86)", "ProgramData", "PerfLogs", "Recovery",
            "Boot", "EFI", "Documents and Settings", "Windows.old", "MSOCache", "inetpub", "OneDriveTemp",
        };

        // Standard folders inside each user's profile: scanned inside, never deleted.
        private static readonly HashSet<string> ProfileFolders = new HashSet<string>(Cmp)
        {
            "Desktop", "Documents", "Downloads", "Music", "Pictures", "Videos", "Favorites", "Contacts",
            "Links", "Saved Games", "Searches", "3D Objects", "OneDrive", "iCloudDrive", "Dropbox",
            "Public Desktop", "Public Documents", "Public Downloads", "Public Music", "Public Pictures", "Public Videos",
        };

        // Empty files that programs rely on, so they're never offered for deleting.
        private static readonly HashSet<string> NeededEmptyFiles = new HashSet<string>(Cmp)
        {
            "__init__.py", "py.typed", ".gitkeep", ".keep", ".nomedia", ".placeholder", "LOCK", ".lock",
        };

        private static readonly HashSet<string> NeededEmptyExtensions = new HashSet<string>(Cmp)
        {
            ".lock", ".lck",
        };

        private static readonly HashSet<string> ProtectedPaths = new HashSet<string>(Cmp);
        private static readonly HashSet<string> KeepPaths = new HashSet<string>(Cmp);
        private static readonly HashSet<string> UsersDirs = new HashSet<string>(Cmp);

        static Safety()
        {
            foreach (var f in new[]
            {
                Environment.SpecialFolder.Windows, Environment.SpecialFolder.System, Environment.SpecialFolder.SystemX86,
                Environment.SpecialFolder.ProgramFiles, Environment.SpecialFolder.ProgramFilesX86,
                Environment.SpecialFolder.CommonProgramFiles, Environment.SpecialFolder.CommonProgramFilesX86,
                Environment.SpecialFolder.CommonApplicationData, Environment.SpecialFolder.ApplicationData,
                Environment.SpecialFolder.LocalApplicationData, Environment.SpecialFolder.Fonts,
            })
                AddPath(ProtectedPaths, Environment.GetFolderPath(f));
            foreach (var v in new[] { "SystemRoot", "windir", "ProgramW6432", "ProgramFiles", "ProgramFiles(x86)", "ProgramData" })
                AddPath(ProtectedPaths, Environment.GetEnvironmentVariable(v));

            foreach (var f in new[]
            {
                Environment.SpecialFolder.UserProfile, Environment.SpecialFolder.Desktop, Environment.SpecialFolder.DesktopDirectory,
                Environment.SpecialFolder.MyDocuments, Environment.SpecialFolder.MyMusic, Environment.SpecialFolder.MyPictures,
                Environment.SpecialFolder.MyVideos, Environment.SpecialFolder.Favorites,
                Environment.SpecialFolder.CommonDesktopDirectory, Environment.SpecialFolder.CommonDocuments,
                Environment.SpecialFolder.CommonMusic, Environment.SpecialFolder.CommonPictures, Environment.SpecialFolder.CommonVideos,
            })
                AddPath(KeepPaths, Environment.GetFolderPath(f));
            foreach (var v in new[] { "OneDrive", "OneDriveConsumer", "OneDriveCommercial", "USERPROFILE", "PUBLIC" })
                AddPath(KeepPaths, Environment.GetEnvironmentVariable(v));
            AddPath(KeepPaths, KnownFolder(new Guid("374DE290-123F-4565-9164-39C4925E467B"))); // Downloads

            string profile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            if (!string.IsNullOrEmpty(profile)) AddPath(UsersDirs, Path.GetDirectoryName(profile));
        }

        private static void AddPath(HashSet<string> set, string path)
        {
            if (string.IsNullOrWhiteSpace(path)) return;
            try { set.Add(Normalize(path)); } catch { /* unusual value: ignore */ }
        }

        [DllImport("shell32.dll")]
        private static extern int SHGetKnownFolderPath([MarshalAs(UnmanagedType.LPStruct)] Guid rfid, uint flags, IntPtr token, out IntPtr path);

        private static string KnownFolder(Guid id)
        {
            try
            {
                if (SHGetKnownFolderPath(id, 0, IntPtr.Zero, out IntPtr p) != 0) return null;
                try { return Marshal.PtrToStringUni(p); } finally { Marshal.FreeCoTaskMem(p); }
            }
            catch { return null; }
        }

        /// <summary>Full path with no trailing backslash (except on a drive like C:\).</summary>
        public static string Normalize(string path)
        {
            string full = Path.GetFullPath(path.Trim().Trim('"'));
            string root = Path.GetPathRoot(full);
            if (full.Length > 3 && !string.Equals(full, root, StringComparison.OrdinalIgnoreCase))
                full = full.TrimEnd('\\');
            return full;
        }

        public static bool IsDriveRoot(string path)
        {
            if (path == null) return false;
            string root;
            try { root = Path.GetPathRoot(path); } catch { return false; }
            return !string.IsNullOrEmpty(root) && string.Equals(root.TrimEnd('\\'), path.TrimEnd('\\'), StringComparison.OrdinalIgnoreCase);
        }

        public static string Parent(string path)
        {
            if (IsDriveRoot(path)) return null;
            int i = path.TrimEnd('\\').LastIndexOf('\\');
            if (i < 0) return null;
            if (i == 2 && path[1] == ':') return path.Substring(0, 3); // C:\
            string parent = path.Substring(0, i);
            return parent.Length == 0 || parent == @"\" ? null : parent;
        }

        public static string NameOf(string path)
        {
            string t = path.TrimEnd('\\');
            int i = t.LastIndexOf('\\');
            return i < 0 ? t : t.Substring(i + 1);
        }

        private static bool IsUsersDir(string path)
        {
            if (path == null) return false;
            if (UsersDirs.Contains(path)) return true;
            return string.Equals(NameOf(path), "Users", StringComparison.OrdinalIgnoreCase) && IsDriveRoot(Parent(path));
        }

        /// <summary>Decides how a folder is treated. <paramref name="name"/> is its last part.</summary>
        public static FolderKind Classify(string fullPath, string name)
        {
            if (IsDriveRoot(fullPath)) return FolderKind.Keep;
            if (name.StartsWith("$", StringComparison.Ordinal)) return FolderKind.Protected; // $Recycle.Bin, $WinREAgent, ...
            if (ProtectedNames.Contains(name) || ProtectedPaths.Contains(fullPath)) return FolderKind.Protected;

            string parent = Parent(fullPath);
            bool onDrive = IsDriveRoot(parent);
            if (onDrive && ProtectedAtDriveRoot.Contains(name)) return FolderKind.Protected;

            if (KeepPaths.Contains(fullPath)) return FolderKind.Keep;
            if (onDrive && string.Equals(name, "Users", StringComparison.OrdinalIgnoreCase)) return FolderKind.Keep;
            if (IsUsersDir(parent)) return FolderKind.Keep; // a user's profile
            string grand = Parent(parent);
            if (grand != null && IsUsersDir(grand) &&
                (ProfileFolders.Contains(name) || name.StartsWith("OneDrive", StringComparison.OrdinalIgnoreCase)))
                return FolderKind.Keep;
            return FolderKind.Normal;
        }

        /// <summary>
        /// Why a folder can't be used as a scan location, or null if it can. Anything inside a
        /// protected folder is refused.
        /// </summary>
        public static string WhyNotScannable(string path)
        {
            for (string p = path; p != null; p = Parent(p))
            {
                if (IsDriveRoot(p)) break;
                if (Classify(p, NameOf(p)) == FolderKind.Protected)
                    return "it's inside " + p + ", which belongs to Windows or installed programs";
            }
            if (Native.TryGetInfo(path, out uint attrs, out _))
            {
                if ((attrs & Native.Directory) == 0) return "it isn't a folder";
                if ((attrs & Native.ReparsePoint) != 0) return "it's a link to another folder (add the real folder instead)";
            }
            else return "it can't be found";
            return null;
        }

        public static bool IsNeededEmptyFile(string name)
        {
            if (NeededEmptyFiles.Contains(name)) return true;
            int dot = name.LastIndexOf('.');
            return dot >= 0 && NeededEmptyExtensions.Contains(name.Substring(dot));
        }
    }
}
