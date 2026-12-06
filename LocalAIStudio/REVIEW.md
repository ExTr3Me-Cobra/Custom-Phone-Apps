# Local AI Studio v1.3: code review, and what changed in 2.0

This review covers every file in the v1.3 bundle (`app.py`, `index.html`, `INSTALL.ps1`, `INSTALL.bat`,
`START.bat`, `CHECK_GPU_SPLIT.bat`, `README.txt`, `VERSION.txt`). Everything listed under "Fixed" is
fixed in 2.0. Version 2.0 also has 26 unit tests (`tests/test_app.py`). I tested it end to end in a
browser against a simulated Ollama. I did not run it on Windows with the real models (see "Not
verified" at the end).

Severity: **High** = wrong results, a privacy leak, or a broken feature in normal use. **Medium** =
breaks in common situations. **Low** = an edge case or polish.

## 1. Security and privacy

| # | Sev | v1.3 problem | Fix in 2.0 |
|---|---|---|---|
| S1 | High | `OLLAMA_URL` came from `OLLAMA_HOST`. That variable is Ollama's *listen* address (people often set it to `0.0.0.0`). With no scheme, urllib fails, so the app reported "Local AI not running" forever. If it was set to another machine, every prompt and bank figure went to that machine. | The app always talks to Ollama on `127.0.0.1`. It only reads the port from `OLLAMA_HOST`. The UI and the installer warn if Ollama is exposed to the network. |
| S2 | High | urllib honours `HTTP(S)_PROXY` and the Windows Internet Settings proxy, so on PCs with a proxy, chats could be sent through it. | Ollama calls use an opener with proxies switched off. |
| S3 | Medium | CSRF protection relied only on the `Origin` header. JSON endpoints accepted any `Content-Type`, so a `text/plain` cross-site POST was only blocked when the browser sent `Origin`. | Every API call needs a custom `X-Local-AI-Studio` header, which forces a CORS preflight the server never approves. `Origin` and `Sec-Fetch-Site` are also checked, JSON bodies need `application/json`, and OPTIONS is refused. |
| S4 | Medium | The CSP allowed `script-src 'unsafe-inline'`. There was no `frame-ancestors` or `X-Frame-Options`, so the page could be clickjacked. | JavaScript moved to `static/app.js`. The CSP is now `script-src 'self'`, with `frame-ancestors 'none'`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, and COOP/CORP. |
| S5 | Medium | The request log recorded full URLs, including transaction searches (merchant names), and grew without limit. | Query strings are stripped from the log. The log rotates at 2 MB. |
| S6 | Medium | Ollama `:cloud` / `-cloud` models run on ollama.com. Nothing stopped the app from using one. | Cloud tags are refused, including in the custom tag setting. |
| S7 | Low | The Edge `--app` window used your normal Edge profile. Browser extensions could read the page (your transactions) and sync could pick it up. | Edge opens with its own profile in `data\browser-profile`, with no extensions and sync turned off. |
| S8 | Low | The Python and Ollama installers were accepted if any valid signature was present. | Python must be signed by the Python Software Foundation. The Ollama signer is printed. Python now comes from a private, signature-checked embedded copy. |

Checked and fine: the server binds to `127.0.0.1`. The Host header check blocks DNS rebinding. All SQL
uses parameters (no injection). The markdown renderer escapes HTML before it adds tags, so model output
cannot inject script.

## 2. Does everything stay local?

Yes, after the fixes above (S1, S2, S6). The only network use is installing (python.org, ollama.com,
the Ollama model registry) and the in-app **Download** button for a model. That button asks you first.
Chat, CSV import and all calculations stay on 127.0.0.1. `OLLAMA_NO_CLOUD=1` is still set for Ollama.

## 3. Backend reliability and error handling

| # | Sev | v1.3 problem | Fix |
|---|---|---|---|
| B1 | High | `num_predict: 1800` covers **thinking + answer**. At Medium/XHigh, Qwen3.8 often uses more than 1,800 tokens just thinking (the Ollama issue below measured about 12k tokens at XHigh), so the reply came back empty: "I couldn't formulate a response". | Output budget per effort level (2k / 4k / 8k / up to 24k), sized to fit the context. A warning shows if the reply is cut off. |
| B2 | High | Non-streaming request with a 240 s timeout. A 27B model half on the CPU, thinking at XHigh, takes far longer, so long answers always timed out. Nothing appeared until the end, and there was no way to stop. | Streaming: the answer and the live "Thinking…" panel appear as they're generated. A Stop button cancels generation in Ollama. Timeout is 15 min of silence. |
| B3 | High | History (12 messages × up to 5,000 chars) plus the system prompt could exceed `num_ctx` 8192. Ollama then silently drops the *start* of the prompt, which is the system prompt with the rules. | History is trimmed to fit the context. Messages too long for the context get a clear error. |
| B4 | Medium | GET handlers had no try/except. `?limit=abc` killed the response with no reply. | All handlers return JSON errors. |
| B5 | Medium | `get_db()` connections were never closed (`with conn` only commits). | A context manager closes every connection. |
| B6 | Medium | Hand-written multipart parser. | Upload is now the raw file body, so no multipart parsing at all. |
| B7 | Medium | Undo-import matched rows by file name and timestamp. | Rows carry an `import_id`. Old rows still undo the old way. |
| B8 | Low | A fatal startup error closed the console before you could read it. | The error is shown and the window waits for Enter. Also written to `logs\app.log`. |

## 4. Ollama and Qwen3.8 27B compatibility

* Reading `/api/show` for the thinking levels was right. Ollama issue
  [#18632](https://github.com/ollama/ollama/issues/18632) confirms Qwen3.8 27B reports
  `[false, "low", "medium", "xhigh"]`, and that `"high"`/`"max"` are **silently** treated as `medium`.
  The literal `"xhigh"` works. 2.0 only ever sends values the model reports.
* v1.3 kept **one cache for one model**, and fell back to Qwen3.8's levels for any model. Sending
  `"low"` to a model with on/off thinking can fail. 2.0 caches per model. If a model reports
  `thinking` in its capabilities but no levels, it treats thinking as on/off.
* Tools are only sent if the model lists `tools` and you have imported data (B9: before, the model
  could "call" a database tool on an empty database and answer "$0.00").
* The native `/api/chat` is used, not the OpenAI-compatible endpoint (where `xhigh` is rewritten to
  `max`, issue #18943).
* `keep_alive: 30m` keeps the model loaded between messages. Before, Ollama unloaded it after 5 idle
  minutes, and the next message had to reload 18 GB.

## 5. Reasoning effort (automatic and manual)

| # | Sev | Problem | Fix |
|---|---|---|---|
| R1 | Medium | The "simple question → OFF" check ran **before** the harder signals. "What is the difference between TCP and UDP" got OFF, even though "difference between" is in the Medium list. | Order is now: greeting → XHigh signals → Medium signals → finance (Low) → simple lookup/arithmetic (Off) → Low. |
| R2 | Low | Any digit–digit pattern counted as "simple math" (dates like 2024-01-05, "versions 3-4"). | Only messages that are mostly arithmetic count. |
| R3 | Low | The XHigh budget (see B1) made XHigh pointless. | Fixed by B1. The UI says XHigh works best with a 16K+ context. |

## 6. GPU/CPU hybrid configuration

* The approach was right: let Ollama place layers itself, with no fixed `num_gpu`.
* Added `OLLAMA_FLASH_ATTENTION=1` and `OLLAMA_KV_CACHE_TYPE=q8_0`. This halves the memory the
  conversation (KV cache) needs, which leaves room for more model layers on the 8 GB GPU.
* Stopped forcing `OLLAMA_CONTEXT_LENGTH` for the whole user account. The app sends `num_ctx` per
  model, which you can change in the UI (4K–32K).
* The app shows the real GPU/CPU split from `/api/ps`. `CHECK_GPU_SPLIT.bat` still works too.
* **New model, and why:** a dense 27B model on an RTX 2070 (8 GB) puts most of its layers on the CPU,
  and every token has to go through all 27B weights. Expect a few tokens per second. **Qwen3.6
  35B-A3B** is a mixture-of-experts model: only about 3B parameters are active per token, so even with
  most of it in your 64 GB of RAM it should run several times faster, while staying a strong
  all-round model with tools and thinking support. It is the default. Qwen3.8 27B is one click
  away in the **Model** menu.

## 7. Financial calculations and CSV import

| # | Sev | Problem | Fix |
|---|---|---|---|
| F1 | High | Every positive amount became "Income", so **refunds were counted as income** and spending was not reduced. | A positive amount in a spending category (Shopping, Restaurants, …, or the new "Refunds") lowers spending. Net still equals income minus spending. |
| F2 | High | Date phrases: `"ever" in q` matched "every", "never", "however", "several". So "how much did I spend this month on **every**thing" became all-time. | Word-boundary matching. Explicit periods are checked first. |
| F3 | High | The model's own date range was trusted. Models often get the year wrong for "this month" or "last year". | If your message names a period, the app's own reading of it wins. Added: today, yesterday, this/last week, "in March 2024", "during 2024", "since …", ISO ranges. |
| F4 | High | Column detection by prefix: with no exact match, "Transaction **Date**" became the *description* column (alias "transaction"), and "**Value** Date" became the *amount* column. | Columns already used are excluded, and header words that don't fit (date, balance, card, number…) are rejected. Tests cover both cases. |
| F5 | High | `Decimal("Infinity")` / `"NaN"` in an amount crashed the whole import (OverflowError → HTTP 500). | Strict number check. Bad rows are skipped and counted. |
| F6 | Medium | Category keywords were substring matches: "rent" matched "current" and "car **rent**al" (→ Housing), "shell" matched "shellfish". | Whole-word matching (plurals and possessives allowed). |
| F7 | Medium | "Last 3 months" was 90 days. | Calendar months. |
| F8 | Medium | `monthly_spending` used `ORDER BY month LIMIT 50`, so long histories showed the **oldest** 50 months. | Newest 120 months, shown in date order. |
| F9 | Medium | `top_merchants` grouped by the raw description. Store numbers and reference codes split one merchant into many rows. | A cleaned merchant name ("STARBUCKS #1234 SEATTLE" → "starbucks"). Category corrections now apply to that merchant's existing rows too. |
| F10 | Medium | `include_transfers: "false"` (a string, which models send) became `True`. | Proper boolean parsing. |
| F11 | Medium | Average monthly spending divided by months *with activity* and truncated. A quiet month made the average too high. | Divides by calendar months in the period and rounds half-up. Months with activity are still reported. |
| F12 | Medium | Not supported: CR/DR suffixes, European `1.234,56`, UTF-16 files, header lines above the table, header-less exports (e.g. Wells Fargo), "Type = Debit/Credit" columns, DD/MM dates (rows were silently skipped or dates swapped). | All supported. Date order is auto-detected (shown after import) or can be set by hand. |
| F13 | Low | A blank Debit+Credit row was checked against the wrong column. | Fixed, and tested. |
| F14 | Low | `LIKE` wildcards (`%`, `_`) in search text weren't escaped. | Escaped. |
| F15 | Low | `min_amount: "abc"` from the model → unhandled `InvalidOperation`. | Clear error message. |

Duplicate detection uses **the same fingerprint as v1.3**, so re-importing files you already imported
still finds the duplicates.

## 8. Windows install and startup

| # | Sev | Problem | Fix |
|---|---|---|---|
| W1 | High | `python.path` was written in ANSI and read by `cmd` in the OEM code page. A Windows user name with an accent (José, Zoë…) made START.bat fail with "Python was not found". | Shortcuts point straight at `python.exe app.py` (Unicode-safe). Python is a private copy in `LocalBankingAI\python`, so no PATH, Store-stub or py-launcher issues. |
| W2 | Medium | Windows PowerShell 5.1 runs `2>$null` on a native program with `ErrorActionPreference=Stop`, and any stderr output becomes a terminating error. | Native calls are wrapped. |
| W3 | Medium | Non-ASCII characters (… and —) in a BOM-less `.ps1`. PowerShell 5.1 reads them as ANSI, so they showed as garbage text. | Installer is pure ASCII. |
| W4 | Medium | Double-clicking INSTALL.bat *inside* the ZIP failed confusingly. | Detected, with a "Extract All first" message. Downloaded files are also unblocked. |
| W5 | Medium | The disk check only looked at the install drive, not where Ollama stores models. | Checks the model store drive per model, and skips a model that won't fit instead of failing. |
| W6 | Medium | If an already installed Ollama was too old for the model, the pull just failed. | On a failed pull, Ollama is updated once and the pull is retried. |
| W7 | Low | START.bat's `( … )` blocks break on paths with parentheses. | Rewritten with `goto`. |
| W8 | Low | Closing the app's console could also kill an `ollama serve` the app had started. | The app starts Ollama detached, and starts it itself if needed (START.bat no longer polls with PowerShell). |
| W9 | Low | The installer restarted Ollama every time. | Only when its settings actually changed. Also: Start menu shortcut, and `logs\install.log` for troubleshooting. |

## 9. Performance and memory

* Streaming (B2) and `keep_alive` remove the main delays users notice.
* Flash attention and the q8 KV cache (section 6) save memory.
* The 5 s status poll and `/api/show` are cached (5 s / 5 min).
* The transaction search box is debounced. The merchant index makes grouping cheap.

## 10. Other bugs and UI improvements

* Markdown: `_` in identifiers (`my_var_name`) became italics. Code blocks, lists and headings
  weren't rendered. All fixed, with a Copy button on code blocks.
* The status poll never showed "not ready" again once it had been ready. Fixed.
* The undo button disappeared after reloading the page. It now shows whenever an import exists.
* The chat survives a page reload (session storage).
* Tokens/second and the model name are shown under each reply.

## Added after the review

- Pictures are stored with saved chats (data URLs, validated) and travel with Send to chat; the most recent picture in a chat is re-sent to vision models. Word export: the chat model calls create_word_document (only when the message mentions Word/docx/document/export); the .docx is written to Downloads (stdlib zip/XML, checked in LibreOffice). Word reading: .docx tables keep cells; old .doc read through a small OLE + piece-table parser.

- Cross-chat: named chats (auto title, renamable), @[Title] mentions pull another saved chat in as context, model tools list_chats/read_chat/send_to_chat (send only when the user message asks to send/share/pass), and a Send to chat button. Lookups stay inside the current mode, so Money chats never reach Chat. Documents are stored with chats so they travel; pictures are not stored.

* **Separate Chat and Money modes.** Chat mode is a plain assistant: no banking tools, no bank data in
  its prompt, no finance fallbacks. Money mode has the import, overview, categories and transactions,
  plus its own money-management chat that always uses exact calculations. Each mode keeps its own history.

* **Artifacts.** HTML/SVG code blocks get a Run button. The page is served from `/artifact/<random id>`
  with a CSP `sandbox` (opaque origin) and `connect-src 'none'`, inside a sandboxed iframe: it can't
  read the app, its API or your data, and can't reach the network. Copy, Save (any language, e.g. `.ps1`)
  and Save .html buttons are on every code block.
* **Attachments.** Up to 4 pictures (shrunk to 1568 px JPEG in the browser, sent only to the local model,
  and only if the model reports vision) and text/code/CSV/Markdown/.docx documents (text extracted
  locally, 400,000 character limit). PDFs are refused with an explanation.
* **Saved chats.** Stored in the local SQLite database (`chats` table), per mode, with a History panel
  to reopen or delete them.

## Not verified

* I could not run the Windows installer or the real models here (no Windows machine, no GPU). The
  PowerShell parses cleanly with PowerShell 7, and the app was tested end to end in a browser against
  a simulated Ollama.
* The `qwen3.6:35b-a3b` tag and its ~23 GB size come from the Ollama library listing. If Ollama ever
  renames it, put the new tag in `data\settings.json` → `"model_tags": {"fast": "new-tag"}` and click
  Download in the app.
