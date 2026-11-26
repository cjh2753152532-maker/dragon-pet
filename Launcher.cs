using System;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Security.Cryptography;
using System.Threading;
using System.Windows.Forms;

static class Launcher {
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
                            entry.ExtractToFile(Path.Combine(root,entry.Name),true);
                        }
                    }
                    var powershell=Path.Combine(Environment.SystemDirectory,@"WindowsPowerShell\v1.0\powershell.exe");
                    string args="-NoProfile -NonInteractive -STA -WindowStyle Hidden -ExecutionPolicy Bypass -File \""+
                        Path.Combine(root,"pet.ps1")+"\"";
                    var info=new ProcessStartInfo(powershell,args) {
                        WorkingDirectory=root,UseShellExecute=false,CreateNoWindow=true
                    };
                    using(var child=Process.Start(info)) {
                        child.WaitForExit();
                        if(child.ExitCode!=0) throw new InvalidOperationException("桌宠进程退出，代码 "+child.ExitCode);
                    }
                }
                return 0;
            } catch(Exception error) {
                MessageBox.Show(error.Message,"桌宠启动失败",MessageBoxButtons.OK,MessageBoxIcon.Error);
                return 1;
            } finally { mutex.ReleaseMutex(); }
        }
    }
}
