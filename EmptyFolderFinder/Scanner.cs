using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Threading;
using System.Threading.Tasks;

namespace EmptyFolderFinder
{
    internal sealed class FolderHit
    {
        public string Path;
        public string Name;
        public string Parent;
        /// <summary>How many empty folders are inside this one (they're deleted along with it).</summary>
        public int Nested;
        public DateTime Modified;
    }

    internal sealed class FileHit
    {
        public string Path;
        public string Name;
        public string Parent;
        public DateTime Modified;
    }

    /// <summary>
    /// Walks the folders once, bottom-up. A folder is empty when it holds no files and every folder
    /// inside it is empty too. Only the top-most empty folder of each empty tree is reported, since
    /// deleting it removes the empty folders inside it.
    /// Hidden, system and linked items, and protected folders, always count as content and are
    /// never opened or reported.
    /// </summary>
    internal sealed class Scanner
    {
        // Folders this close to the top are split across threads; deeper ones run on the thread that found them.
        private const int ParallelDepth = 6;

        /// <summary>The whole job, in work units. Each folder hands its share on to its subfolders.</summary>
        public const long TotalWork = 1L << 60;
        private long done;

        /// <summary>Estimated share finished, 0 to 1. Moves as branches of the folder tree finish.</summary>
        public double Progress => Math.Min(1.0, Interlocked.Read(ref done) / (double)TotalWork);

        private readonly CancellationToken cancel;
        private readonly ParallelOptions parallel;

        public readonly ConcurrentBag<FolderHit> Folders = new ConcurrentBag<FolderHit>();
        public readonly ConcurrentBag<FileHit> Files = new ConcurrentBag<FileHit>();

        public long FoldersScanned;
        public long FilesSeen;
        public long Unreadable;
        public long LeftAlone;
        public volatile string Current = "";

        public Scanner(CancellationToken cancel)
        {
            this.cancel = cancel;
            parallel = new ParallelOptions
            {
                CancellationToken = cancel,
                // Listing folders mostly waits on the disk, so more threads than cores keeps it busy.
                MaxDegreeOfParallelism = Math.Max(4, Math.Min(64, Environment.ProcessorCount * 2)),
            };
        }

        public void Run(IList<string> roots)
        {
            long share = TotalWork / roots.Count;
            Interlocked.Add(ref done, TotalWork - share * roots.Count);
            if (roots.Count == 1) Analyze(roots[0], 0, true, share);
            else Parallel.ForEach(roots, parallel, r => Analyze(r, 0, true, share));
        }

        internal static string Join(string dir, string name) => dir.EndsWith("\\") ? dir + name : dir + "\\" + name;

        /// <summary>
        /// Returns -1 if the folder has content (or must be kept), otherwise the number of folders in
        /// its empty tree, itself included.
        /// </summary>
        private int Analyze(string dir, int depth, bool keep, long work)
        {
            cancel.ThrowIfCancellationRequested();
            Interlocked.Increment(ref FoldersScanned);
            Current = dir;

            var entries = new List<Native.Entry>();
            if (!Native.TryList(dir, entries))
            {
                Interlocked.Increment(ref Unreadable);
                Interlocked.Add(ref done, work);
                return -1;
            }

            bool content = false;
            List<Native.Entry> subs = null;
            foreach (Native.Entry e in entries)
            {
                if (e.IsDirectory)
                {
                    if ((e.Attributes & Native.DoNotTouch) != 0)
                    {
                        content = true;
                        Interlocked.Increment(ref LeftAlone);
                        continue;
                    }
                    (subs ?? (subs = new List<Native.Entry>())).Add(e);
                }
                else
                {
                    content = true;
                    Interlocked.Increment(ref FilesSeen);
                    if (e.Size == 0 && (e.Attributes & Native.DoNotTouch) == 0 && !Safety.IsNeededEmptyFile(e.Name))
                        Files.Add(new FileHit { Path = Join(dir, e.Name), Name = e.Name, Parent = dir, Modified = e.LastWrite });
                }
            }

            if (subs == null)
            {
                Interlocked.Add(ref done, work);
                return content || keep ? -1 : 0;
            }

            int n = subs.Count;
            long share = work / n;
            Interlocked.Add(ref done, work - share * n);
            var paths = new string[n];
            var kinds = new FolderKind[n];
            var results = new int[n];
            for (int i = 0; i < n; i++)
            {
                paths[i] = Join(dir, subs[i].Name);
                kinds[i] = Safety.Classify(paths[i], subs[i].Name);
            }

            void Visit(int i)
            {
                if (kinds[i] == FolderKind.Protected)
                {
                    Interlocked.Increment(ref LeftAlone);
                    Interlocked.Add(ref done, share);
                    results[i] = -1;
                }
                else results[i] = Analyze(paths[i], depth + 1, kinds[i] == FolderKind.Keep, share);
            }

            if (depth < ParallelDepth && n > 1) Parallel.For(0, n, parallel, Visit);
            else for (int i = 0; i < n; i++) Visit(i);

            bool empty = !content && !keep;
            int total = 1;
            for (int i = 0; i < n; i++)
            {
                if (results[i] < 0) empty = false;
                else total += results[i];
            }
            if (empty) return total;

            // This folder stays, so each fully empty folder directly inside it is a result.
            for (int i = 0; i < n; i++)
            {
                if (results[i] < 0) continue;
                Folders.Add(new FolderHit
                {
                    Path = paths[i], Name = subs[i].Name, Parent = dir, Nested = results[i] - 1, Modified = subs[i].LastWrite,
                });
            }
            return -1;
        }
    }

    internal static class Deleter
    {
        public enum Outcome { Deleted, NoLongerEmpty, Gone, Failed }

        /// <summary>
        /// Checks the folder again with the same rules as the scan, then removes it and the empty
        /// folders inside it, deepest first. Each removal only succeeds on an empty folder, so even
        /// if something appears at the last moment, nothing with content is ever deleted.
        /// </summary>
        public static Outcome DeleteFolder(string path, out string error)
        {
            error = null;
            if (!Native.TryGetInfo(path, out uint attrs, out _)) return Outcome.Gone;
            if ((attrs & Native.Directory) == 0 || (attrs & Native.DoNotTouch) != 0) return Outcome.NoLongerEmpty;
            if (Safety.Classify(path, Safety.NameOf(path)) != FolderKind.Normal) return Outcome.NoLongerEmpty;

            var order = new List<KeyValuePair<string, uint>>();
            if (!CollectEmptyTree(path, attrs, order)) return Outcome.NoLongerEmpty;

            foreach (var d in order)
            {
                Native.ClearReadOnly(d.Key, d.Value);
                error = Native.RemoveEmptyDirectory(d.Key);
                if (error != null)
                {
                    if (!Native.TryGetInfo(path, out _, out _)) return Outcome.Gone;
                    error = d.Key + ": " + error;
                    return Outcome.Failed;
                }
            }
            return Outcome.Deleted;
        }

        private static bool CollectEmptyTree(string dir, uint attrs, List<KeyValuePair<string, uint>> order)
        {
            var entries = new List<Native.Entry>();
            if (!Native.TryList(dir, entries)) return false;
            foreach (Native.Entry e in entries)
            {
                if (!e.IsDirectory || (e.Attributes & Native.DoNotTouch) != 0) return false;
                string child = Scanner.Join(dir, e.Name);
                if (Safety.Classify(child, e.Name) != FolderKind.Normal) return false;
                if (!CollectEmptyTree(child, e.Attributes, order)) return false;
            }
            order.Add(new KeyValuePair<string, uint>(dir, attrs));
            return true;
        }

        /// <summary>Deletes a file only if it is still empty and still an ordinary file.</summary>
        public static Outcome DeleteFile(string path, out string error)
        {
            error = null;
            if (!Native.TryGetInfo(path, out uint attrs, out long size)) return Outcome.Gone;
            if ((attrs & Native.Directory) != 0 || (attrs & Native.DoNotTouch) != 0 || size != 0) return Outcome.NoLongerEmpty;
            Native.ClearReadOnly(path, attrs);
            error = Native.DeleteOneFile(path);
            if (error == null) return Outcome.Deleted;
            if (!Native.TryGetInfo(path, out _, out _)) return Outcome.Gone;
            error = path + ": " + error;
            return Outcome.Failed;
        }
    }
}
