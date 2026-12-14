# PC runner: review status (Dec 5)

Nothing here has run on Windows yet. Order: Claude's own review -> rootfs rebuilt and proven offline
("[build rootfs]") -> fresh-agent security review -> fixes -> pin get-installer.ps1 -> owner runs
the probe -> owner follows OWNER-STEPS.md.

Done since the draft (Dec 5): results pushed to GitHub (not the local mirror); Helper task without a
time limit; askpass.cmd copied; Git checked; WSL output read as UTF-8; task triggers never null;
SeBatchLogonRight; pipe identity by impersonation (hello first); stdout/stderr drained by a capped
reader; audit time parsed as UTC; photos in tmpfs; flags readable by LRBox; polling instead of fixed
waits; job kinds for training/tests/photos with returned files; Python + TensorFlow + fonts in the box.

Claude's own review (Dec 5) fixed: a fresh mirror lacked the runner's branch until the next fetch;
a rebased results commit lost its signature (commit.gpgsign; Windows' ssh-keygen signs); job.env
values weren't exported to the tests; training called ./gradlew (downloads Gradle: fails offline);
the seal test failed on /run/WSL, which WSL itself creates (now checked inside the sandbox); the
rootfs job's dependency step retries (one failed run: plugin not resolved, likely a network blip).

Fresh-agent red-team review (Dec 5): 2 high, 4 medium, several low findings and 9 will-not-work
bugs; all fixed the same day (DESIGN.md "v9"), except what needs the owner (below).

Open:
- Owner decisions: (1) photos repo mirrored on the PC as plain git objects (no age encryption);
  (2) real-regions returns regions_real.lrd (downscaled whole labels) to the private results repo;
  (3) failed jobs' log tails (may show label text) in the private results repo.
- Second fresh-agent pass on the v9 fixes; rootfs rebuilt with them ("[build rootfs]", "OFFLINE OK");
  re-pin RootfsUrl/RootfsSha in Install-Runner.ps1 (old pin pc-runner-rootfs-161 lacks Python).
- Pin get-installer.ps1 (commit + hashes) and give the owner the probe line, then the install line
  (both commit-pinned, with the file's own SHA-256 checked before it runs).
- The probe answers: WSL under S4U with an admin-owned profile; only lo up inside; pipe identity;
  cleared-env wsl.exe; Windows ssh-keygen signing as the account; task start by folder path; the
  per-account firewall block; git's exact prompt running askpass.sh; syntax of every script.
- cloud/allowed_signers: add the installer's last line after install.
- Tray / Stop button not written (the owner can disable the Helper task).

## Dec 14 update (WSL hang fix)
Two fresh-agent reviews of `git diff 1bc4bf0 0451ca3 -- tools/pc-runner`: no high findings; medium ones fixed
(a WSL hang or a box that never connects holds the queue instead of failing every job; bounded output reads;
Report Card stall limit 15 min). Pins: rootfs pc-runner-rootfs-477 (sha 28e4b6b4…a59d, download-verified),
get-installer.ps1 pins c43d6ae; install line uses get-installer at 0451ca3
(SHA-256 ef8c957f0a907a10a17aabbfd91bcac9f00eb1a15753a687cf6af914aba5c7ed). Left (low): the job that hit the
hang is lost (resubmit); the output-wait timeout does not kill a child holding stdout.
