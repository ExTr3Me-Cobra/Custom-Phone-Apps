LOCAL AI STUDIO 2.0 for Windows 10/11
=====================================

A private, general-purpose AI chat app that runs entirely on your PC, with optional
tools to analyze your bank CSV files. No account, no API key, no cloud.

INSTALL (one time)
------------------
1. Right-click the downloaded ZIP > "Extract All..." > Extract.
2. In the extracted folder, double-click INSTALL.bat.
   (If Windows shows "Windows protected your PC", click "More info" > "Run anyway".)
3. Wait. The installer sets up a private copy of Python, installs Ollama (the local AI
   engine), and downloads both AI models (about 41 GB total, the long part).
   If the download is interrupted, just run INSTALL.bat again and it resumes.
4. The app opens by itself when it's done. After that, use the "Local AI Studio" icon on
   your desktop or in the Start menu.

Keep the black console window open while you use the app; close it to quit.

TWO MODES (tabs at the top: Chat / Money)
-----------------------------------------
* Chat: a plain AI chat for anything. It never sees your bank data.
* Money: your bank imports, overview, categories and transactions, with its own
  money-management chat. Questions about your money are answered with exact
  calculations; it can also help with budgets, saving and debt plans.
Each mode keeps its own conversation, and the app opens in the mode you used last.

WHAT THE CHAT CAN DO
--------------------
* Everyday AI help: explain, write, brainstorm, plan, summarize, study, solve problems.
* Code, including PowerShell, Python and batch files. Each code block has Copy and
  Save (saves to your Downloads folder, e.g. script.ps1). The AI never runs code on your
  PC: you read it and run it yourself.
* Artifacts: ask for a web page, game, calculator, chart or small tool. Press "Run" on
  the HTML block to use it right in the chat, "Open full size" for a big view, or
  "Save .html" to keep it. Artifacts run in a locked box: no internet, and no access to
  your files, bank data or the rest of the app.
* Attachments (paperclip button, paste, or drag and drop): up to 4 pictures, plus text,
  code, CSV, Markdown and Word files (.docx, and old .doc on a best-effort basis).
  PDFs aren't supported yet (copy the text in).
  Pictures work with any model that Ollama says can see images; if one can't, the app
  tells you and keeps your attachments so you can switch models and resend.
* Word documents: just ask, e.g. "write my cover letter as a Word doc" or "export this
  plan to Word". The AI saves a .docx to your Downloads folder and shows a "Show in
  folder" button. Headings, lists, bold, tables and code keep their formatting.
  (Chat mode only. For a Money answer, send it to a chat and ask there.)
* Code blocks have Save (as .ps1, .py, .html and so on); artifacts have Save .html.
* Saved chats: every conversation saves automatically on this PC. "History" reopens or
  deletes old chats; "New chat" starts a fresh one.
* Chats talking to each other. Each chat gets a name from its first message; rename it
  with "Rename" under the title or the pencil in History.
  - Peek: type @ in the message box and pick a chat to include it as context, or just
    ask, e.g. "check my Trip planning chat for the dates" (the AI reads it).
  - Send: press "Send to chat" under any message to copy it (with its documents and
    code/artifacts) into another chat or a new one, or ask the AI, e.g. "send this
    script to my PowerShell chat". The AI only sends when you ask it to. Pictures,
    documents, code and artifacts all travel with what you send.
  Chat and Money chats stay separate, so bank conversations never leak into Chat.
  Pictures and documents are saved with the chat, so they're still there when you
  reopen it and the AI can look at the latest picture again.
  You can switch models in the middle of a chat: the next reply uses the new model.

THE TWO MODELS (switch at any time: "Model" menu, top right)
------------------------------------------------------------
* Qwen3.6 35B-A3B (Fast, default, ~23 GB)
  Mixture-of-experts: only about 3B of its 35B parameters work on each word, so it stays
  quick even though most of it sits in system RAM. Best everyday choice for an
  RTX 2070 (8 GB) + 64 GB RAM. Thinking is on/off only, so Low/Medium/XHigh all mean "on".
* Qwen3.8 27B (Max quality, ~18 GB)
  Dense model: every word uses all 27B parameters, so with an 8 GB GPU it is several
  times slower. Use it when quality matters more than speed. Reasoning levels:
  Off / Low / Medium / XHigh.

If a model isn't downloaded, the menu says "(not downloaded)" and a Download button
appears. The "context" menu next to it sets how much of the conversation the model can see:
bigger needs more memory and puts more of the model on the CPU. Defaults: 16K for Fast,
8K for Qwen3.8 27B. Use 16K or 32K with XHigh reasoning.

REASONING EFFORT
----------------
Automatic picks Off / Low / Medium / XHigh per message with fast local rules (no extra
AI call). You can also pick a level by hand. The model's thinking is shown in a
collapsible "Thinking..." box above each answer. The level used, the model and the speed
(tokens/second) are shown under each reply. The square Stop button cancels a long answer.

GPU / CPU SPLIT
---------------
Ollama puts as many model layers on the GPU as fit and runs the rest on the CPU from RAM.
The app shows the real split under "Privacy & data" (for example 35% GPU / 65% CPU).
CHECK_GPU_SPLIT.bat in the install folder shows the same, plus NVIDIA memory use.
The installer turns on flash attention and an 8-bit KV cache for Ollama, which leaves
more room on the GPU.

MONEY MODE: BANK CSV ANALYSIS
---------------------------
In Money mode, choose a CSV exported from your bank or credit union and click
Import. The app understands Date / Description / Amount, separate Debit and Credit
columns, a Debit/Credit "Type" column, CR/DR amounts, account-info lines above the table,
files with no header row, US and day-first dates (detected automatically, or choose), and
UTF-8, Windows or UTF-16 text. Re-importing the same rows is safe: duplicates are skipped.

Then ask things like "How much did I spend last month by category?" or "Show my Amazon
transactions this year". Every figure comes from exact calculations on your local
database (integer cents), never from the AI's guesses. The answer says how your question
was interpreted (period, category, merchant).

How the totals work:
* Spending = purchases (negative amounts) minus refunds in spending categories.
* Income = money in that is not a transfer or a refund.
* Net cash flow = income - spending. Transfers (including card payments) are excluded.
* Categories are keyword guesses. Change one in the Transactions list and every transaction
  from that merchant (now and in future imports) follows.
* Currency is assumed to be USD. This is an organizing tool, not tax or financial advice.

PRIVACY
-------
* The app only accepts connections from this PC (127.0.0.1) and only talks to Ollama on
  this PC. It ignores system proxies, and it refuses Ollama "cloud" models.
* The internet is only used by the installer and when you click a model's Download button.
* The app window is a separate Edge profile with no extensions.
* Your data is in %LOCALAPPDATA%\LocalBankingAI\data (transactions.sqlite3 and
  settings.json). It is not encrypted by the app: keep Windows Device Encryption/BitLocker
  on and protect your Windows sign-in.
* Logs (%LOCALAPPDATA%\LocalBankingAI\logs) never contain your messages or search terms.

BACKUP / UPDATE / UNINSTALL
---------------------------
Backup: close the app and copy %LOCALAPPDATA%\LocalBankingAI\data somewhere safe.
Update: extract a newer version and run its INSTALL.bat. Your data is kept.
Uninstall: close the app, delete %LOCALAPPDATA%\LocalBankingAI (this deletes your imported
data too) and the shortcuts. Uninstall Ollama from Windows Settings if nothing else uses it.
To free the model space: run "ollama rm qwen3.6:35b-a3b" and "ollama rm qwen3.8:27b".

TROUBLESHOOTING
---------------
* "Model not downloaded": click Download next to the Model menu, or run INSTALL.bat again.
* "Local AI not running": wait a few seconds (the app starts Ollama itself). If it stays,
  open Ollama from the Start menu.
* Out of memory / very slow: close other heavy apps, pick a smaller context, or use the
  Fast model. If the split shows 100% CPU, update the NVIDIA driver.
* Reply cut off ("hit its length limit"): pick a larger context or a lower reasoning effort.
* Port 8765 busy: close the other Local AI Studio window, or set the Windows environment
  variable LOCAL_AI_STUDIO_PORT to another port.
* If Ollama renames a model, put the new name in data\settings.json, for example
  "model_tags": {"fast": "qwen3.6:35b-a3b"}, then click Download in the app.
* Logs: %LOCALAPPDATA%\LocalBankingAI\logs\app.log and install.log.
* What changed since 1.3, and why: REVIEW.md.
