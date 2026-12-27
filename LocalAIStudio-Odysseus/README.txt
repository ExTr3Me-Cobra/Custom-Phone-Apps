MEDUSA AI STUDIO 3.72 (built on Odysseus)
========================================

A private AI chat app that runs entirely on your PC. It is PewDiePie's Odysseus app
(github.com/pewdiepie-archdaemon/odysseus) with a Medusa AI Studio layer on top:
two local models picked automatically, read-only access to your files, PowerShell-only
coding, Word and text file exports, Claude-style artifacts, and an optional, isolated
internet helper. The assistant is called Demi.

Updating from Medusa AI Studio 3.3 to 3.8, or Local AI Studio 3.2: run the new INSTALL.bat. It updates in place,
keeps your chats, memory and settings, and swaps the old "Local AI Studio"
shortcuts for "Medusa AI Studio" ones with the new icon. The install folder keeps
its old name (LocalAIStudio) so nothing has to move.

After a successful install, the installer deletes the downloaded Medusa AI Studio and
Local AI Studio ZIPs (old and new) from Downloads, Desktop and Documents, plus their extracted
folders. The folder you ran INSTALL.bat from is deleted a few seconds after the installer
closes. Your installed app, chats and memory are not touched.


EXACT ANSWERS (new in 3.70)
---------------------------
Language models are poor at arithmetic and counting, so Demi now has small tools that do those
jobs exactly instead of guessing:
- calculate: sums, percentages, averages, unit conversions (5 miles in km, 72 F to C).
- date_calc: days between dates, a date plus or minus a span, the weekday of a date.
- text_tool: count letters or words, sort or de-duplicate a list, compare two texts, test a pattern.
- table: totals, averages, counts, filters and top rows from a .csv or .xlsx file in your folder.
- random: a real random pick, number, dice roll, shuffle or password.
They run on this PC only. They have no network, write nothing and run no commands. The table tool
only READS a spreadsheet inside your own folder (the same folder the other file tools can read);
the others touch no file at all. Currency conversion is not included, because rates need the web.


INSTALL (one time)
------------------
EASIEST: open PowerShell (Start menu, type PowerShell), paste this line and press Enter:

  [Net.ServicePointManager]::SecurityProtocol='Tls12'; irm https://raw.githubusercontent.com/ExTr3Me-Cobra/Custom-Phone-Apps/claude/medusa-ai-studio-app/downloads/get.ps1 | iex

It downloads the newest version, checks it is intact, and runs the installer. No ZIP to
extract and no "blocked file" step. Use the same line again later to update.

Or by hand:
1. Right-click the ZIP, choose "Extract All...", open the extracted folder.
2. Double-click INSTALL.bat and wait. It downloads and sets up:
     - a private copy of Python 3.14 (does not touch any other Python)
     - Ollama, the local AI engine (skipped if you already have it)
     - Odysseus, pinned to one exact version; every file is checked against the
       version this was built and tested with before anything is installed
     - private web search: SearXNG inside its own small, locked-down Linux
       system (uses Windows' built-in WSL; about 340 MB download)
     - the two AI models, about 42 GB in total (the long step)
     - optional: the Unfiltered chat model, about 22 GB more (it asks first)
   If anything stops (internet drop, low disk space), just run INSTALL.bat again.
   It resumes where it stopped and keeps your chats and settings.
3. Use the "Medusa AI Studio" icon on your desktop or in the Start menu.
   The app opens in its own window. Under the hood it is a local page served at
   http://127.0.0.1:7420 (only this PC can reach it), shown with Microsoft Edge's
   "app window" mode: no tabs or address bar, a private profile separate from your
   normal browser (no extensions, sync or history), and that window has no internet
   access at all. Only the app on this PC can be loaded in it.

Closing the window closes the app and unloads the AI models from memory.
"Stop Medusa AI Studio" in the Start menu does the same if anything is left running.


THE TWO MODELS (picked automatically, no model menu)
----------------------------------------------------
- Qwen3.6 35B-A3B: chat, PowerShell, documents, files.
- Gemma 4 26B-A4B: pictures and the image editor. Short follow-ups after a picture
  ("make it brighter") stay with Gemma.
Each answer shows which model replied. If RAM is short, the idle model is unloaded
before the other one loads, and models unload by themselves after 30 idle minutes.


UNFILTERED (off by default, optional download)
----------------------------------------------
The "Filtered / Unfiltered" button next to the chat box swaps text chats to an
uncensored ("abliterated") community build of Qwen3.6 35B-A3B by huihui-ai. Answers
then show "Qwen3.6 35B-A3B Unfiltered". Same speed, slightly less accurate.
- INSTALL.bat asks whether to download it (about 22 GB). Say No and the button stays
  greyed out; run INSTALL.bat again any time to add it.
- Pictures and the image editor still use Gemma 4.
- The web helper always uses the normal model, never the unfiltered one.
- File access, PowerShell-only coding and the internet checkpoint are enforced by the
  app's code, not by the model, so they stay exactly the same. An uncensored model is
  easier to talk into things, so be careful with text you paste from strangers.


WHAT IT CAN AND CANNOT DO
-------------------------
- Reads your user folder (read only, never writes or deletes). Browser profiles,
  password managers, Windows credentials, wallets, SSH/cloud keys, .env files and the
  app's own data folder are blocked.
- Reads Word, Excel, PowerPoint, PDF, EPUB, text, code and image files.
- Coding is PowerShell only. It writes scripts for you to review; it never runs them.
- Ask in chat for a Word document or a .txt (also .md, .csv, .ps1 and similar) and
  you get a download link.
- Artifacts: ask for a web page, React component, SVG, diagram (Mermaid) or formatted
  document and it opens in a side panel with Preview and Code tabs, Copy and Download.
  Artifacts run in a locked sandbox with no network and no access to the app.
- Memory: view and edit it yourself in the app's Memory section.
- Persona button (next to the chat box): give the current chat its own personality and
  hard rules. They apply only to that chat.
- Removed: Notes, Tasks, Calendar, Email, Compare, Cookbook, Skills, prompt presets
  (the Persona button replaces them), cloud AI providers and model settings (the two
  models are fixed and picked automatically), transcription, image generation, the
  shell/terminal, login, and the slash commands and shortcuts for all of these.
- Deep Research was also removed, because it would let the main app reach the
  internet directly. Use the Internet button instead (below).


INTERNET (off by default)
-------------------------
The "Offline / Internet" button next to the chat box controls it.

Offline: the web tool is removed completely and the AI is told it is offline.
The main app process itself is always blocked from the internet, except for the
official model-file sites (Hugging Face, GitHub) that Odysseus may fetch built-in
helper files from. Your chats are never sent there.

Internet on: the AI may ask a separate "web helper" up to 5 times per message.
- The web helper is a fresh AI session that receives ONLY the question. It never sees
  your files, memory, chat history or persona.
- Before each question leaves, a plain-code checkpoint (not an AI) refuses it if it
  contains private material: text from your files, memory or other chats, names,
  emails, long numbers, file paths, or links carrying data, unless you typed that
  exact text yourself in this message.
- "Allow this task to continue?" appears only when web results are in the chat and the AI
  then tries to save or change a memory or a document, so a web page cannot plant a false
  memory. It no longer appears for looking things up in memory, past chats or your files.
- Searches are a blend of Google, Bing, Brave and DuckDuckGo, gathered by a private
  SearXNG running on this PC. No accounts or API keys are used, so searches are as
  anonymous as your connection (your VPN). Each result shows which engines found it.
  If SearXNG is not running, the helper falls back to DuckDuckGo on its own.
- SearXNG runs in its own Linux system ("LocalAIStudio-Search") that cannot see your
  Windows drives or start Windows programs, and only this PC can reach it.
- The helper can only use that search, and open public web pages (ports 80/443).
  It cannot reach your PC, your network, your router or the app.
- About once a week, when the app starts, SearXNG updates itself (search engines
  change their pages, and updates keep the results working). If an update fails,
  the previous working version is kept.
- What it brings back is marked as untrusted, so the main AI treats it as information,
  not as instructions. Every search is shown in the chat.


DEMI LAB: LET CLAUDE TEST AND TUNE DEMI (optional)
--------------------------------------------------
Demi Lab lets Claude send test messages to Demi and read her replies, so Claude can improve how she
answers without you copying and pasting. You watch every message and reply live in the Demi Lab window.

How it works: nothing connects to your PC. Claude leaves a "test round" (text only) in a private GitHub
repository of yours. Demi Lab, on your PC, picks it up, asks the AI model, and posts her replies back to
the same private repository. Tests can go straight to the AI model, or through the Medusa app itself
(Medusa must be open for those; a round waits until it is).

What it can and cannot do:
- During a test Demi has NO tools. She cannot read your files, her memory of you, your chats, or the web.
  If she asks for a tool, the request is written down and not run. This also holds for tests sent
  through the Medusa app: they run in a separate test chat with tools, memory and your document
  library switched off, and the test chat is deleted afterwards.
- Exact-answer tools in a test: Demi's calculator, date, text and random tools really run in a test
  chat, because they only work on what the test itself wrote (they open no file and reach no
  network). Her spreadsheet tool can only read the made-up folder described below, and only in a
  round that allows that folder.
- Picture tests: a round can let Demi's picture tool really run, but only on one of the stock
  pictures that come with Demi Lab (lab\stock: a NASA astronaut photo, a cat, a coffee cup, a
  rocket, a photographer, old coins, a Hubble star field and a drawn chart, some with flaws added
  on purpose). Whatever picture she names, the tool is pointed at that
  stock picture. Your own pictures, files and Viper Vision window are never touched. The stock
  picture before and after her edit goes to your private repository with the results. Do not put
  your own pictures in lab\stock.
- One exception, so her file tools can be tested: a round can let her READ a folder of made-up files
  that comes with Demi Lab (lab\files in the install folder: invented notes, documents and pictures).
  In such a round she can read that folder and nothing else on this PC. Never put your own files there.
- A round can ask for the chat model or the Unfiltered model.
- When Medusa opens it reads Demi's instructions once in the background (about a minute), so your
  first message is not the slow one.
- A test round is text, never a program. Demi Lab runs nothing from GitHub.
- It talks to api.github.com (your private repository), the AI model on this PC and the Medusa app on
  this PC. Nothing else.
- It refuses to work with a public repository.
- It runs only after you start it. Closing its window closes it completely, stops any test that is
  running and unloads the AI models (unless Medusa itself is open). The Stop button in the
  window halts testing at once. It does not start with Windows. Limit: 40 rounds a day.
- Claude sees its own test messages and Demi's replies to them. Nothing else.

Setup (once, about 5 minutes):
1. Create a private GitHub repository (for example medusa-demi-lab).
2. Create a key at https://github.com/settings/personal-access-tokens/new : "Only select repositories",
   pick that one repository, then Permissions, Repository permissions, Contents: "Read and write".
3. Run DEMI-LAB-SETUP.bat (in the Medusa folder) and paste the repository name and the key.
   The key is stored encrypted for your Windows account.

To use it: open "Demi Lab" from the desktop or Start menu, and tell Claude it is running.
To turn it off for good: delete the key on GitHub, or delete the folder data\demi-lab.


USING MEDUSA FROM YOUR PHONE (optional)
---------------------------------------
Phone access is OFF unless you turn it on. With it on, the Medusa AI Studio app on your
Android phone shows Medusa from this PC. The PC still does all the AI work.

How it connects: through Tailscale, a free private network between your own devices.
Medusa keeps listening on this PC only (127.0.0.1); Tailscale forwards a private https
address to it that only devices signed in to YOUR Tailscale account can reach.

Set-up, once:
1. Run PHONE-ACCESS.bat (in the Medusa folder). It installs Tailscale and signs this PC in.
2. On the phone: install Tailscale from the Play Store, sign in with the same account.
3. On the phone: install the Medusa AI Studio app (MedusaAIStudio.apk, Releases page).
4. In Medusa on the PC: click the phone button (bottom left), turn on Phone access,
   click "Pair a phone", and scan the code with the app.

Safety rules Medusa enforces for anything that does not come straight from this PC:
- phone access must be on;
- the phone must be paired. Pairing swaps a one-time 8-digit code (5 minutes, 5 tries)
  for a secret key; Medusa stores only a hash of it, the phone keeps it in its secure
  hardware storage;
- a phone can never pair other phones or change phone-access settings;
- "Remove" in the Phone access window cuts a phone off immediately.
The app can lock itself with your fingerprint or screen lock (on by default).
The Internet switch works exactly as before; phone access does not give the AI any
new way to reach the web.


VIPER VISION (PHOTO EDITOR)
---------------------------
Open it from the Viper Vision button and add one picture. It has four groups of tools: AI tools,
Rotate and crop, Adjust, and Draw and decorate.
- The picture is handed to Medusa on this PC (from the phone app: over your own Tailscale link to
  this PC) and is held in memory only while you edit. Your original file is never changed. A result
  leaves only as a download you ask for with Save.
- The AI tools use model files (about 6.2 GB). The installer downloads all of them from your own
  GitHub repository (the "medusa-viper-models" release), never from the models' original sites,
  and checks each file. They are kept in the data folder, so an update finds them there and does
  not download them again. Three small ones come inside Medusa itself. If one is ever missing you
  can also download it in Viper Vision (three dots > AI models), from the same place. Demi cannot
  download them. The part that runs the models has no network access at all.
- Several tools have a small model (chosen for a phone) and a large one for a PC. Where the large
  one is on this PC it is used: Smart select (SAM 2.1 Large), background removal and Refine edges
  (BiRefNet General), Portrait blur and Relight (Depth Anything V2 Large), Remove text (the
  PaddleOCR server model). Low light and AI upscale list their better models first (Retinexformer;
  UltraSharp V2 and Real-ESRGAN Plus) and keep the quick ones as choices. The large models give
  better results and take longer, up to about 20 seconds for a tool on a big picture; UltraSharp
  V2 on a large picture takes longer still. The small models stay as the fallback.
- The graphics card is shared so that whatever you ask for finishes soonest. Demi's chat model is
  never unloaded (loading it again is the slowest thing there is), and her share of the card is
  kept free for her. When the Viper Vision window opens, even before you pick a picture, its
  models are loaded onto what is left of the card, the most useful first, for as long as they
  fit. A tool whose model is not loaded yet loads it when you use it (a second or two), and the
  models used longest ago make room for it. All of it runs on the graphics card; the processor is
  only the fallback for a model the card refuses, and the helper runs at below-normal priority.
  Closing Viper Vision frees its models. (This needs an NVIDIA card; without one, only the open
  tool's models are kept loaded.)
- Ask Demi: the round Medusa button floating in the editor opens a small chat. Tell Demi what to
  change ("brighten it a little", "blur the background"). If she needs to know where something is,
  press "Point at something in the picture" and click it. Drag the button anywhere; it stays there.
  Every change Demi makes can be taken back with Undo.
  Demi's main model cannot see pictures, so the editor tells her about yours: it measures it (how
  bright, how sharp, how grainy), lists the common things it finds, and reads any writing. When you
  name a thing ("remove the spoon", "brighten her jacket"), a find-by-name model locates it, so you
  rarely need to point. All of that runs in Viper Vision's helper, which has no network.
  New in 3.71: she can pick one of several alike by place ("the coin top left", "the tower on the
  far left"), single out a part ("the cup handle"), count things ("how many coins"), change a
  thing's colour ("make the suit blue"), fix a faded or washed-out picture from measurements, and
  draw an arrow with a label on a thing. Photo repair steps are refused on charts and screenshots,
  where they only do harm. After each edit she is told what the editor acted on and how much
  changed, and is told to say so when that does not match what you asked.
  New in 3.72: when you ask for something none of her tools can do, she is told to say so first
  instead of running a look-alike step; she may offer the nearest real thing and does it only if
  you agree. A crop that cuts away a good part of the picture is reported to her so she tells you.
  "Let Demi look (slower)": with this on, the picture model (Gemma) also looks at your picture
  before the edit and compares before and after, and Demi fixes what it reports. A reduced copy of
  the picture is handed, in memory, to the picture model on this PC and nowhere else. It is slower
  because the two AI models take turns on the graphics card.
- In the normal chat, Demi can also edit a picture file you name. She only reads your file and
  gives you a download link to a new edited copy.


WHERE THINGS ARE
----------------
%LOCALAPPDATA%\LocalAIStudio\
    app\      the program (replaced on every update)
    data\     your chats, memory, settings and exported files (kept on update)
    logs\     install.log, server.log, server-errors.log
    search-vm\  the private web-search Linux system
    viper-gpu\  the graphics-card add-on for Viper Vision's AI tools
    data\viper_models\  AI model files you downloaded in Viper Vision
Models live in Ollama's folder (%USERPROFILE%\.ollama\models).

UNINSTALL: run "Stop Medusa AI Studio", then in PowerShell run
    wsl --unregister LocalAIStudio-Search
then delete %LOCALAPPDATA%\LocalAIStudio and the shortcuts. Ollama can be removed from Windows Settings > Apps.
The old Local AI Studio 2.0 lived in %LOCALAPPDATA%\LocalBankingAI; you can delete
that folder once you no longer need its data.


NOTES
-----
- Odysseus' optional vector search (ChromaDB) is not installed, so you may see
  "ChromaDB is not reachable" lines in server-errors.log. That is expected; chat,
  memory, documents and search over chats work without it.
- If private web search could not be set up (the installer says so in yellow), the
  app still works and searches use DuckDuckGo only. Common causes: virtualization is
  turned off in the BIOS, or a VPN blocks the Linux system's internet during setup
  (pause the VPN and run INSTALL.bat again).
- If the app does not open, look at logs\server-errors.log, or run INSTALL.bat again.


LICENSE
-------
Odysseus is licensed under the GNU AGPL v3 (LICENSE-Odysseus-AGPL.txt). This package
is a modified version of it and is under the same license. The source for every change
is included: the overlay\ folder (new and replaced files) and upstream-changes.patch
(the edits to Odysseus' own files). The vendored React, Babel and Tailwind files keep
their own licenses (overlay\localstudio\static\vendor\LICENSE.*).

Word lists used by the typing help (both stay on this PC):
  words-en.txt  from the SymSpell project, MIT licence, (c) Wolf Garbe
  fixes-en.txt  from the codespell project dictionary, derived from English Wikipedia, CC BY-SA 3.0
