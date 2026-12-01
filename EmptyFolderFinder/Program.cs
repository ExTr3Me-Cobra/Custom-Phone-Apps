using System;
using System.Threading;
using System.Windows.Forms;

namespace EmptyFolderFinder
{
    internal static class Program
    {
        [STAThread]
        private static void Main(string[] args)
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.ThreadException += (s, e) => ShowError(e.Exception);
            AppDomain.CurrentDomain.UnhandledException += (s, e) => ShowError(e.ExceptionObject as Exception);

            // Give the folder scan plenty of threads straight away instead of growing slowly.
            ThreadPool.GetMinThreads(out int workers, out int io);
            ThreadPool.SetMinThreads(Math.Max(workers, Environment.ProcessorCount * 4), io);

            // Folders dropped onto the .exe (or passed on the command line) are added straight away.
            Application.Run(new MainForm(args));
        }

        private static void ShowError(Exception ex)
        {
            MessageBox.Show("Something went wrong:" + Environment.NewLine + Environment.NewLine + (ex?.Message ?? "unknown error"),
                "Empty Folder Finder", MessageBoxButtons.OK, MessageBoxIcon.Error);
        }
    }
}
