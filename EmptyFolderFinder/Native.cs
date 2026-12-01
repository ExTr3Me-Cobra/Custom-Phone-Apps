using System;
using System.Collections.Generic;
using System.ComponentModel;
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

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool SetFileAttributesW(string lpFileName, uint dwFileAttributes);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool RemoveDirectoryW(string lpPathName);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool DeleteFileW(string lpFileName);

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

        /// <summary>Removes the read-only flag, which otherwise blocks deleting.</summary>
        public static void ClearReadOnly(string path, uint attributes)
        {
            if ((attributes & ReadOnly) == 0) return;
            uint rest = attributes & ~ReadOnly & ~Directory;
            SetFileAttributesW(LongPath(path), rest == 0 ? Normal : rest);
        }

        /// <summary>Removes one folder, which must already be empty (Windows refuses otherwise).</summary>
        public static string RemoveEmptyDirectory(string path)
        {
            return RemoveDirectoryW(LongPath(path)) ? null : LastError();
        }

        public static string DeleteOneFile(string path)
        {
            return DeleteFileW(LongPath(path)) ? null : LastError();
        }

        private static string LastError() => new Win32Exception(Marshal.GetLastWin32Error()).Message;
    }
}
