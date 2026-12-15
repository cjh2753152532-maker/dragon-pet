using System;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.IO.Compression;
using System.Reflection;
using System.Security.Cryptography;
using System.Threading;
using System.Windows.Forms;

static class Launcher {
    // Only the pet belongs to the job. Apps opened by the pet may outlive it.
    [DllImport("kernel32.dll")] static extern IntPtr CreateJobObject(IntPtr attributes, string name);
    [DllImport("kernel32.dll")] static extern bool SetInformationJobObject(IntPtr job, int kind, IntPtr data, uint length);
    [DllImport("kernel32.dll")] static extern bool AssignProcessToJobObject(IntPtr job, IntPtr process);
    [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr handle);

    static IntPtr ProtectChild(Process child) {
        var job = CreateJobObject(IntPtr.Zero, null);
        if (job == IntPtr.Zero) return IntPtr.Zero;
        // JOBOBJECT_EXTENDED_LIMIT_INFORMATION, LimitFlags at offset 16.
        var limits = new byte[IntPtr.Size == 8 ? 144 : 112];
        const int KillOnClose = 0x2000, SilentBreakaway = 0x1000;
        BitConverter.GetBytes(KillOnClose | SilentBreakaway).CopyTo(limits, 16);
        var pin = GCHandle.Alloc(limits, GCHandleType.Pinned);
        try {
            if (SetInformationJobObject(job, 9, pin.AddrOfPinnedObject(), (uint)limits.Length)
                && AssignProcessToJobObject(job, child.Handle)) return job;
        } finally { pin.Free(); }
        CloseHandle(job);
        return IntPtr.Zero; // Keep the script's parent check on restricted hosts.
    }
    [STAThread]
    static int Main() {
        using(var mutex=new Mutex(false,@"Local\DragonDesktopPet")) {
            bool owns;
            try { owns=mutex.WaitOne(0); }
            catch(AbandonedMutexException) { owns=true; }
            if(!owns) return 0;
            try {
                using(var payload=Assembly.GetExecutingAssembly().GetManifestResourceStream("PetPayload"))
                using(var sha=SHA256.Create()) {
                    var version=BitConverter.ToString(sha.ComputeHash(payload)).Replace("-","").Substring(0,20);
                    var root=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"DragonDesktopPet",version);
                    Directory.CreateDirectory(root);
                    payload.Position=0;
                    using(var zip=new ZipArchive(payload,ZipArchiveMode.Read)) {
                        foreach(var entry in zip.Entries) {
                            if(entry.Name!=entry.FullName || String.IsNullOrEmpty(entry.Name))
                                throw new InvalidDataException("Unexpected resource path.");
                            var destination = Path.Combine(root, entry.Name);
                            if (File.Exists(destination) && new FileInfo(destination).Length == entry.Length)
                                continue;

                            // Publish only complete files. A forced exit may leave a temporary
                            // file, but the next launch will never treat it as a cached asset.
                            var temporary = destination + "." + Guid.NewGuid().ToString("N") + ".tmp";
                            try {
                                entry.ExtractToFile(temporary, false);
                                if (File.Exists(destination))
                                    File.Replace(temporary, destination, null);
                                else
                                    File.Move(temporary, destination);
                            } finally {
                                if (File.Exists(temporary)) File.Delete(temporary);
                            }
                        }
                    }
                    var powershell=Path.Combine(Environment.SystemDirectory,@"WindowsPowerShell\v1.0\powershell.exe");
                    string args="-NoProfile -NonInteractive -STA -WindowStyle Hidden -ExecutionPolicy Bypass -File \""+
                        Path.Combine(root,"pet.ps1")+"\" -LauncherPid "+Process.GetCurrentProcess().Id;
                    var info=new ProcessStartInfo(powershell,args) {
                        WorkingDirectory=root,UseShellExecute=false,CreateNoWindow=true
                    };
                    using(var closing = new EventWaitHandle(false, EventResetMode.ManualReset,
                        @"Local\DragonPetClosing-" + Process.GetCurrentProcess().Id))
                    using(var child=Process.Start(info)) {
                        var job = ProtectChild(child);
                        try {
                            while (!child.WaitForExit(250)) {
                                if (!closing.WaitOne(0)) continue;
                                if (!child.WaitForExit(8000)) {
                                    try { child.Kill(); } catch (InvalidOperationException) {}
                                    child.WaitForExit();
                                }
                                return 0;
                            }
                            if(child.ExitCode!=0 && !closing.WaitOne(0))
                                throw new InvalidOperationException("桌宠进程退出，代码 "+child.ExitCode);
                        } finally {
                            if (job != IntPtr.Zero) CloseHandle(job);
                        }
                    }
                }
                return 0;
            } catch(Exception error) {
                mutex.ReleaseMutex(); owns=false; MessageBox.Show(error.Message,"桌宠启动失败",MessageBoxButtons.OK,MessageBoxIcon.Error);
                return 1;
            } finally { if (owns) mutex.ReleaseMutex(); }
        }
    }
}
