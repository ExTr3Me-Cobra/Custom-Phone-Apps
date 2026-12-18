# PC Test Runner: design v6 (final candidate). Windows 11 Home, WSL2 (Hyper-V) box.

= v4 + all round-4 fixes; VirtualBox (v5) rejected (weaker hypervisor boundary, needs constant
patching, adds a host LPE driver). Constraints C1-C3 and the v4 clarifications stand.

## Accounts and privileged parts
- **LRHelper** (standard, deny interactive/RDP logon): token, age identity, results SSH key (DPAPI);
  git, job parsing, photo decryption in memory. Never runs WSL. Pipe **server**.
- **LRBox** (standard, deny interactive/RDP logon, no secrets, firewall blocks its SID): runs WSL.
  Its profile root is **admin-owned**; LRBox has **Modify** on it (Windows signs an account in to a
  temporary profile when it can't write its root: Windows test, Dec 5), never Full control: no
  DELETE_CHILD, permissions or ownership, so `.wslconfig` (admin-owned, protected, read-only to LRBox)
  can't be deleted/replaced. Because LRBox can add files there, the audit fails on any `*.man`
  (mandatory-profile hive, loaded instead of NTUSER.DAT) and on any root entry not in the starting
  point. Pipe **client**.
- **Tasks**: `LRBox-Run` (S4U as LRBox, Run right for LRHelper only, no args, one instance, waits for
  cleanup) does the job; `LRBox-Reset` (S4U as LRBox, fixed script) does every destructive cleanup
  **with LRBox's own token**: `wsl --shutdown`, `wsl --unregister`, delete its own VHDX/temp files.
  `LRAudit` (SYSTEM): **verify only, no file operations, no impersonation, no hive loading**:
  kills LRBox processes by SID, opens `.wslconfig` with `FILE_FLAG_OPEN_REPARSE_POINT` and checks
  hash/owner/ACL, checks the profile-root ACL, Hyper-V-for-WSL firewall settings, LRBox firewall
  rules, outbound-445 block, WebClient disabled, `schtasks /query` for LRBox-owned tasks, Run keys
  (read as data), no running WSL VM between jobs; writes pass/fail to a SYSTEM-owned flag file that
  LRHelper can read. Any failure = runner unsafe until reinstall (fail closed). If the account or
  profile ever needs recreating, that's the installer's job (admin, owner-run), not a scheduled task.
- **Pipe**: LRHelper creates it with `FILE_FLAG_FIRST_PIPE_INSTANCE` and an ACL for the two SIDs
  **before** triggering `LRBox-Run`; checks the client's process token SID
  (`GetNamedPipeClientProcessId` + token); LRBox connects with Identification-level SQOS; framing is
  length-prefixed with caps; messages from LRBox are parsed only as the fixed result-line formats.

## Box (per job, fresh utility VM)
- `wsl --shutdown` before import and after unregister; `wsl --list --running` must be empty.
- `.wslconfig`: `networkingMode=none` required, `dnsTunneling=false`, `autoProxy=false`,
  `guiApplications=false`, `nestedVirtualization=false`, `swap=0`, memory/CPU caps,
  `defaultVhdSize` capped; host-side WSL policy keys set where supported; Hyper-V-for-WSL firewall
  block in/out; system-wide: outbound 139/445 blocked, WebClient disabled.
- Rootfs: built once at install and on refresh by the **installer step** in an admin-owned staging
  folder that never runs job code (Ubuntu minimal verified against Canonical's GPG SHA256SUMS,
  version must not go backwards, setuid/setcap stripped, no sudo/polkit, JDK+Gradle pinned);
  stored admin-owned RO with its hash; `LRBox-Run` checks the hash before each import. Refresh
  happens when the owner runs the reviewed updater (rare), not by a scheduled task.
- In the box: `/etc/wsl.conf` interop/automount off (guest-side, not relied on); photos only in tmpfs;
  build as `builder` under bubblewrap (`--unshare-all --new-session --die-with-parent`,
  no_new_privs) with a seccomp filter from a vetted base (Flatpak/Docker default) plus deny
  `AF_VSOCK` sockets, the mount API (`mount`, `fsopen`, `fsconfig`, `fsmount`, `move_mount`,
  `open_tree`, `mount_setattr`, `pivot_root`), `bpf`, `userfaultfd`, `io_uring_*`, `keyctl`,
  `add_key`, `request_key`, `perf_event_open`, `ptrace`, `unshare`, namespace flags on `clone`,
  `clone3` -> ENOSYS, `init_module`/`finit_module`/`kexec_*`, `open_by_handle_at`, `socketcall`;
  non-native architectures killed. `/run/WSL`, `/init`, `/mnt`, `/proc/sys` hidden. Output to
  /dev/null except `result.txt`.
- Seal self-test each job before photos (as in v4, incl. vsock probes from inside bubblewrap) plus
  `LRAudit` passing. All `wsl.exe` calls `--exec`, absolute paths, clean env, timeouts, capped output,
  raw `BaseStream` copies.

## Install / update / owner
- Installer and helper source reviewed by a fresh session (no untrusted input) at a tagged commit;
  installer prints its SHA-256. Install-time verification list (S4U + WSL; `networkingMode=none`
  honoured; drvfs mount fails as builder, and **root's** interop/drvfs reach recorded; vsock;
  shutdown kills the VM; VHDX cap; photo bytes identical; timeouts fail closed; reparse-safe ACLs;
  pipe first-instance + SID check; seccomp blocks i386/x32; Device Encryption status). Runner stays
  off if any required item fails.
- `wsl --update` weekly via a SYSTEM task (Microsoft-signed packages only, no parsing of job data).
- Tray: helper-generated ASCII only, jobs as counters, only a **Stop** button.

## Accepted residual risks
- Hostile code can fake its own job's numbers.
- Hyper-V / WSL-service 0-days (kept patched).
- After a guest->LRBox escape: DNS via Dnscache remains a slow leak path for that job's photos;
  `LRAudit` catches persistence attempts it can see.
- The agent's own plaintext copies (pre-existing, outside the runner).

## Final-round additions (v7)
- LRAudit, while LRBox-Run holds LRBox's hive loaded and before any photo is sent, checks
  `HKU\<LRBoxSID>` against an allowlist (no subkeys under `Software\Classes`, `Environment` only
  TEMP/TMP, no new values under `Software\Microsoft\Windows\CurrentVersion`) and LRBox's writable
  folders (only the WSL distro folder and its temp files); fail closed.
- LRBox scripts run `powershell -NoProfile` and `wsl.exe` by absolute path (never an alias).
- LRBox-Run refuses unless `%USERPROFILE%` is the expected path (not a TEMP profile) and WSL reports
  the expected memory/CPU caps.
- Pass flag: LRHelper writes a per-job nonce; LRAudit echoes nonce + timestamp; must match.
- The weekly `wsl --update` task records the new expected WSL version in a SYSTEM-owned file.
- LRAudit checks LRBox has no registered distros (Lxss) and no leftover VHDX between jobs.
- LRAudit cancels and fails on any BITS job owned by LRBox (`Get-BitsTransfer -AllUsers`).
- Scheduled tasks audited through COM `ITaskService` by principal SID, not by parsing text.
- Accepted at install (owner signs off): root inside the box may be able to run Windows programs as
  LRBox (recorded by the install test); a host-side WSL policy disabling interop is required if
  the installed WSL offers one.
- Secrets (token, age identity, SSH key) are files ACL'd to LRHelper + Administrators only (DPAPI may
  be unavailable to S4U logons; verified at install), covered by Device Encryption where available.

## v8 (Dec 5): real work on the PC (owner's decision: training, benchmarks and photo tests run here)
- Job kinds (Helper.ps1 `$Kinds`, each with its private data, allowed returned files and time limit):
  `core-test`, `phone-like`, `bench` (ToolBench on photos), `real-regions` (region samples from
  photos), `photo-test` (StageTimingTest / FrameValueTest / RealCropsTest only), `digits-cv`,
  `train` (digit/region/restore models), `train-regions-real`. Params validated by fixed regexes and
  ranges; unknown keys refused; each job id runs once; 50 jobs a day (6 until Dec 6; the owner found 6 too few).
- Returned files: a flat tar (<= 64 files, 64 MB each, 256 MB total) whose names must match the kind's
  pattern (model files, REPORT.md, decision.json, regions_real.lrd, txt/csv/json); pushed signed to
  results/<id>/ next to results/<id>.txt.
- Private data in the box only in tmpfs (/dev/shm/lr/private, bind-mounted read-only into the sandbox);
  photo names replaced by numbers; the box image carries Python 3.12 + hash-locked TensorFlow wheels,
  the fonts the generators use, and an offline-proven Gradle cache (CI runs core tests, a dataset,
  ModelsTest and a one-epoch training inside the sandbox with no network before publishing it).
- Pipe identity: the client sends a hello first; the helper identifies it by
  ImpersonateNamedPipeClient + the thread token's user SID (Identification level), not by process id.
- **Accepted risk (new):** job code comes from the owner's public branch at a commit Claude names, so a
  bad commit there could hide photo content in a returned model file or text. Mitigations: only the
  `claude/label-rescue-app` branch, only kinds with fixed file-name patterns and size caps, results go
  only to the private results repo; Claude never submits jobs from commits it hasn't read.
- Feasibility probe (`windows/Probe-Wsl.ps1`): a 2-minute, self-cleaning owner test before install
  (S4U + WSL with an admin-owned profile and locked `.wslconfig`, only `lo` inside, pipe identity, and a
  syntax parse of every runner script).

## v9 (Dec 5): fixes from the fresh-agent red-team review
- **Git content can't run anything or get a key.** Every git call drops Git LFS (Git for Windows
  turns it on system-wide: a repo could name its own LFS server and get credentials), hooks,
  fsmonitor, attributes files, non-https protocols. Results are committed with plumbing in a bare
  mirror (read-tree / hash-object / update-index / write-tree / commit-tree -S): nothing from any repo
  is checked out on the PC. `askpass.sh` answers only the exact prompts for our three repo URLs
  (credential.useHttpPath), so a key never goes to another host or repo.
- **Two keys:** read-only for jobs + photos, read/write for results only.
- **Install chain pinned end to end:** the owner's line fetches get-installer.ps1 from a commit and
  checks its SHA-256 itself; get-installer checks every file in memory and writes it straight into the
  admin-only install folder (no user-writable temp folder); C:\LabelRescueRunner and
  C:\ProgramData\LabelRescueRunner are reused only if Administrators/SYSTEM own them.
- **Commit floor:** jobs may only use the reviewed commit or its descendants (Flags\floor.txt).
- **Results can't be planted:** the signed results/<id>.txt lists FILE <name> <sha256> for each
  returned file; pcjob.py reads the text and files from that signed commit's own tree, accepts exactly
  the listed set (plain files, matching hashes), and refuses if the text was changed later.
  Publish refuses if results/<id> already exists.
- **Audit:** in "job" mode any LRBox process fails it; LRBox's registry is read offline when not
  loaded (reg load of NTUSER.DAT / UsrClass.dat under a temporary name): Environment allowlist, no
  per-user COM classes, no registered WSL distros; no leftover box disk; no PowerShell user-module
  folders (every runner script also pins PSModulePath to Windows' own). A WSL version change is
  accepted only from a Microsoft-signed wsl.exe.
- **Seal test proves itself:** the sandbox must start (positive control) before the "can't reach X
  from the sandbox" checks count; TCP probes use bash's /dev/tcp (checked against a refused loopback
  port); network = no interface but lo up, no routes (WSL's kernel always lists idle bond0/dummy0/
  sit0/tunl0). The CI offline proof runs the image as the root of an outer bubblewrap (not chroot,
  which forbids user namespaces) and the job sandbox inside it.
- Smaller: Windows device names refused as returned files, case collisions refused; blob sizes checked
  before reading; result/files scripts don't follow planted links; tar list NUL-separated; bundle
  streamed pipe -> wsl stdin (never held twice); per-kind time limits sent to BoxRun; BoxRun connects
  first, then imports and seal-tests; back-to-back jobs wait for BoxReset and the between-jobs audit;
  PS 5.1 native stderr never turned into exceptions; tasks addressed by -TaskPath.
- **Not implemented (claims above that don't hold):** age encryption of photos (the photos repo is
  mirrored on the PC as plain git objects, readable by LRHelper and administrators: owner to accept);
  DPAPI; the tray/Stop button; the install-time items "VHDX cap, seccomp blocks i386/x32, photo bytes
  identical, root's interop reach". vsock and drvfs (/mnt/c) are checked by the seal test as builder.
- **Owner to accept:** `real-regions` returns regions_real.lrd (downscaled whole-label images) to the
  private results repo, as this cloud session already keeps it in the private photos repo; a failed
  job's log tail (private results repo) may show label text.

## Owner's install decisions (Dec 5)
- Photos mirrored on the PC (inside the admin-only state folder): OK.
- A copy of everything on the PC and in the private repo: each job's result text and returned files go
  to labelrescue-results AND to `C:\LabelRescueRunner\results\<id>` (the installing account gets read
  access there, and list-only on the state folder itself).
- real-regions returns regions_real.lrd to the private results repo: OK.
- Failed-job log tails (may hold label text): kept, since they're how failures get diagnosed; they only
  go to the private results repo and the PC copy.

## Probe findings on the owner's PC (Dec 5, Windows 11 Home 26300, Avast + Defender)
- secedit silently didn't grant "log on as a batch job": account rights now go through the LSA API
  (LsaAddAccountRights) and are read back.
- Windows 11 Home refuses S4U (password-less) tasks for other accounts (PowerShell, COM and schtasks
  all "Access is denied"); a task with a stored password works. The runner accounts' tasks now use a
  fresh random password per install (never shown or written to disk; Windows keeps it with the task).
  Deny-interactive/remote-logon rights still apply; LRBox stays firewalled per account.
- Windows' ssh-keygen gives the key's creator an explicit ACL entry and refuses keys other accounts
  can read: key and token files now get an exact ACL (Admins, SYSTEM, the reading account; owner Admins).
- Module commands (ScheduledTasks, NetSecurity) ignore $ErrorActionPreference: every script sets
  $PSDefaultParameterValues "*:ErrorAction" = "Stop".
- `R` is a built-in alias (Invoke-History) and wins over a function of that name.

## Uninstall
`windows/Uninstall-Runner.ps1` (fingerprint-checked line from Claude) removes the tasks, accounts (rights,
profiles with the box's WSL disk), firewall rules and folders, restores the WSL firewall setting and the
WebClient service from `C:\ProgramData\LabelRescueRunner\before.txt` (saved by the first install),
copies job results to Documents\LabelRescue runner results first, and asks before removing Git (only if
the installer added it) and WSL. After it: delete the two GitHub tokens; remove the runner's line from
`cloud/allowed_signers`.

## Windows test (Dec 5) and what it changed
`.github/workflows/pc-runner-windows.yml` runs `ci/ci-test.ps1` on GitHub's Windows Server 2025 and 2022
(PowerShell 5.1, no WSL): the probe twice (stored-password tasks), install fresh + reinstall in
`-CiTest` mode, the runner accounts doing their real work through their real tasks (`ci/ci-helper.ps1`,
`ci/ci-boxrun.ps1`: signing, pipe identity, task rights, file rights, attacks the audit must catch), the
audit, the uninstaller twice. It must pass before the owner gets a new line to paste. Found and fixed:
- The probe's account script overwrote its output-file variable (the "signing failed" on the owner's PC).
- New accounts' registry differs by PC: the audit compares LRBox's environment, per-user classes
  (except Local Settings), Command Processor, User Shell Folders (value kinds included) and profile-root
  entries with a starting point recorded by the first audit after the installer creates the profile.
- LRBox's root grant never removed Windows' own Full-control entry; read-only gave a TEMP profile: Modify.
- Windows keeps a profile loaded after a stored-password task ran as the account (lsass keeps the logon;
  `reg unload` is refused even for administrators). Accounts are removed at once; their LR* profile
  folders (and the real folder behind a TEMP profile, `ProfileList\<SID>.bak`) by a one-time SYSTEM task
  `\LabelRescueCleanup\Profile-<SID>` at the next restart (rmdir first: links inside aren't followed),
  which then deletes itself (expires after 60 days).
- Audit also fails on tasks Windows' task store holds that SYSTEM can't list (a hidden self-made task).
  The uninstaller removes any task running as a runner account and reports hidden ones.
- Second fresh check (Dec 5): hidden-task scan goes by error code (only "file/path not found" is a stale
  entry; anything else, in any language, is hidden); the uninstaller never deletes a hidden task whose
  name has wildcard characters (Unregister-ScheduledTask would read it as a pattern) and reports it;
  folder removal falls back to backup rights (robocopy /B, links skipped) for files locked against
  administrators; re-runs find runner profiles whose account is gone (ProfileList by folder name) and
  runner folders Windows no longer lists; between jobs the audit allows 30 s for LRBox's processes to
  exit; the probe reports any task the audit couldn't open on the owner's PC before the install.
  The registry/profile-root starting point is re-recorded only by uninstall + reinstall (if a Windows
  feature update ever changes LRBox's environment or shell folders, the audit says what changed).

## Seal findings accepted by the owner (Dec 6)
On the owner's PC (Windows 11 Home 26300, WSL 3.0.5) the box's seal self-test printed two failures
for the **outer** box layer (the `builder` user, outside bubblewrap):
- `SEAL FAIL vsock to host`: builder could open a vsock connection to the host (CID 2).
- `SEAL FAIL binfmt interop`: `/proc/sys/fs/binfmt_misc/WSLInterop` exists although wsl.conf turns
  interop off. Microsoft documents no WSL policy or .wslconfig switch that removes either.

Inside the sandbox where job code runs, every check passed (no vsock, no interop, no /run/WSL, no
network). Exploiting the gap needs hostile job code (jobs run only reviewed commits of the owner's
branch), then a bubblewrap/kernel escape, and even then it reaches only the LRBox account (no network,
no admin, audited between jobs). **The owner accepted this risk on Dec 6** to get the runner working.
BoxRun.ps1 accepts exactly those two lines; any other failure line keeps the runner off, and the
sandbox-level vsock/interop checks stay mandatory. The self-test file shows them as
"(accepted by owner)" followed by SEAL OK.

**To do (follow-up update):** close both at the outer layer: run every outer box process under the
no-vsock seccomp filter, hide `/init` and `/run/WSL`, replace the presence checks with capability tests
(which vsock port answers; a harmless test .exe must fail to start), new box image, fresh-agent review
of the change only, Windows test, re-pin. Then remove the acceptance list from BoxRun.ps1.

Also fixed: Server 2025 keeps the WSL Hyper-V firewall setting after Remove-NetFirewallHyperVVMSetting;
the uninstaller then sets it to NotConfigured (as if never set) and the Windows test accepts either.

## v10 plan ("fix B", Dec 6): close the accepted seal findings, live view, less overhead
Owner's asks: close the two accepted findings, GPU fully off, a live view of what a job is doing (per job
kind, always dark, CPU/memory/GPU rings for VmmemWSL), faster per-job overhead, long jobs keep what they
did, small jobs first. One reinstall at the end. Parts, each tested by the Windows test before re-pinning:
1. **Timeouts keep partial results.** BoxRun: when run-job.sh hits the job's hour limit, the box is
   still read (result.sh, files.sh) before it is thrown away; the result says TIMED OUT. Tests already
   rewrite their report after each label, so the work done so far comes back (the Dec 6 8-hour timing
   job returned nothing). The Helper treats it as a failed job with its text.
2. **GPU off for real:** `.wslconfig` gpuSupport=false; seal check: no /dev/dxg, no /usr/lib/wsl.
3. **Outer layer closed** (then the acceptance list in BoxRun is removed):
   - binfmt: a root step after import (`wsl -u root --exec /opt/lr/harden.sh`) unregisters WSLInterop
     (`echo -1 > .../WSLInterop`) and hides /run/WSL from builder (mode 0700 root), before any builder
     process starts; seal-test checks both from builder.
   - vsock: every builder process BoxRun starts goes through /opt/lr/novsock (a tiny launcher installing
     a seccomp filter that refuses socket(AF_VSOCK) and socketpair for it, then exec); seal-test runs under
     it and checks vsock-probe fails. (WSL's own init keeps its channel; nothing of ours can open one.)
   - Capability tests: builder has no capabilities (CapEff 0), cannot remount, cannot reach /init's fds.
4. **Live view (one way, box -> dashboard):** jobs write small files to /dev/shm/lr/out/live/: `live.txt`
   (key=value lines: kind, step, label n/N, labels done with right/wrong/time, epoch curves, fold grid)
   and up to 32 images `*.pgm` (P5 grayscale, <= 512x512: current label photo scaled down, crops, crop
   wall). BoxRun polls every 2 s with /opt/lr/live.sh (tar of regular files only, <= 4 MB, no links) and
   unpacks to C:\LabelRescueRunner\status\live\ (LRBox write, owner read). Dashboard.ps1 parses only
   `key=value` ASCII and PGM headers it checks itself (no image libraries, no HTML), so a hostile job can
   only show wrong pictures. Photos shown stay on the PC (the live folder is wiped after each job).
   Producers: mltools LiveFeed (photo tests, bench, phone-like, core tests via a JUnit listener),
   train_digits.py / cv_digits.py (epoch curves, crop wall, fold grid), train_regions.py (heat map).
5. **Dashboard:** always dark; per-kind layout and accent colour (mockups sent Dec 6); three rings from
   performance counters for the vmmemWSL process (CPU %, private working set, GPU engine use = "off").
6. **Overhead:** setuid/capability scan moved to image build + install verification (the image hash is
   checked every job, so a per-job `find /` adds nothing); one audit per job (after); per-step times in
   the log. Small jobs first: core-test, phone-like, photo-test with scale < 1 before long kinds.
7. New box image ([build rootfs]), Install-Runner pins it, fresh-agent review of the change only,
   Windows test, re-pin, one reinstall line for the owner.
8. **Owner's speed picks (Dec 6), at GitHub's level of safety:** (a) jobs of the same commit share one
   box (up to 12 and 12 job-hours; Report Card photo tests count 1 h, its speed test 2 h, so a whole
   Report Card shares one box, build and audit; like the steps of one GitHub job): receive.sh wipes the
   job folder and the in-memory folders before each, except that a job with byte-identical code keeps
   Gradle's build folders (classes, kotlin, resources, tmp, libs, generated; never links, test results
   or reports) and Gradle's caches, so it doesn't rebuild, the sandbox's processes end with each job; one audit after the box. A job that
   fails after reaching the box ends the batch; the rest stay queued for a fresh box. (b) Faster start:
   the installer unpacks the pinned image once into lr-box.vhdx (as administrator, never started,
   admin-owned, hash in vhdx.sha256); BoxRun checks the hash, copies it and imports in place; falls
   back to unpacking the image. (c) The before-box audit is skipped when the after-box audit passed and
   nothing ran since. Kept: no network, no GPU, sealing, wipe, after-box audit.
9. **Any photo test (Dec 6, Claude's call, owner: "do what you think is best"):** photo-test accepts any
   test class name (`^[A-Z][A-Za-z0-9]{1,48}Test$`) instead of three named classes. The list never
   protected anything (a commit can change what an allowed test does); the sealed box does, as on
   GitHub. New experiments no longer need a runner change, Windows test and reinstall.
10. **Fresh-agent review (Dec 6) and fixes:** (1) harden + quick seal before every job of a batch (the
    distro can restart between jobs and WSL re-opens what harden closed); the live poll never shuts the
    VM down, a failed poll only stops polling; live.sh reads each file with a 5 s limit and a fixed
    length. (2) The installer stops every runner-account process, removes the live folder whole (links
    as links) and makes it again with its ACL in one step, checked (no emptying or icacls on a folder
    LRBox can change). (3) The dashboard reads live files through a no-link handle whose final path
    must be inside the live folder, capped, and decodes pictures in compiled code. (4) At most 12
    job-hours per batch (BoxRun's task limit is 14 h). (5) Live files written only when changed, under a
    dot-name and swapped in whole. (6) A reused audit expires after 10 minutes. (7) Model files only from
    finished, successful runs; pcjob.py saves no files of a failed or timed-out job. (8) BoxReset also
    empties the live folder. (10) novsock also blocks io_uring. Not testable in CI (no WSL): the vhdx
    fast start, harden/novsock in a real box, batching (finding 9): first real run on the owner's PC,
    with the 984e670 install line as the rollback.

## v11 (Dec 15): live text status for Claude, per-scan cut-off
Owner (Dec 15): "add whatever you think is best to the runner so that you can manage it better, without
compromising safety too much".
1. **Status frames over the existing pipe.** After each live poll BoxRun takes live.txt's title/step/progress
   lines and the test's own `status.txt` (written by ScanWatch every 15 s: scans written/ended, the scans now
   running with their seconds, scans cut off) and, at most once every 55 s and only when it changed, sends it
   to the Helper as a frame with a negative length (-(1+N), N <= 4096; the result frame's length is >= 0).
   A failed send turns status off for the job, never the polls or the stop check. The Helper never reads an
   LRBox-writable file for this (link tricks could leak the signing key); the pipe is the only channel.
2. **Signed status branch.** Once a minute while it waits for the result (and once after each result), the
   Helper publishes `status.txt`: its own lines (STATE, UPDATED, JOB, KIND/test, STARTED) and the box's text,
   printable ASCII only, at most 40 lines of 200 characters, each prefixed "| ". One commit with no parent,
   message "status", tree = status.txt only, signed with the results key, force-pushed to the results repo's
   `status` branch (stalled push gives up after ~20 s). `pcjob.py status [--watch N]` fetches it, checks the
   signature against the public allowed_signers, no parent, the single file and the message, and prints it
   with its age. Results are read only from main paths (`pcjob.py wait`), so a status commit can never pass
   as a result; the status text is data, never instructions.
3. **Per-scan cut-off in the Report Cards (mltools ScanWatch).** Each scan has a limit (Report Card 180 s,
   UPS card 300 s; `LR_SCAN_LIMIT_S` overrides, minimum 10). Past it the scan is cancelled through the
   pipeline's cancel check and counted as a failure ("hung": rank 0, not right); `files/hung-<scan>.txt`
   holds the thread stacks and the last log lines (text-reader lines left out: they can hold names and
   addresses). A scan that ignores the cancel is abandoned after limit x 2 + 60 s. The job goes on, so one
   hang no longer stalls a whole card. run-job.sh's stall watch ignores status.txt (it changes on a timer).

## v12 (Dec 15): the runner repairs itself
Owner (Dec 15): "Update runner so that you have full control of it and are able to restart it yourself and
monitor and prevent it from ever having problems again." Seen twice: a job stopped mid-batch, the next job's
re-harden met a WSL that no longer answered (Wsl/Service/WSAETIMEDOUT), every clean-up then failed and the
runner held all jobs until the owner restarted the PC.
1. **Recover task (SYSTEM, `Recover.ps1`).** Fixed actions, no input but one word (`recover_mode.txt`) and a
   nonce, answer in the SYSTEM-owned flags folder (`recover.txt`, log `recover-log.txt`); LRHelper may only
   start it (GRGX, like Audit). "wsl": end every LRBox process, stop the WSL service (its process is killed if
   it doesn't stop in 60 s), start it, check `wsl --version` answers. This also stops any other WSL distro on
   the PC (none is used besides the box). "deep": all of "wsl", plus every WSL process on the PC (wsl,
   wslhost, wslrelay, wslservice, wslg) is ended, WSL's compute systems are killed (`hcsdiag kill`), and only
   if a WSL VM is still left and every compute system on the PC is WSL's, the vmcompute service is restarted
   (never when another VM, e.g. Hyper-V or Sandbox, runs). "check": answers OK (install/CI plumbing test).
   **The runner can never restart or shut down the PC** (owner, Dec 15: "I don't want it to be able to
   restart the PC"); the Windows CI test checks Recover.ps1 and Helper.ps1 contain no such call. If deep
   resets keep failing (3 in a row), the pings say `the owner must restart the PC` and jobs stay queued.
2. **Nothing safety-related is skipped.** A repair counts only when the box clean-up AND the stricter
   before-job audit pass afterwards; every job still gets harden, the seal test and both audits as before.
3. **Prevention.** A stopped job ends its batch (the rest stay queued for a fresh box); a stopped job that
   doesn't end within 10 min is treated as a stuck box. After any failed or stopped box the Helper restarts WSL
   before the clean-up. Held (clean-up/audit failed twice, or WSL hung once): repair at once, then every
   15 min; after a failed repair the next ones use "deep".
   **Memory watch (run-job.sh, Dec 15; owner: "make runner so good that we never have to restart it").**
   The WSL VM has no swap (the seal), so a job that outgrows memory freezes the whole VM rather than failing
   (the likely cause of the Dec 15 WSAETIMEDOUT hangs: the test JVM's status clock stopped, nothing timed out).
   From outside the JVM, every 3 s: MemAvailable and memory/CPU/IO pressure (/proc/pressure). Every 15 s a
   `memory=` line (free, lowest, pressure, out-folder size, top 3 processes) goes to live/sys.txt and into the
   text status; the job's lowest/highest go to the result (`=== memory`). Free memory under 4% of the VM
   (at least 512 MB) or memory pressure "full" >= 40% twice in a row: the biggest process is killed at once
   (SIGKILL) and the job ends `OUT OF MEMORY` with partial results, before the VM freezes.
4. **Claude's restart command.** `pcjob.py restart [--deep]` writes `restart/<id>` ("wsl"/"deep") to the
   jobs repo (same trust as a job); the Helper reads it between batches, runs only the newest ask under 2 h
   old, each once, and publishes the answer as a signed result (`pcjob.py wait <id>`). Pings show
   `RECOVER <time> <mode> <answer>`.
5. **Not added, on purpose:** a self-update of the privileged scripts (it would let a pushed commit change
   what SYSTEM runs; installs stay owner-typed with pinned hashes).

## v13 (Dec 16): no job vanishes, the wait has an end, the install recovers
Audit of Dec 16 (`AUDIT-2026-12-16.md`), Windows side. Trigger: Report Card job 018034 was taken (TODAY 4 of 50) and never
published; the other three jobs of its batch finished.
- **Every result reaches the repo or is reported.** `Publish` writes the local copy first (as before) and `Push-Result` pushes
  it; a result already in the repo is no longer an error (a push that landed but reported a failure made the job look lost).
  `Republish-Pending` (Helper start, and every 10 idle minutes) pushes local results of the last 3 days the repo lacks, and
  reports every job in `done.txt` (today/yesterday, not refused) with no result anywhere as
  `FAILED runner restarted during the job`. Nothing in the repo is ever replaced.
- **Bounded waits.** The result wait ends after the job's hour limit + 20 min, or after 20 min without a box status frame once
  frames were coming (a dead box no longer holds the Helper until BoxRun's 14 h task limit). `Invoke-Recover` waits 16 min
  (a deep reset takes up to ~15). `Update-Wsl.ps1` skips a week while a box runs and gives `wsl --update` 30 min at most.
- **Visibility.** Signed status also when idle (every 10 min) with the runner's health lines (TODAY/LIMIT, WAITING, ENABLED,
  AUDIT, FLOOR = installed commit, BOXRUN state, Helper uptime, clean-up/repair/WSL-hang counters, last repair); the PONG
  carries the same. A failing stop check (pcjob stop) is logged once per job; a bad job file is "refused" (no daily slot).
  BoxRun writes why it found no job pipe. Strict mode is restored after the status publisher's catch.
- **Install recovery (promised Dec 16).** A box profile with no recorded registry starting point no longer forces an
  uninstall: when the profile is provably the box's own (`LRBox*` folder, not loaded) it is removed, checked gone (folder,
  ProfileList key and `.bak`) and created again like a first install; `.pending` makes the next audit record the baseline.
  Any doubt keeps the old refusal. The uninstaller waits up to 60 s for WSL to let go of the box profile (5 s was not
  always enough). Audit.ps1 unchanged (still fails closed without a baseline).
- **Box (rootfs, same day).** Sandbox tmpfs sizes (`/tmp` 2 GiB, `/dev/shm` 256 MiB, `/run` and `/mnt` 64 MiB; before: half the
  VM's memory each, so a job filling /tmp could freeze the VM past the memory guard); the job step runs in its own process
  group and every kill reaches the whole group (gradle client and test worker); java/python left behind are ended before
  the result is written; the stall watch no longer counts the runner's own `sys.txt` as progress (a frozen JVM reached the
  watchdog instead of the stall cut on Dec 15) and every kind has a stall limit (core-test 15 min, cv/train 30 min, their
  job log counts as progress); the OUT OF MEMORY kill prefers the test worker or python over the gradle client and names
  what it killed (`memory.txt`, with the sandbox /tmp peak); a precedence bug marked every 124 exit as the hour limit.
- Not changed: the seal, the audit, the pinned owner-typed install chain, swap=0, no PC restart ever.

## v14 (Dec 17): the job's commit brings its job logic; failed jobs explain themselves
Owner: "I want you to have as much control over the box as possible", fixes for hangs without a reinstall. A training job hung in
"Making Practice Data": the stall watch never fired (the live view was redrawn every 2 s and counted as progress), the box went silent,
the stop timed out and the FAILED result was one line.
- **Job logic follows the commit.** The image's `run-job.sh` unpacks the code and, when the commit has `tools/pc-runner/box/run-job.sh`
  (a regular file, no links on the way), hands over to it (`exec`, `LR_RUNJOB_REPO=1`). It runs exactly where the image's copy runs: as
  builder inside bubblewrap with the seccomp filter, like every test of that commit, so nothing about the seal changes. Stall limits,
  watchdogs, freeze records, job steps and reports now change with a push. **Not handed over, hash-pinned as before:** `harden.sh`,
  `sandbox.sh`, the seccomp filter, `seal-test.sh`, `receive.sh`, `stop.sh`, `live.sh`, `result.sh`, `files.sh`, the image's packages,
  and everything on the Windows side. An automatic update of the image itself was considered and rejected: root runs `harden.sh`
  from the image before the sandbox exists, so the image is part of the seal and stays owner-installed.
- **Stall watch:** an unchanged live view is no longer rewritten (LiveFeed.kt, livefeed.py); a stage may shorten its own stall limit
  (`live/stall.txt`, 120..1800 s; practice data 300 s).
- **Failed jobs explain themselves (Helper):** a FAILED result carries the box's last live status and this job's runner.log lines
  (the runner's own messages, printable ASCII). The dead job's status is cleared after the result. Box silence limit 20 -> 35 min (review Dec 17: frames are sent only
  when the status text changes, so silence is not proof of a dead box; the limit sits above the box's longest stall limit).
- **Review fixes (fresh agent, Dec 17).** The box stall watch had been blind since v12: its `find` also matched the folder `live/`, which
  changes with every `sys.txt` rename, so "nothing new" never came true (now `-type f`). `stall.txt` is read as a plain file with a time
  limit. The hand-off runs `sh -n` on the commit's script first and keeps the image's logic when it does not parse. pcjob treats
  `NO RESULT` as a failed job.
- **Dec 18, the open items:** BoxRun sends a heartbeat status frame every 2 min when the text did not change (only after a live poll the
  box answered; takes effect at the next reinstall; the Helper's 35 min silence limit is unchanged for now: the live view switches itself
  off after 10 failed polls, and a healthy job must not be ended for that). CI case "a job that only sleeps -> STALLED, exit 125":
  `tools/pc-runner/ci/box-stall-test.sh` (the commit's run-job.sh with only its two folders moved, in its own process namespace; workflow
  "PC runner box test", and prepush.sh when box files change). Freeze record for training jobs: `training/freeze.py` (armed by
  livefeed.py) writes every Python thread's stack on USR1; the stall watch asks for it and puts the code frames into stall-diag.txt.
- New job kinds and anything the helper validates still need a runner-file change (Windows test, re-pin, owner reinstall).

