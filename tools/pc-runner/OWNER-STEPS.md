# PC runner: the owner's steps (only after Claude's review says "ready")

Takes about 20 minutes. Everything after this runs by itself.

## 0. Two-minute test first (Claude gives the exact line)
1. Open PowerShell **as administrator**.
2. Paste the one line Claude gives you (it runs `Probe-Wsl.ps1` from a fixed, reviewed commit).
3. It makes a temporary account, tests that WSL works for it with networking off, then deletes
   everything it made. Send Claude everything it printed (or a screenshot). It ends with
   **"RESULT: PASS"** or **"RESULT: FAIL"**.

## 1. Two GitHub keys (about 5 minutes)
Two keys so that the one the PC uses most can only read: if it ever leaked, nobody could change
your photos with it.

**Key A (read-only):**
1. Open https://github.com/settings/personal-access-tokens/new (Fine-grained token).
2. **Token name:** `LabelRescue runner read`. **Expiration:** 1 year (custom, the longest offered).
3. **Repository access:** "Only select repositories": `labelrescue-jobs` and `labelrescue-photos`.
4. **Permissions -> Repository permissions -> Contents:** "Read-only".
5. **Generate token**, copy it (starts with `github_pat_`) somewhere temporary (Notepad, unsaved).

**Key B (results):**
1. Same page again. **Token name:** `LabelRescue runner results`. **Expiration:** 1 year.
2. **Repository access:** only `labelrescue-results`.
3. **Contents:** "Read and write".
4. **Generate token**, copy it too.

Paste them only into the installer (step 2); close Notepad without saving afterwards.

## 2. Run the installer (about 15 minutes)
1. Open PowerShell **as administrator** (Start, type `powershell`, right-click, Run as administrator).
2. Paste the one line Claude gives you. It downloads the installer from a fixed, reviewed commit and
   refuses to run it unless its fingerprint (SHA-256) matches the one written in the line; the
   installer then checks every other file the same way.
3. It asks for **Key A**, then **Key B**: paste each and press Enter.
4. It sets up WSL, the two runner accounts, the sealed box and the firewall rules, then tests the
   seal. At the end it prints **"Done"** or **"INSTALL STOPPED: <reason>"**.
5. Copy everything it printed (or a screenshot) and send it to Claude.

## 3. That's it
- The runner starts with Windows (signed in or not) and keeps the PC from sleeping while it runs (the
  screen may still turn off; closing a laptop lid still sleeps it). Its window opens minimized each time
  you sign in. Leave the PC on; you never need to touch it.
- Every job's results (the report and any returned files: models, test results) are kept on the PC in
  `C:\LabelRescueRunner\results\<job>` (your account can open it) and in the private repo
  labelrescue-results. Your photos stay in the private repo labelrescue-photos (the PC's copy is in
  git's own packed form, not browsable).
- To stop it: Task Scheduler → Task Scheduler Library → LabelRescue → right-click **Helper** → Disable.
- To remove everything the runner (or its test) added to your PC: ask Claude for the uninstall line
  (it runs `Uninstall-Runner.ps1`, fingerprint-checked). It keeps a copy of your job results in
  Documents\LabelRescue runner results, and asks before removing Git or WSL.
- If it ever shows "runner unsafe", it has stopped itself on purpose. Tell Claude; don't run anything it suggests.
