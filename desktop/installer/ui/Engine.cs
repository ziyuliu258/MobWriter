using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using Microsoft.Win32;

namespace MobWriter.Installer
{
    /// <summary>给用户看的失败原因。</summary>
    internal sealed class InstallException : Exception
    {
        public InstallException(string message) : base(message) { }
    }

    /// <summary>驱动 Inno 静默引擎：安装、卸载、探测已装版本、关掉正在运行的应用。</summary>
    internal static class Engine
    {
        public const string AppName = "墨哺";
        private const string AppExe = AppName + ".exe";
        private const string UninstallKey = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\MobWriter_is1";
        private const string PayloadName = "engine.exe";
        /// <summary>应用数据目录名，和 DesktopStorage.kt 一致。</summary>
        private const string DataFolder = "MobWriter";

        /// <summary>带着安装内容的是安装程序，否则是卸载程序。</summary>
        public static bool HasPayload =>
            Assembly.GetExecutingAssembly().GetManifestResourceInfo(PayloadName) != null;

        public static string Version
        {
            get
            {
                var v = Assembly.GetExecutingAssembly().GetName().Version;
                return $"{v.Major}.{v.Minor}.{v.Build}";
            }
        }

        public static string DefaultDir => Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", DataFolder);

        private static string DesktopShortcut => Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), AppName + ".lnk");

        public static string InstalledDir => ReadUninstallValue("InstallLocation")?.TrimEnd('\\');

        public static string InstalledVersion => ReadUninstallValue("DisplayVersion");

        public static bool IsUpgrade => InstalledDir != null;

        /// <summary>升级时沿用现状：用户删掉的桌面图标不补回来。</summary>
        public static bool HasDesktopShortcut => File.Exists(DesktopShortcut);

        private static string ReadUninstallValue(string name)
        {
            using (var key = Registry.CurrentUser.OpenSubKey(UninstallKey))
            {
                var value = key?.GetValue(name) as string;
                return string.IsNullOrWhiteSpace(value) ? null : value;
            }
        }

        // ── 安装 ──

        public static void Install(string dir, bool desktopIcon, Action<double> progress)
        {
            CloseRunning(dir, InstalledDir);

            var work = Path.Combine(Path.GetTempPath(), "mobwriter-setup-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(work);
            try
            {
                var engine = Path.Combine(work, PayloadName);
                Extract(engine, p => progress(p * 0.12));

                var log = Path.Combine(Path.GetTempPath(), "mobwriter-setup.log");
                var tasks = desktopIcon ? "desktopicon" : "";
                var start = new ProcessStartInfo(engine,
                    $"/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /SP- /NOCANCEL /DIR=\"{dir}\" /TASKS=\"{tasks}\" /LOG=\"{log}\"")
                { UseShellExecute = false, WorkingDirectory = work };
                using (var process = Process.Start(start))
                {
                    while (!process.WaitForExit(80))
                        progress(0.12 + Math.Min(0.86, 0.86 * WriteMeter.BytesWritten(process) / InstalledSize));
                    if (process.ExitCode != 0)
                        throw new InstallException(Explain(process.ExitCode) + "\n日志：" + log);
                }
                progress(1);
            }
            finally
            {
                TryDeleteTemporary(work);
            }
        }

        private static void Extract(string target, Action<double> progress)
        {
            using (var source = Assembly.GetExecutingAssembly().GetManifestResourceStream(PayloadName))
            using (var sink = File.Create(target))
            {
                var buffer = new byte[1 << 20];
                long done = 0;
                int read;
                while ((read = source.Read(buffer, 0, buffer.Length)) > 0)
                {
                    sink.Write(buffer, 0, read);
                    done += read;
                    progress((double)done / source.Length);
                }
            }
        }

        /// <summary>装完占多少字节，打包时写进来。</summary>
        private static double InstalledSize => double.Parse(Assembly.GetExecutingAssembly()
            .GetCustomAttributes<AssemblyMetadataAttribute>().First(a => a.Key == "InstalledSize").Value);

        private static string Explain(int exitCode)
        {
            switch (exitCode)
            {
                case 4: return "写入文件失败，请检查磁盘空间或换一个位置。";
                case 5: return "没有装完。请关闭墨哺后重试；仍不行就看日志。";
                default: return $"安装没有完成（代码 {exitCode}）。";
            }
        }

        public static void Launch(string dir)
        {
            var exe = Path.Combine(dir, AppExe);
            if (File.Exists(exe))
                Process.Start(new ProcessStartInfo(exe) { UseShellExecute = true, WorkingDirectory = dir });
        }

        /// <summary>目录能不能用；返回 null 表示可以，否则是原因。</summary>
        public static string CheckDirectory(string dir)
        {
            try
            {
                if (string.IsNullOrWhiteSpace(dir) || !Path.IsPathRooted(dir)) return "请选择一个完整的路径";
                var full = Path.GetFullPath(dir);
                if (Path.GetPathRoot(full) == full) return "不能直接装在磁盘根目录";
                // 装进数据目录里，卸载时删数据会连程序一起删，反过来也可能误删文章
                var inside = full.TrimEnd('\\') + "\\";
                if (UserDataDirectories().Any(d => inside.StartsWith(d + "\\", StringComparison.OrdinalIgnoreCase)))
                    return "这里是墨哺存草稿的地方，请换一个位置";
                // 卸载会清理安装目录，不和别的文件混在一起
                if (Directory.Exists(full) && Directory.EnumerateFileSystemEntries(full).Any() &&
                    !File.Exists(Path.Combine(full, AppExe)))
                    return "这个文件夹里已有其他文件，请换一个空文件夹";

                var existing = new DirectoryInfo(full);
                while (existing != null && !existing.Exists) existing = existing.Parent;
                if (existing == null) return "这个位置不存在";
                var probe = Path.Combine(existing.FullName, ".mobwriter-" + Guid.NewGuid().ToString("N"));
                using (File.Create(probe, 1, FileOptions.DeleteOnClose)) { }

                var drive = new DriveInfo(Path.GetPathRoot(full));
                if (drive.AvailableFreeSpace < 500L * 1024 * 1024) return "磁盘剩余空间不足 500 MB";
                return null;
            }
            catch (Exception e) when (e is UnauthorizedAccessException || e is IOException ||
                                      e is ArgumentException || e is NotSupportedException)
            {
                return "没有权限写入这个位置";
            }
        }

        // ── 卸载 ──

        public static void Uninstall(string dir, bool deleteData)
        {
            var uninstaller = Path.Combine(dir, "unins000.exe");
            if (InstalledDir == null && deleteData)
            {
                // 上次卸载完成、数据没删净时点了重试
                DeleteUserData();
                return;
            }
            CloseRunning(dir);
            if (!File.Exists(uninstaller)) throw new InstallException("找不到卸载信息，可能已经卸载过了。");
            using (var process = Process.Start(new ProcessStartInfo(uninstaller, "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART")
            { UseShellExecute = false }))
                process.WaitForExit();
            // 引擎把自己换到临时目录继续跑，原进程先退；等注册表项消失才算完
            for (var i = 0; i < 600 && InstalledDir != null; i++) Thread.Sleep(100);
            if (InstalledDir != null) throw new InstallException("卸载没有完成，请重启电脑后再试。");
            if (deleteData) DeleteUserData();
        }

        // ── 用户数据 ──

        /// <summary>只有这两个目录，路径写死。取不到系统目录时宁可不删。</summary>
        private static IEnumerable<string> UserDataDirectories()
        {
            foreach (var folder in new[] { Environment.SpecialFolder.ApplicationData, Environment.SpecialFolder.LocalApplicationData })
            {
                var root = Environment.GetFolderPath(folder);
                if (!string.IsNullOrEmpty(root) && Path.IsPathRooted(root)) yield return Path.Combine(root, DataFolder);
            }
        }

        private static bool IsLink(FileSystemInfo entry) => (entry.Attributes & FileAttributes.ReparsePoint) != 0;

        /// <summary>这台电脑上的草稿数：%APPDATA%\MobWriter\files\drafts 下的 *.json。</summary>
        public static int CountDrafts()
        {
            var root = Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData);
            if (string.IsNullOrEmpty(root)) return 0;
            try
            {
                return CountJson(new DirectoryInfo(Path.Combine(root, DataFolder, "files", "drafts")));
            }
            catch (Exception e) when (e is IOException || e is UnauthorizedAccessException)
            {
                return 0;
            }
        }

        private static int CountJson(DirectoryInfo directory)
        {
            if (!directory.Exists || IsLink(directory)) return 0;
            var own = directory.EnumerateFiles().Count(f => f.Extension.Equals(".json", StringComparison.OrdinalIgnoreCase));
            return own + directory.EnumerateDirectories().Sum(CountJson);
        }

        private static void DeleteUserData()
        {
            var left = new List<string>();
            foreach (var path in UserDataDirectories())
            {
                try
                {
                    var directory = new DirectoryInfo(path);
                    if (!directory.Exists) continue;
                    // 整个目录是链接或联接时不跟进去删，交给用户处理
                    if (IsLink(directory)) left.Add(path);
                    else DeleteTree(directory);
                }
                catch (Exception e) when (e is IOException || e is UnauthorizedAccessException)
                {
                    left.Add(path);
                }
            }
            if (left.Count > 0) throw new InstallException("应用已卸载，但有数据没删掉，请手动删除：\n" + string.Join("\n", left));
        }

        /// <summary>逐项删除；里面的链接只删链接本身，不碰它指向的文件。</summary>
        private static void DeleteTree(DirectoryInfo directory)
        {
            foreach (var entry in directory.EnumerateFileSystemInfos().ToArray())
            {
                if (entry is DirectoryInfo child && !IsLink(child))
                {
                    DeleteTree(child);
                    continue;
                }
                if (!IsLink(entry) && (entry.Attributes & FileAttributes.ReadOnly) != 0) entry.Attributes = FileAttributes.Normal;
                entry.Delete();
            }
            directory.Delete();
        }

        // ── 关掉正在运行的应用 ──

        private static void CloseRunning(params string[] dirs)
        {
            foreach (var process in Running(dirs))
            {
                // 启动器和它的子进程会一起退，轮到后一个时可能已经没了
                try { process.CloseMainWindow(); }
                catch (InvalidOperationException) { }
            }
            var deadline = DateTime.UtcNow.AddSeconds(5);
            while (DateTime.UtcNow < deadline && Running(dirs).Any()) Thread.Sleep(150);
            foreach (var process in Running(dirs))
            {
                try { process.Kill(); process.WaitForExit(3000); }
                catch (Exception e) when (e is InvalidOperationException || e is System.ComponentModel.Win32Exception) { }
            }
        }

        private static IEnumerable<Process> Running(string[] dirs)
        {
            var roots = dirs.Where(d => !string.IsNullOrEmpty(d)).Select(d => LongPath(d).TrimEnd('\\') + "\\").ToArray();
            return Process.GetProcessesByName(AppName).Where(p =>
            {
                try
                {
                    var path = p.MainModule?.FileName;
                    return path != null && roots.Any(r => LongPath(path).StartsWith(r, StringComparison.OrdinalIgnoreCase));
                }
                catch (Exception e) when (e is System.ComponentModel.Win32Exception || e is InvalidOperationException)
                {
                    return false;
                }
            }).ToArray();
        }

        /// <summary>展开 8.3 短路径（RUNNER~1 这类），两边才能比。</summary>
        private static string LongPath(string path)
        {
            var full = Path.GetFullPath(path);
            var buffer = new StringBuilder(1024);
            var length = GetLongPathName(full, buffer, (uint)buffer.Capacity);
            return length == 0 || length >= buffer.Capacity ? full : buffer.ToString();
        }

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
        private static extern uint GetLongPathName(string path, StringBuilder buffer, uint size);

        /// <summary>只用来清自己建的临时目录，删不掉就留给系统清理。</summary>
        private static void TryDeleteTemporary(string path)
        {
            try { Directory.Delete(path, true); }
            catch (Exception e) when (e is IOException || e is UnauthorizedAccessException) { }
        }
    }
}
