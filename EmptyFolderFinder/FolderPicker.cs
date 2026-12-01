using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Windows.Forms;

namespace EmptyFolderFinder
{
    /// <summary>
    /// The modern Windows "Select Folder" window (the same one File Explorer uses), with picking
    /// several folders at once. Falls back to the older folder window if it isn't available.
    /// </summary>
    internal static class FolderPicker
    {
        public static List<string> Pick(IWin32Window owner)
        {
            try { return PickModern(owner); }
            catch (COMException) { return PickClassic(owner); }
            catch (InvalidCastException) { return PickClassic(owner); }
        }

        private static List<string> PickClassic(IWin32Window owner)
        {
            using (var d = new FolderBrowserDialog { Description = "Choose a folder to search for empty folders and files", ShowNewFolderButton = false })
            {
                var result = new List<string>();
                if (d.ShowDialog(owner) == DialogResult.OK && !string.IsNullOrEmpty(d.SelectedPath)) result.Add(d.SelectedPath);
                return result;
            }
        }

        private const uint FosPickFolders = 0x20, FosForceFileSystem = 0x40, FosAllowMultiSelect = 0x200, FosPathMustExist = 0x800;
        private const uint SigdnFileSysPath = 0x80058000;
        private const int ErrorCancelled = unchecked((int)0x800704C7);

        private static List<string> PickModern(IWin32Window owner)
        {
            var dialog = (IFileOpenDialog)new FileOpenDialogRcw();
            try
            {
                dialog.GetOptions(out uint options);
                dialog.SetOptions(options | FosPickFolders | FosForceFileSystem | FosAllowMultiSelect | FosPathMustExist);
                dialog.SetTitle("Choose folders to search (hold Ctrl to pick several)");
                dialog.SetOkButtonLabel("Add");

                var result = new List<string>();
                int hr = dialog.Show(owner?.Handle ?? IntPtr.Zero);
                if (hr == ErrorCancelled) return result;
                if (hr != 0) Marshal.ThrowExceptionForHR(hr);

                dialog.GetResults(out IShellItemArray items);
                items.GetCount(out uint count);
                for (uint i = 0; i < count; i++)
                {
                    items.GetItemAt(i, out IShellItem item);
                    try
                    {
                        item.GetDisplayName(SigdnFileSysPath, out string path);
                        if (!string.IsNullOrEmpty(path)) result.Add(path);
                    }
                    catch (COMException) { /* not a real folder on disk (e.g. "This PC"): skip */ }
                    finally { Marshal.ReleaseComObject(item); }
                }
                Marshal.ReleaseComObject(items);
                return result;
            }
            finally { Marshal.ReleaseComObject(dialog); }
        }

        [ComImport, Guid("DC1C5A9C-E88A-4dde-A5A1-60F82A20AEF7")]
        private class FileOpenDialogRcw { }

        [ComImport, Guid("d57c7288-d4ad-4768-be02-9d969532d960"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        private interface IFileOpenDialog
        {
            [PreserveSig] int Show(IntPtr parent);
            void SetFileTypes(uint cFileTypes, IntPtr rgFilterSpec);
            void SetFileTypeIndex(uint iFileType);
            void GetFileTypeIndex(out uint piFileType);
            void Advise(IntPtr pfde, out uint pdwCookie);
            void Unadvise(uint dwCookie);
            void SetOptions(uint fos);
            void GetOptions(out uint pfos);
            void SetDefaultFolder(IShellItem psi);
            void SetFolder(IShellItem psi);
            void GetFolder(out IShellItem ppsi);
            void GetCurrentSelection(out IShellItem ppsi);
            void SetFileName([MarshalAs(UnmanagedType.LPWStr)] string pszName);
            void GetFileName([MarshalAs(UnmanagedType.LPWStr)] out string pszName);
            void SetTitle([MarshalAs(UnmanagedType.LPWStr)] string pszTitle);
            void SetOkButtonLabel([MarshalAs(UnmanagedType.LPWStr)] string pszText);
            void SetFileNameLabel([MarshalAs(UnmanagedType.LPWStr)] string pszLabel);
            void GetResult(out IShellItem ppsi);
            void AddPlace(IShellItem psi, int fdap);
            void SetDefaultExtension([MarshalAs(UnmanagedType.LPWStr)] string pszDefaultExtension);
            void Close(int hr);
            void SetClientGuid(ref Guid guid);
            void ClearClientData();
            void SetFilter(IntPtr pFilter);
            void GetResults(out IShellItemArray ppenum);
            void GetSelectedItems(out IShellItemArray ppsai);
        }

        [ComImport, Guid("43826D1E-E718-42EE-BC55-A1E261C37BFE"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        private interface IShellItem
        {
            void BindToHandler(IntPtr pbc, ref Guid bhid, ref Guid riid, out IntPtr ppv);
            void GetParent(out IShellItem ppsi);
            void GetDisplayName(uint sigdnName, [MarshalAs(UnmanagedType.LPWStr)] out string ppszName);
            void GetAttributes(uint sfgaoMask, out uint psfgaoAttribs);
            void Compare(IShellItem psi, uint hint, out int piOrder);
        }

        [ComImport, Guid("B63EA76D-1F85-456F-A19C-48159EFA858B"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        private interface IShellItemArray
        {
            void BindToHandler(IntPtr pbc, ref Guid bhid, ref Guid riid, out IntPtr ppvOut);
            void GetPropertyStore(int flags, ref Guid riid, out IntPtr ppv);
            void GetPropertyDescriptionList(IntPtr keyType, ref Guid riid, out IntPtr ppv);
            void GetAttributes(int attribFlags, uint sfgaoMask, out uint psfgaoAttribs);
            void GetCount(out uint pdwNumItems);
            void GetItemAt(uint dwIndex, out IShellItem ppsi);
            void EnumItems(out IntPtr ppenumShellItems);
        }
    }
}
