# PC runner: review status (Dec 5)

Nothing here has run on Windows yet. Order: Claude's own review -> rootfs rebuilt and proven offline
("[build rootfs]") -> fresh-agent security review -> fixes -> pin get-installer.ps1 -> owner runs
the probe -> owner follows OWNER-STEPS.md.

Done since the draft (Dec 5): results pushed to GitHub (not the local mirror); Helper task without a
time limit; askpass.cmd copied; Git checked; WSL output read as UTF-8; task triggers never null;
SeBatchLogonRight; pipe identity by impersonation (hello first); stdout/stderr drained by a capped
reader; audit time parsed as UTC; photos in tmpfs; flags readable by LRBox; polling instead of fixed
waits; job kinds for training/tests/photos with returned files; Python + TensorFlow + fonts in the box.

Open:
- The probe answers: WSL under S4U with an admin-owned profile root; networkingMode=none honoured;
  Identification-level pipe identity; PowerShell syntax of every script (couldn't run pwsh here).
- photo-test classes (StageTimingTest, FrameValueTest, RealCropsTest) still to be written.
- Rootfs: rebuild with "[build rootfs]", check "OFFLINE OK", re-pin RootfsUrl/RootfsSha in
  Install-Runner.ps1 (old pin pc-runner-rootfs-161 lacks Python).
- labelrescue-jobs / labelrescue-results repos are empty: seed with a README (done Dec 5 if listed in git log).
- cloud/allowed_signers: add the installer's last line after install.
- Fresh-agent security review of the folder at a fixed commit; then pin get-installer.ps1 (commit + hashes).
- Tray / Stop button not written (the owner can disable the Helper task).
