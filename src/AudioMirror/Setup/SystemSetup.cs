using System;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Security;
using System.Security.Principal;
using System.Text;
using AudioMirror.Audio;

namespace AudioMirror.Setup;

/// <summary>Things that need administrator rights: the startup task and naming the virtual output.</summary>
public static class SystemSetup
{
    public const string TaskName = "Audio Mirror";

    public static string ExePath => Environment.ProcessPath ?? Path.Combine(AppContext.BaseDirectory, "Audio Mirror.exe");

    public static bool IsElevated()
    {
        using var id = WindowsIdentity.GetCurrent();
        return new WindowsPrincipal(id).IsInRole(WindowsBuiltInRole.Administrator);
    }

    public static string CurrentUser()
    {
        using var id = WindowsIdentity.GetCurrent();
        return id.Name;
    }

    /// <summary>
    /// Runs this exe again with administrator rights (one Windows prompt) to do the setup steps.
    /// Returns false if the user said no at the prompt.
    /// </summary>
    public static bool RunElevated(params string[] args)
    {
        var psi = new ProcessStartInfo(ExePath)
        {
            UseShellExecute = true,
            Verb = "runas",
            Arguments = string.Join(" ", args.Select(Quote)),
        };
        try
        {
            using var p = Process.Start(psi);
            if (p is null) return false;
            p.WaitForExit(60_000);
            return p.HasExited && p.ExitCode == 0;
        }
        catch (Win32Exception) { return false; } // the prompt was declined
    }

    private static string Quote(string a) => a.Length > 0 && !a.Any(c => c is ' ' or '"' or '\t') ? a : "\"" + a.Replace("\"", "\\\"") + "\"";

    /// <summary>
    /// Runs Audio Mirror at every sign-in, with administrator rights (no prompt) so it can keep
    /// the virtual output named "Audio Mirror", and at normal priority (the Task Scheduler default
    /// is below normal, which is bad for audio).
    /// </summary>
    public static void InstallStartupTask(string user)
    {
        string xml = $"""
            <?xml version="1.0" encoding="UTF-16"?>
            <Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
              <RegistrationInfo>
                <Description>Starts Audio Mirror when you sign in.</Description>
              </RegistrationInfo>
              <Triggers>
                <LogonTrigger>
                  <Enabled>true</Enabled>
                  <UserId>{SecurityElement.Escape(user)}</UserId>
                </LogonTrigger>
              </Triggers>
              <Principals>
                <Principal id="Author">
                  <UserId>{SecurityElement.Escape(user)}</UserId>
                  <LogonType>InteractiveToken</LogonType>
                  <RunLevel>HighestAvailable</RunLevel>
                </Principal>
              </Principals>
              <Settings>
                <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
                <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>
                <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>
                <AllowHardTerminate>true</AllowHardTerminate>
                <StartWhenAvailable>true</StartWhenAvailable>
                <RunOnlyIfNetworkAvailable>false</RunOnlyIfNetworkAvailable>
                <IdleSettings>
                  <StopOnIdleEnd>false</StopOnIdleEnd>
                  <RestartOnIdle>false</RestartOnIdle>
                </IdleSettings>
                <AllowStartOnDemand>true</AllowStartOnDemand>
                <Enabled>true</Enabled>
                <Hidden>false</Hidden>
                <RunOnlyIfIdle>false</RunOnlyIfIdle>
                <WakeToRun>false</WakeToRun>
                <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>
                <Priority>4</Priority>
                <RestartOnFailure>
                  <Interval>PT1M</Interval>
                  <Count>3</Count>
                </RestartOnFailure>
              </Settings>
              <Actions Context="Author">
                <Exec>
                  <Command>{SecurityElement.Escape(ExePath)}</Command>
                  <Arguments>--background</Arguments>
                  <WorkingDirectory>{SecurityElement.Escape(Path.GetDirectoryName(ExePath)!)}</WorkingDirectory>
                </Exec>
              </Actions>
            </Task>
            """;
        string file = Path.Combine(Path.GetTempPath(), "AudioMirrorTask.xml");
        File.WriteAllText(file, xml, Encoding.Unicode);
        try
        {
            RunSchtasks($"/Create /TN \"{TaskName}\" /XML \"{file}\" /F");
        }
        finally { File.Delete(file); }
    }

    public static void RemoveStartupTask()
    {
        try { RunSchtasks($"/Delete /TN \"{TaskName}\" /F"); } catch (InvalidOperationException) { }
    }

    public static bool StartupTaskExists()
    {
        try
        {
            RunSchtasks($"/Query /TN \"{TaskName}\"");
            return true;
        }
        catch (InvalidOperationException) { return false; }
    }

    private static void RunSchtasks(string args)
    {
        var psi = new ProcessStartInfo("schtasks.exe", args)
        {
            CreateNoWindow = true,
            UseShellExecute = false,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
        };
        using var p = Process.Start(psi)!;
        string err = p.StandardError.ReadToEnd();
        p.StandardOutput.ReadToEnd();
        p.WaitForExit();
        if (p.ExitCode != 0) throw new InvalidOperationException(err.Trim());
    }

    /// <summary>
    /// Runs in the elevated copy started by <see cref="RunElevated"/>. Returns the process exit code.
    /// Arguments: --setup "virtual device id" "name" "DOMAIN\user" [startup|nostartup]
    /// </summary>
    public static int RunElevatedSetup(string[] args)
    {
        try
        {
            string deviceId = args[1], name = args[2], user = args[3];
            bool startup = args.Length < 5 || args[4] != "nostartup";
            int code = 0;
            if (!Devices.Rename(deviceId, name, out _)) code = 2;
            if (startup) InstallStartupTask(user);
            else RemoveStartupTask();
            return code;
        }
        catch (Exception)
        {
            return 1;
        }
    }
}
