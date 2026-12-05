# PC runner: the owner's steps (only after Claude's review says "ready")

Takes about 20 minutes. Everything after this runs by itself.

## 0. Two-minute test first (Claude gives the exact line)
1. Open PowerShell **as administrator**.
2. Paste the one line Claude gives you (it runs `Probe-Wsl.ps1` from a fixed, reviewed commit).
3. It makes a temporary account, tests that WSL works for it with networking off, then deletes
   everything it made. Send Claude everything it printed (or a screenshot). It ends with
   **"RESULT: PASS"** or **"RESULT: FAIL"**.

## 1. One GitHub key (about 3 minutes)
1. Open https://github.com/settings/personal-access-tokens/new (Fine-grained token).
2. **Token name:** `LabelRescue PC runner`. **Expiration:** 1 year (custom, the longest offered).
3. **Repository access:** "Only select repositories", then pick all three:
   `labelrescue-jobs`, `labelrescue-results`, `labelrescue-photos`.
4. **Permissions → Repository permissions → Contents:** "Read and write". Leave everything else as is.
5. **Generate token**, then copy it (it starts with `github_pat_`). Don't paste it anywhere except the
   installer in step 2. It only opens those three private repos, nothing else on your account.

## 2. Run the installer (about 15 minutes)
1. Open PowerShell **as administrator** (Start, type `powershell`, right-click, Run as administrator).
2. Paste (one line):
   ```
   irm https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/claude/label-rescue-app/tools/pc-runner/windows/get-installer.ps1 | iex
   ```
   (Claude gives the exact line, with the reviewed installer's fingerprint, on the day.)
3. When it shows the installer's SHA-256, check it matches the one Claude gave you, press Enter.
4. When it asks, paste the GitHub key from step 1 and press Enter.
5. It sets up WSL, the two runner accounts, the sealed box and the firewall rules, then tests the
   seal. At the end it prints **"Done"** or **"INSTALL STOPPED: <reason>"**.
6. Copy everything it printed (or a screenshot) and send it to Claude.

## 3. That's it
- The runner starts with Windows. Leave the PC on; you never need to touch it.
- To stop it: Task Scheduler → Task Scheduler Library → LabelRescue → right-click **Helper** → Disable.
- If it ever shows "runner unsafe", it has stopped itself on purpose. Tell Claude; don't run anything it suggests.
