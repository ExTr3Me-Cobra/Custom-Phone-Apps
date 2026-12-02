# PC runner: known gaps for the Friday review (draft written at low effort)

Nothing here has run on Windows yet. Check each against DESIGN.md before the owner runs anything.

- Install-Runner.ps1: secedit editing of deny-logon rights; LRBox profile creation via the first
  S4U run (does S4U create a profile? may need `CreateProfile` P/Invoke); admin-owned profile root
  vs ProfSvc / WSL registration; `-LocalUser` SDDL firewall rules for outbound; whether
  `Set-NetFirewallHyperVVMSetting` exists on this build; LRBox needs write on
  `C:\LabelRescueRunner\jobs\selftest.txt` only (not granted yet); task SD string; pinned rootfs
  URL + SHA; install-time verification list is only partly implemented (seal self-test + audit).
- BoxRun.ps1: bundle read into one array (2 GB .NET limit; stream in chunks); `Run-Wsl` argument
  quoting; WSL under S4U untested; Identification-level pipe client; cleanup of $Dir.
- Helper.ps1 (fixed since the draft: audit mode via `audit_mode.txt`; photos read from git straight
  into memory; LRBox write grant on selftest.txt): git safe flags and askpass; results commit signing with ssh key (Windows OpenSSH
  ssh-keygen path for gpg.ssh.program); main loop rate limit; WaitForConnectionAsync exists on
  .NET Framework 4.6+; jobs repo history (each id once even if re-added).
- Audit.ps1: process kill only between jobs; Run-key check; registry allowlist details; it reads
  the nonce from LRHelper's folder (fine) and writes the SYSTEM-owned flag.
- Tray / Stop button: not written yet (owner can disable the Helper task meanwhile).
- rootfs: Canonical cloud-image GPG key fingerprint to verify; Gradle SHA input; JDK 21 path link;
  dependency cache completeness for --offline (run :mltools:test once offline in CI); size.
- box: seal-test needs bash (/dev/tcp); run-job.sh job.env quoting of LR_GRADLE_ARGS; ToolBenchTest
  expects ../build/ppocr (symlinked) and ../models (in the source tree).
- cloud/pcjob.py: allowed_signers bootstrap (from installer output).
- Fresh-agent security review of the whole folder at a tagged commit before install.
- Box image: built by `.github/workflows/pc-runner-rootfs.yml` ([build rootfs]); pin its release URL and
  SHA-256 in Install-Runner.ps1 ($RootfsUrl, $RootfsSha) once it succeeds.
- PowerShell syntax check couldn't run in the cloud session (installing pwsh was blocked): parse every
  .ps1 in the review (e.g. on the PC: `[System.Management.Automation.Language.Parser]::ParseFile`).
- `get-installer.ps1` (named in OWNER-STEPS.md) is not written yet: a small bootstrap that downloads `windows/*.ps1` at the reviewed commit, checks each SHA-256 against values pinned in it, then runs Install-Runner.ps1.
