using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace EmptyFolderFinder
{
    /// <summary>
    /// Direct calls into Windows for listing and deleting. These are faster than the .NET helpers
    /// (one call returns name, attributes, size and date together, fetched in large batches) and
    /// handle paths longer than 260 characters.
    /// </summary>
    internal static class Native
    {
        public const uint ReadOnly = 0x1;
        public const uint Hidden = 0x2;
        public const uint SystemAttr = 0x4;
        public const uint Directory = 0x10;
        public const uint Normal = 0x80;
        public const uint ReparsePoint = 0x400;
        public const uint Offline = 0x1000;
        public const uint RecallOnOpen = 0x40000;
        public const uint RecallOnDataAccess = 0x400000;

        /// <summary>Anything with one of these is left alone and counts as content.</summary>
        public const uint DoNotTouch = Hidden | SystemAttr | ReparsePoint | Offline | RecallOnOpen | RecallOnDataAccess;

        public const uint InvalidAttributes = 0xFFFFFFFF;

        public struct Entry
        {
            public string Name;
            public uint Attributes;
            public long Size;
            public DateTime LastWrite;
            public bool IsDirectory => (Attributes & Directory) != 0;
        }

        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        private struct WIN32_FIND_DATA
        {
            public uint dwFileAttributes;
            public uint ftCreationTimeLow, ftCreationTimeHigh;
            public uint ftLastAccessTimeLow, ftLastAccessTimeHigh;
            public uint ftLastWriteTimeLow, ftLastWriteTimeHigh;
            public uint nFileSizeHigh, nFileSizeLow;
            public uint dwReserved0, dwReserved1;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 260)] public string cFileName;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 14)] public string cAlternateFileName;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct WIN32_FILE_ATTRIBUTE_DATA
        {
            public uint dwFileAttributes;
            public uint ftCreationTimeLow, ftCreationTimeHigh;
            public uint ftLastAccessTimeLow, ftLastAccessTimeHigh;
            public uint ftLastWriteTimeLow, ftLastWriteTimeHigh;
            public uint nFileSizeHigh, nFileSizeLow;
        }

        private sealed class SafeFindHandle : SafeHandleZeroOrMinusOneIsInvalid
        {
            public SafeFindHandle() : base(true) { }
            protected override bool ReleaseHandle() => FindClose(handle);
        }

        private const int FindExInfoBasic = 1;
        private const int FindExSearchNameMatch = 0;
        private const int FindFirstExLargeFetch = 2;
        private const int ErrorFileNotFound = 2;
        private const int ErrorNoMoreFiles = 18;

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern SafeFindHandle FindFirstFileExW(string lpFileName, int fInfoLevelId,
            out WIN32_FIND_DATA lpFindFileData, int fSearchOp, IntPtr lpSearchFilter, int dwAdditionalFlags);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool FindNextFileW(SafeFindHandle hFindFile, out WIN32_FIND_DATA lpFindFileData);

        [DllImport("kernel32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool FindClose(IntPtr hFindFile);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool GetFileAttributesExW(string lpFileName, int fInfoLevelId, out WIN32_FILE_ATTRIBUTE_DATA lpFileInformation);

        /// <summary>Adds the \\?\ prefix so Windows accepts paths of any length.</summary>
        public static string LongPath(string path)
        {
            if (path.StartsWith(@"\\?\", StringComparison.Ordinal)) return path;
            if (path.StartsWith(@"\\", StringComparison.Ordinal)) return @"\\?\UNC\" + path.Substring(2);
            return @"\\?\" + path;
        }

        private static DateTime ToDate(uint low, uint high)
        {
            long ft = ((long)high << 32) | low;
            if (ft <= 0) return DateTime.MinValue;
            try { return DateTime.FromFileTime(ft); } catch { return DateTime.MinValue; }
        }

        /// <summary>
        /// Lists a folder's contents (without "." and ".."). Returns false if the folder could not be
        /// read completely (no permission, removed, device error).
        /// </summary>
        public static bool TryList(string dir, List<Entry> into)
        {
            string pattern = LongPath(dir.TrimEnd('\\')) + @"\*";
            using (SafeFindHandle h = FindFirstFileExW(pattern, FindExInfoBasic, out WIN32_FIND_DATA d,
                       FindExSearchNameMatch, IntPtr.Zero, FindFirstExLargeFetch))
            {
                if (h.IsInvalid)
                {
                    // A completely empty drive has no "." entry, so "nothing found" is a valid answer.
                    return Marshal.GetLastWin32Error() == ErrorFileNotFound;
                }
                do
                {
                    string name = d.cFileName;
                    if (name == "." || name == "..") continue;
                    into.Add(new Entry
                    {
                        Name = name,
                        Attributes = d.dwFileAttributes,
                        Size = ((long)d.nFileSizeHigh << 32) | d.nFileSizeLow,
                        LastWrite = ToDate(d.ftLastWriteTimeLow, d.ftLastWriteTimeHigh),
                    });
                } while (FindNextFileW(h, out d));
                return Marshal.GetLastWin32Error() == ErrorNoMoreFiles;
            }
        }

        public static bool TryGetInfo(string path, out uint attributes, out long size)
        {
            if (GetFileAttributesExW(LongPath(path), 0, out WIN32_FILE_ATTRIBUTE_DATA data))
            {
                attributes = data.dwFileAttributes;
                size = ((long)data.nFileSizeHigh << 32) | data.nFileSizeLow;
                return true;
            }
            attributes = InvalidAttributes;
            size = 0;
            return false;
        }

        // ---------------------------------------------------------------- Recycle Bin

        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        private struct SHFILEOPSTRUCT
        {
            public IntPtr hwnd;
            public uint wFunc;
            public string pFrom;
            public string pTo;
            public ushort fFlags;
            [MarshalAs(UnmanagedType.Bool)] public bool fAnyOperationsAborted;
            public IntPtr hNameMappings;
            public string lpszProgressTitle;
        }

        // 32-bit Windows packs this structure tightly.
        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode, Pack = 1)]
        private struct SHFILEOPSTRUCT32
        {
            public IntPtr hwnd;
            public uint wFunc;
            public string pFrom;
            public string pTo;
            public ushort fFlags;
            [MarshalAs(UnmanagedType.Bool)] public bool fAnyOperationsAborted;
            public IntPtr hNameMappings;
            public string lpszProgressTitle;
        }

        [DllImport("shell32.dll", CharSet = CharSet.Unicode, EntryPoint = "SHFileOperationW")]
        private static extern int SHFileOperation(ref SHFILEOPSTRUCT op);

        [DllImport("shell32.dll", CharSet = CharSet.Unicode, EntryPoint = "SHFileOperationW")]
        private static extern int SHFileOperation32(ref SHFILEOPSTRUCT32 op);

        private const uint FoDelete = 3;
        private const ushort FofSilent = 0x4, FofNoConfirmation = 0x10, FofAllowUndo = 0x40, FofNoErrorUi = 0x400, FofWantNukeWarning = 0x4000;

        /// <summary>The Recycle Bin only takes paths shorter than this.</summary>
        public const int MaxRecyclePath = 260;

        /// <summary>
        /// Moves the items to the Recycle Bin in one go. If an item can't go to the Recycle Bin
        /// (some USB sticks and network drives have none), Windows asks before deleting it for good.
        /// Returns 0 on success; <paramref name="aborted"/> is true if that question was answered No.
        /// </summary>
        public static int Recycle(IList<string> paths, IntPtr owner, out bool aborted)
        {
            string from = string.Join("\0", paths) + "\0"; // the list must end with two nulls
            ushort flags = FofAllowUndo | FofNoConfirmation | FofSilent | FofNoErrorUi | FofWantNukeWarning;
            int result;
            if (IntPtr.Size == 8)
            {
                var op = new SHFILEOPSTRUCT { hwnd = owner, wFunc = FoDelete, pFrom = from, fFlags = flags };
                result = SHFileOperation(ref op);
                aborted = op.fAnyOperationsAborted;
            }
            else
            {
                var op = new SHFILEOPSTRUCT32 { hwnd = owner, wFunc = FoDelete, pFrom = from, fFlags = flags };
                result = SHFileOperation32(ref op);
                aborted = op.fAnyOperationsAborted;
            }
            return result;
        }
    }
}
