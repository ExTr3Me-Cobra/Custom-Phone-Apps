#!/usr/bin/env python3
"""Local AI Studio - private local chat (Ollama) with optional CSV finance tools.

Standard library only, so it runs on the small embedded Python the installer sets up.
"""
from __future__ import annotations

import csv
import base64
import hashlib
import html as html_lib
import io
import json
import os
import re
import secrets
import shutil
import sqlite3
import subprocess
import sys
import threading
import time
import traceback
import webbrowser
import zipfile
from collections import Counter, OrderedDict
from contextlib import contextmanager
from datetime import date, datetime, timedelta
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qs, unquote, urlparse
from urllib.request import ProxyHandler, Request, build_opener

APP_NAME = "Local AI Studio"
APP_VERSION = "2.0.0"
HOST = "127.0.0.1"


def _env_port(names: tuple[str, ...], default: int) -> int:
    for name in names:
        raw = (os.environ.get(name) or "").strip()
        if raw.isdigit() and 1 <= int(raw) <= 65535:
            return int(raw)
    return default


PORT = _env_port(("LOCAL_AI_STUDIO_PORT", "LOCAL_BANKING_AI_PORT"), 8765)


def _ollama_port() -> int:
    explicit = _env_port(("LOCAL_AI_STUDIO_OLLAMA_PORT",), 0)
    if explicit:
        return explicit
    # OLLAMA_HOST is Ollama's *listen* setting (often "0.0.0.0" or "0.0.0.0:11434", no scheme).
    # Only its port is used. The app always talks to Ollama over loopback so prompts and
    # financial data can never be sent to another machine.
    m = re.search(r":(\d{2,5})/?$", (os.environ.get("OLLAMA_HOST") or "").strip())
    if m and 1 <= int(m.group(1)) <= 65535:
        return int(m.group(1))
    return 11434


OLLAMA_URL = f"http://127.0.0.1:{_ollama_port()}"
# Never route local Ollama traffic through a system/corporate proxy (urllib would otherwise
# honour HTTP(S)_PROXY and the Windows Internet Settings proxy).
_OPENER = build_opener(ProxyHandler({}))

MAX_UPLOAD_BYTES = 50 * 1024 * 1024
MAX_MESSAGE_CHARS = 60_000
MAX_ATTACHED_TEXT = 400_000      # characters of attached documents per message
MAX_IMAGES = 4
MAX_IMAGE_B64 = 8 * 1024 * 1024  # per image, base64 characters
MAX_DOC_UPLOAD = 20 * 1024 * 1024
MAX_ARTIFACT_BYTES = 3 * 1024 * 1024
MAX_HISTORY_ITEMS = 40
MAX_CSV_ROWS = 500_000

BASE_DIR = Path(__file__).resolve().parent
DATA_DIR = BASE_DIR / "data"
DB_PATH = DATA_DIR / "transactions.sqlite3"
SETTINGS_PATH = DATA_DIR / "settings.json"
STATIC_DIR = BASE_DIR / "static"
LOG_DIR = BASE_DIR / "logs"

STATIC_FILES = {
    "/": ("index.html", "text/html; charset=utf-8"),
    "/index.html": ("index.html", "text/html; charset=utf-8"),
    "/static/app.js": ("app.js", "text/javascript; charset=utf-8"),
    "/static/style.css": ("style.css", "text/css; charset=utf-8"),
}

# --------------------------------------------------------------------------------------
# Models
# --------------------------------------------------------------------------------------
MODELS: dict[str, dict] = {
    "fast": {
        "tag": "qwen3.6:35b-a3b",
        "label": "Qwen3.6 35B-A3B",
        "short": "Fast",
        "description": "Mixture-of-experts: 35B total but only ~3B active per token, so it stays quick "
                       "even with most of it in system RAM. Best everyday fit for an 8 GB GPU + 64 GB RAM.",
        "size_gb": 23,
        "default_ctx": 16384,
        "fallback_thinking": [False, True],
    },
    "quality": {
        "tag": "qwen3.8:27b",
        "label": "Qwen3.8 27B",
        "short": "Max quality",
        "description": "Dense 27B: every token uses all 27B weights, so it is several times slower when "
                       "it does not fit in VRAM. Use it when answer quality matters more than speed.",
        "size_gb": 18,
        "default_ctx": 8192,
        "fallback_thinking": [False, "low", "medium", "xhigh"],
    },
}
DEFAULT_MODEL_ID = "fast"
ALLOWED_CTX = (4096, 8192, 16384, 32768)
TAG_RE = re.compile(r"^[a-z0-9][a-z0-9._/-]{0,100}(?::[a-z0-9][a-z0-9._-]{0,60})?$")

EFFORTS = ("auto", "off", "low", "medium", "xhigh")
# Output budgets (tokens, thinking included) per effort tier.
EFFORT_OUTPUT = {"off": 2048, "low": 4096, "medium": 8192, "xhigh": 24576}

# --------------------------------------------------------------------------------------
# Categories
# --------------------------------------------------------------------------------------
CATEGORIES = [
    "Income", "Transfers", "Housing", "Utilities", "Groceries", "Restaurants",
    "Gas & Transportation", "Shopping", "Entertainment", "Health", "Insurance",
    "Fees", "Travel", "Education", "Personal Care", "Refunds", "Other",
]
# Categories that are always spending. A positive amount in one of these is a refund and
# reduces spending instead of counting as income.
EXPENSE_CATEGORIES = [c for c in CATEGORIES if c not in ("Income", "Transfers", "Other")]
_EXP_SQL = "(" + ",".join("'" + c.lower().replace("'", "''") + "'" for c in EXPENSE_CATEGORIES) + ")"
IS_TRANSFER = "LOWER(category) LIKE '%transfer%'"


def spend_cond(include_transfers: bool = False) -> str:
    base = f"(amount_cents < 0 OR LOWER(category) IN {_EXP_SQL})"
    return base if include_transfers else f"(NOT {IS_TRANSFER} AND {base})"


def income_cond(include_transfers: bool = False) -> str:
    base = f"(amount_cents > 0 AND LOWER(category) NOT IN {_EXP_SQL})"
    return base if include_transfers else f"(NOT {IS_TRANSFER} AND {base})"


CATEGORY_ALIASES = {
    "food": ["groceries", "restaurants"],
    "food and dining": ["groceries", "restaurants"],
    "food & dining": ["groceries", "restaurants"],
    "dining": ["restaurants"],
    "eating out": ["restaurants"],
    "gas": ["gas & transportation"],
    "fuel": ["gas & transportation"],
    "transportation": ["gas & transportation"],
    "transport": ["gas & transportation"],
    "medical": ["health"],
    "healthcare": ["health"],
    "subscriptions": ["entertainment"],
    "rent": ["housing"],
    "bills": ["utilities"],
}

CATEGORY_RULES = [
    ("Transfers", ["transfer", "xfer", "online banking transfer", "external transfer", "account transfer",
                   "credit card payment", "card payment", "loan payment", "autopay payment", "payment thank you"]),
    ("Income", ["payroll", "direct dep", "direct deposit", "salary", "interest paid", "interest payment",
                "dividend", "tax refund", "irs treas"]),
    ("Refunds", ["refund", "return credit", "reversal", "chargeback"]),
    ("Housing", ["rent", "mortgage", "property management", "landlord", "hoa"]),
    ("Utilities", ["electric", "energy", "power", "water bill", "gas bill", "internet", "comcast", "xfinity",
                   "verizon", "t-mobile", "at&t", "spectrum", "cell phone", "phone bill", "utility", "utilities"]),
    ("Groceries", ["grocery", "groceries", "market basket", "hannaford", "price chopper", "shaws", "aldi",
                   "whole foods", "trader joe", "walmart grocery", "kroger", "safeway", "publix", "wegmans",
                   "stop & shop", "stop and shop", "food lion", "h-e-b", "heb"]),
    ("Restaurants", ["restaurant", "mcdonald", "wendy", "burger king", "taco bell", "subway", "chipotle",
                     "dunkin", "starbucks", "pizza", "doordash", "ubereats", "uber eats", "grubhub", "panera",
                     "chick-fil-a", "kfc", "domino", "cafe", "coffee", "diner", "grill"]),
    ("Gas & Transportation", ["shell", "exxon", "exxonmobil", "mobil", "sunoco", "cumberland", "gas station",
                              "fuel", "chevron", "bp", "citgo", "irving", "speedway", "wawa", "uber", "lyft",
                              "transit", "parking", "toll", "ez pass", "e-zpass", "metro"]),
    ("Entertainment", ["steam", "playstation", "xbox", "nintendo", "spotify", "netflix", "hulu", "disney plus",
                       "disney+", "youtube premium", "hbo", "max.com", "movie", "cinema", "theater",
                       "theatre", "ticketmaster", "amc"]),
    ("Health", ["pharmacy", "cvs", "walgreens", "rite aid", "doctor", "dentist", "dental", "hospital",
                "medical", "clinic", "urgent care", "optometrist"]),
    ("Insurance", ["insurance", "geico", "progressive", "state farm", "allstate", "liberty mutual"]),
    ("Fees", ["service fee", "overdraft", "late fee", "atm fee", "maintenance fee", "monthly fee",
              "foreign transaction fee", "nsf fee"]),
    ("Travel", ["hotel", "motel", "airline", "airlines", "airbnb", "marriott", "hilton", "car rental",
                "expedia", "delta air", "united air", "jetblue", "southwest air"]),
    ("Education", ["school", "college", "university", "tuition", "textbook", "coursera", "udemy"]),
    ("Personal Care", ["barber", "haircut", "salon", "gym", "fitness", "planet fitness", "spa"]),
    ("Shopping", ["amazon", "amzn", "ebay", "etsy", "best buy", "target", "home depot", "lowe's", "lowes",
                  "costco", "walmart", "wal-mart", "sam's club", "kohl's", "tj maxx", "marshalls", "ikea"]),
]


def _kw_pattern(keyword: str) -> re.Pattern:
    # Whole-word match with an optional plural/possessive, so "rent" does not match "current"
    # or "car rental", and "mcdonald" still matches "McDonalds" and "McDonald's".
    return re.compile(r"(?<![a-z0-9])" + re.escape(keyword) + r"(?:'?s)?(?![a-z0-9])")


_CATEGORY_PATTERNS = [(cat, [_kw_pattern(k) for k in kws]) for cat, kws in CATEGORY_RULES]
_CANONICAL = {c.lower(): c for c in CATEGORIES}

# --------------------------------------------------------------------------------------
# Logging
# --------------------------------------------------------------------------------------
_LOG_LOCK = threading.Lock()


def log(message: str) -> None:
    try:
        with _LOG_LOCK:
            LOG_DIR.mkdir(parents=True, exist_ok=True)
            path = LOG_DIR / "app.log"
            if path.exists() and path.stat().st_size > 2 * 1024 * 1024:
                os.replace(path, LOG_DIR / "app.log.1")
            with path.open("a", encoding="utf-8") as f:
                f.write(f"[{datetime.now().isoformat(timespec='seconds')}] {message}\n")
    except Exception:
        pass


# --------------------------------------------------------------------------------------
# Settings
# --------------------------------------------------------------------------------------
_SETTINGS_LOCK = threading.Lock()


def _default_settings() -> dict:
    return {"model": DEFAULT_MODEL_ID, "num_ctx": {k: v["default_ctx"] for k, v in MODELS.items()},
            "keep_alive": "30m", "model_tags": {}}


def load_settings() -> dict:
    s = _default_settings()
    try:
        raw = json.loads(SETTINGS_PATH.read_text(encoding="utf-8"))
        if isinstance(raw, dict):
            if raw.get("model") in MODELS:
                s["model"] = raw["model"]
            if isinstance(raw.get("num_ctx"), dict):
                for k, v in raw["num_ctx"].items():
                    if k in MODELS and v in ALLOWED_CTX:
                        s["num_ctx"][k] = v
            if isinstance(raw.get("keep_alive"), str) and re.fullmatch(r"-?\d{1,4}[smh]?|0", raw["keep_alive"]):
                s["keep_alive"] = raw["keep_alive"]
            if isinstance(raw.get("model_tags"), dict):
                for k, v in raw["model_tags"].items():
                    if k in MODELS and isinstance(v, str) and is_allowed_tag(v):
                        s["model_tags"][k] = v
    except FileNotFoundError:
        pass
    except Exception as e:
        log(f"Settings file unreadable, using defaults: {type(e).__name__}")
    return s


def save_settings(s: dict) -> None:
    with _SETTINGS_LOCK:
        DATA_DIR.mkdir(parents=True, exist_ok=True)
        tmp = SETTINGS_PATH.with_suffix(".tmp")
        tmp.write_text(json.dumps(s, indent=2), encoding="utf-8")
        os.replace(tmp, SETTINGS_PATH)


def is_allowed_tag(tag: str) -> bool:
    t = (tag or "").strip().lower()
    # ":cloud" / "-cloud" models run on ollama.com servers, which would send prompts off this PC.
    return bool(TAG_RE.fullmatch(t)) and "cloud" not in t.split(":")[-1] and not t.endswith("-cloud")


def model_tag(model_id: str, settings: dict | None = None) -> str:
    settings = settings or load_settings()
    return settings["model_tags"].get(model_id) or MODELS[model_id]["tag"]


# --------------------------------------------------------------------------------------
# Database
# --------------------------------------------------------------------------------------
@contextmanager
def db():
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(DB_PATH, timeout=30)
    conn.row_factory = sqlite3.Row
    try:
        conn.execute("PRAGMA foreign_keys = ON")
        with conn:  # commit on success, roll back on error
            yield conn
    finally:
        conn.close()


def initialize_db() -> None:
    with db() as conn:
        conn.execute("PRAGMA journal_mode = WAL")
        conn.execute("""
            CREATE TABLE IF NOT EXISTS transactions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                txn_date TEXT NOT NULL,
                description TEXT NOT NULL,
                amount_cents INTEGER NOT NULL,
                category TEXT NOT NULL DEFAULT 'Other',
                account TEXT NOT NULL DEFAULT '',
                source_file TEXT NOT NULL DEFAULT '',
                fingerprint TEXT NOT NULL UNIQUE,
                imported_at TEXT NOT NULL
            )
        """)
        conn.execute("""
            CREATE TABLE IF NOT EXISTS merchant_rules (
                merchant_key TEXT PRIMARY KEY,
                category TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
        """)
        conn.execute("""
            CREATE TABLE IF NOT EXISTS import_log (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                source_file TEXT NOT NULL,
                file_hash TEXT NOT NULL,
                imported_at TEXT NOT NULL,
                rows_seen INTEGER NOT NULL,
                rows_added INTEGER NOT NULL,
                rows_duplicate INTEGER NOT NULL,
                rows_skipped INTEGER NOT NULL
            )
        """)
        cols = {r["name"] for r in conn.execute("PRAGMA table_info(transactions)")}
        if "merchant" not in cols:
            conn.execute("ALTER TABLE transactions ADD COLUMN merchant TEXT NOT NULL DEFAULT ''")
        if "import_id" not in cols:
            conn.execute("ALTER TABLE transactions ADD COLUMN import_id INTEGER")
        missing = conn.execute("SELECT id, description FROM transactions WHERE merchant = ''").fetchall()
        if missing:
            conn.executemany("UPDATE transactions SET merchant=? WHERE id=?",
                             [(clean_merchant(r["description"]), r["id"]) for r in missing])
        conn.execute("CREATE INDEX IF NOT EXISTS idx_txn_date ON transactions(txn_date)")
        conn.execute("CREATE INDEX IF NOT EXISTS idx_txn_category ON transactions(category)")
        conn.execute("CREATE INDEX IF NOT EXISTS idx_txn_merchant ON transactions(merchant)")
        conn.execute("CREATE INDEX IF NOT EXISTS idx_txn_import ON transactions(import_id)")
        conn.execute("CREATE INDEX IF NOT EXISTS idx_import_hash ON import_log(file_hash)")
        conn.execute("""
            CREATE TABLE IF NOT EXISTS chats (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                mode TEXT NOT NULL,
                title TEXT NOT NULL,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL,
                messages TEXT NOT NULL
            )
        """)
        conn.execute("CREATE INDEX IF NOT EXISTS idx_chats_mode ON chats(mode, updated_at)")
        if "title_custom" not in {r["name"] for r in conn.execute("PRAGMA table_info(chats)")}:
            conn.execute("ALTER TABLE chats ADD COLUMN title_custom INTEGER NOT NULL DEFAULT 0")


# --------------------------------------------------------------------------------------
# Parsing helpers
# --------------------------------------------------------------------------------------
def money(cents: int) -> str:
    cents = int(cents or 0)
    sign = "-" if cents < 0 else ""
    a = abs(cents)
    return f"{sign}${a // 100:,}.{a % 100:02d}"


_NUM_RE = re.compile(r"(?:\d+(?:\.\d*)?|\.\d+)")


def parse_money(value) -> int | None:
    """Parse a bank amount into integer cents. Returns None for anything not clearly a number."""
    if value is None:
        return None
    s = str(value).strip().replace("\u2212", "-").replace("\u00a0", " ")
    if not s or s.lower() in {"n/a", "na", "none", "null", "-", "--"}:
        return None
    negative = False
    m = re.search(r"\s*(?<![A-Za-z])(CR|DR|DB)\.?$", s, re.I)
    if m:
        negative = m.group(1).upper() in ("DR", "DB")
        s = s[:m.start()].strip()
    if s.startswith("(") and s.endswith(")"):
        negative = True
        s = s[1:-1].strip()
    s = re.sub(r"(?i)usd|us\$|\$", "", s).replace(" ", "")
    if s.endswith("-"):
        negative = True
        s = s[:-1]
    if s.startswith("-"):
        negative = True
        s = s[1:]
    elif s.startswith("+"):
        s = s[1:]
    # European format: 1.234,56 or 12,50 (comma decimal with exactly 1-2 digits after it)
    if re.fullmatch(r"\d{1,3}(?:\.\d{3})+,\d{1,2}", s) or re.fullmatch(r"\d+,\d{1,2}", s):
        s = s.replace(".", "").replace(",", ".")
    else:
        if not re.fullmatch(r"\d{1,3}(?:,\d{3})+(?:\.\d*)?|[\d.]+", s):
            return None
        s = s.replace(",", "")
    if not _NUM_RE.fullmatch(s):
        return None
    try:
        d = Decimal(s)
    except InvalidOperation:
        return None
    cents = int((d * 100).quantize(Decimal("1"), rounding=ROUND_HALF_UP))
    return -cents if negative else cents


_DATE_FORMATS_MDY = ["%m/%d/%Y", "%m/%d/%y", "%m-%d-%Y", "%m-%d-%y", "%m.%d.%Y"]
_DATE_FORMATS_DMY = ["%d/%m/%Y", "%d/%m/%y", "%d-%m-%Y", "%d-%m-%y", "%d.%m.%Y", "%d.%m.%y"]
_DATE_FORMATS_OTHER = ["%Y/%m/%d", "%Y.%m.%d", "%Y%m%d", "%d-%b-%Y", "%d-%b-%y", "%d %b %Y", "%d %B %Y",
                       "%b %d, %Y", "%B %d, %Y", "%b %d %Y", "%B %d %Y", "%b-%d-%Y"]


def parse_date(value, dayfirst: bool = False) -> str | None:
    if value is None:
        return None
    s = re.sub(r"\s+", " ", str(value).strip())
    if not s:
        return None
    result = None
    if re.match(r"^\d{4}-\d{2}-\d{2}", s):
        try:
            result = datetime.fromisoformat(s[:10]).date()
        except ValueError:
            return None
    else:
        # Drop a trailing time ("01/31/2024 13:45", "01/31/2024 1:45:00 PM").
        core = re.sub(r"[ T]\d{1,2}:\d{2}(?::\d{2})?(?:\.\d+)?\s*(?:[AaPp][Mm])?(?:\s*[A-Z]{2,4}|Z|[+-]\d{2}:?\d{2})?$", "", s)
        formats = (_DATE_FORMATS_DMY + _DATE_FORMATS_MDY if dayfirst else _DATE_FORMATS_MDY + _DATE_FORMATS_DMY) + _DATE_FORMATS_OTHER
        for fmt in formats:
            try:
                result = datetime.strptime(core, fmt).date()
                break
            except ValueError:
                continue
    if result is None or not (1970 <= result.year <= date.today().year + 1):
        return None
    return result.isoformat()


def detect_dayfirst(values: list[str]) -> bool | None:
    """True if numeric dates are DD/MM, False if MM/DD, None if no evidence."""
    first_big = second_big = False
    for v in values:
        m = re.match(r"^\s*(\d{1,2})[/.-](\d{1,2})[/.-]\d{2,4}", str(v))
        if not m:
            continue
        a, b = int(m.group(1)), int(m.group(2))
        if a > 12 >= b:
            first_big = True
        elif b > 12 >= a:
            second_big = True
    if first_big and not second_big:
        return True
    if second_big and not first_big:
        return False
    return None


def norm_header(value: str) -> str:
    return re.sub(r"[^a-z0-9]+", " ", (value or "").strip().lower()).strip()


def find_column(headers: list[str], aliases: list[str], exclude: set[int] | None = None,
                reject_words: tuple[str, ...] = ()) -> int | None:
    exclude = exclude or set()
    normalized = [norm_header(h) for h in headers]
    for alias in aliases:
        a = norm_header(alias)
        for i, h in enumerate(normalized):
            if i not in exclude and h == a:
                return i
    for alias in aliases:
        a = norm_header(alias)
        if len(a) <= 3:
            continue
        for i, h in enumerate(normalized):
            if i in exclude or not h.startswith(a + " "):
                continue
            if any(w in h.split() for w in reject_words):
                continue
            return i
    return None


def merchant_key(description: str) -> str:
    return re.sub(r"[^a-z0-9]+", " ", (description or "").casefold()).strip()


_MERCHANT_PREFIX = re.compile(
    r"^(?:(?:pos|debit|dbt|crd|card|checkcard|check|visa|mastercard|purchase|recurring|preauthorized|"
    r"authorized|ach|online|web|pmt|withdrawal|point|of|sale|tst|sq|paypal|on)\s+)+")


def clean_merchant(description: str) -> str:
    """Normalise a bank description to a merchant name, so 'STARBUCKS #1234 SEATTLE' and
    'STARBUCKS #987 BOSTON' group together for top-merchant lists and remembered categories."""
    s = (description or "").casefold()
    s = re.sub(r"purchase authorized on \d{1,2}/\d{1,2}", " ", s)
    s = re.sub(r"\b\d{1,2}/\d{1,2}(?:/\d{2,4})?\b", " ", s)
    s = re.sub(r"[#*]\s*[a-z0-9]*\d[a-z0-9]*", " ", s)
    s = re.sub(r"\b[a-z]*\d[a-z0-9]*\b", " ", s)
    s = re.sub(r"[^a-z&'+ -]+", " ", s)
    s = re.sub(r"\s+", " ", s).strip(" -")
    s = _MERCHANT_PREFIX.sub("", s + " ").strip()
    words = s.split()
    return " ".join(words[:4]) if words else merchant_key(description)


def suggest_category(description: str, amount_cents: int, source_category: str = "") -> str:
    if source_category and source_category.strip():
        raw = source_category.strip()
        return _CANONICAL.get(raw.lower(), raw[:50])
    text = (description or "").lower()
    for category, patterns in _CATEGORY_PATTERNS:
        if any(p.search(text) for p in patterns):
            if amount_cents > 0 and category in ("Housing",):
                continue  # e.g. rent *received*: let it fall through to Income
            if amount_cents < 0 and category == "Income":
                continue
            return category
    if amount_cents > 0:
        if re.search(r"\b(zelle|venmo|cash app|paypal)\b", text):
            return "Transfers"
        return "Income"
    return "Other"


def _decode_csv(file_bytes: bytes) -> str:
    if file_bytes[:2] in (b"\xff\xfe", b"\xfe\xff"):
        return file_bytes.decode("utf-16")
    if len(file_bytes) > 3 and file_bytes[1:2] == b"\x00" and file_bytes[3:4] == b"\x00":
        return file_bytes.decode("utf-16-le")
    for enc in ("utf-8-sig", "cp1252", "latin-1"):
        try:
            return file_bytes.decode(enc)
        except UnicodeDecodeError:
            continue
    raise ValueError("Could not decode this CSV. Save it as UTF-8 CSV and try again.")


_TYPE_DEBIT = {"debit", "dr", "db", "withdrawal", "withdrawals", "purchase", "payment", "sale", "check", "fee"}
_TYPE_CREDIT = {"credit", "cr", "deposit", "deposits", "refund", "return"}


def _detect_columns(headers: list[str]) -> dict:
    cols: dict = {}
    used: set[int] = set()

    def take(name, aliases, reject=()):
        i = find_column(headers, aliases, used, reject)
        cols[name] = i
        if i is not None:
            used.add(i)

    take("date", ["date", "transaction date", "trans date", "posted date", "posting date", "post date",
                  "effective date", "date posted", "booking date"])
    take("debit", ["debit", "debits", "withdrawal", "withdrawals", "money out", "debit amount", "paid out"],
         ("card", "number", "date", "limit", "credit"))
    take("credit", ["credit", "credits", "deposit", "deposits", "money in", "credit amount", "paid in"],
         ("card", "number", "date", "limit", "debit"))
    take("amount", ["amount", "transaction amount", "net amount", "amount usd", "total amount", "total", "value"],
         ("date", "balance", "fee"))
    take("description", ["description", "transaction description", "payee", "merchant", "merchant name",
                         "name", "details", "memo", "narrative", "original description", "transaction"],
         ("date", "amount", "balance", "number", "id", "type", "code", "category"))
    take("category", ["category", "transaction category"], ("id", "code"))
    take("account", ["account name", "account nickname"])
    take("type", ["transaction type", "type", "debit credit", "dr cr", "cr dr", "credit debit indicator"],
         ("account",))
    return cols


def _columns_ok(cols: dict) -> bool:
    return cols["date"] is not None and cols["description"] is not None and (
        cols["amount"] is not None or cols["debit"] is not None or cols["credit"] is not None)


def _infer_headerless(rows: list[list[str]]) -> dict | None:
    """Some banks (e.g. Wells Fargo) export without a header row. Infer columns by content."""
    sample = [r for r in rows[:60] if r and any(c.strip() for c in r)]
    if len(sample) < 1:
        return None
    width = max(len(r) for r in sample)

    def frac(i, fn):
        vals = [r[i] for r in sample if i < len(r) and r[i].strip()]
        return (sum(1 for v in vals if fn(v)) / len(vals)) if vals else 0.0, vals

    date_i = amount_i = None
    for i in range(width):
        f, _ = frac(i, lambda v: parse_date(v) is not None)
        if f >= 0.8:
            date_i = i
            break
    if date_i is None:
        return None
    for i in range(width):
        if i == date_i:
            continue
        f, vals = frac(i, lambda v: parse_money(v) is not None)
        if f >= 0.9 and len(vals) >= max(1, len(sample) // 2):
            amount_i = i
            break
    if amount_i is None:
        return None
    best, best_len = None, 0.0
    for i in range(width):
        if i in (date_i, amount_i):
            continue
        vals = [r[i] for r in sample if i < len(r)]
        if not vals or sum(1 for v in vals if parse_money(v) is not None) > len(vals) / 2:
            continue
        avg = sum(len(v) for v in vals) / len(vals)
        if avg > best_len:
            best, best_len = i, avg
    if best is None or best_len < 2:
        return None
    return {"date": date_i, "description": best, "amount": amount_i, "debit": None, "credit": None,
            "category": None, "account": None, "type": None}


def parse_csv_bytes(file_bytes: bytes, filename: str, positive_is_expense: bool = False,
                    date_order: str = "auto") -> dict:
    if len(file_bytes) > MAX_UPLOAD_BYTES:
        raise ValueError("The CSV is larger than the 50 MB import limit.")
    if not file_bytes.strip():
        raise ValueError("The CSV file is empty.")
    decoded = _decode_csv(file_bytes).replace("\x00", "")
    sample = decoded[:16384]
    try:
        dialect = csv.Sniffer().sniff(sample, delimiters=",;\t|")
    except csv.Error:
        dialect = csv.excel
    all_rows = [[str(c).strip() for c in r] for r in csv.reader(io.StringIO(decoded), dialect)]
    if len(all_rows) > MAX_CSV_ROWS:
        raise ValueError(f"This CSV has more than {MAX_CSV_ROWS:,} rows. Split it into smaller files.")

    # Find the header row (bank exports often start with a few lines of account info).
    header_idx, cols = None, None
    for i, r in enumerate(all_rows[:30]):
        if not r or not any(r):
            continue
        c = _detect_columns(r)
        if _columns_ok(c):
            header_idx, cols = i, c
            break
    if cols is None:
        cols = _infer_headerless(all_rows)
        if cols is None:
            raise ValueError(
                "I couldn't identify the required CSV columns (a date, a description, and an amount or "
                "debit/credit columns). Your original file has not been changed.")
        width = max(len(r) for r in all_rows if r)
        headers = [f"Column {i + 1}" for i in range(width)]
        data_rows = all_rows
    else:
        headers = all_rows[header_idx]
        data_rows = all_rows[header_idx + 1:]

    def cell(row, idx):
        if idx is None or idx >= len(row):
            return ""
        return row[idx]

    if date_order == "dmy":
        dayfirst = True
    elif date_order == "mdy":
        dayfirst = False
    else:
        dayfirst = bool(detect_dayfirst([cell(r, cols["date"]) for r in data_rows[:2000]]))

    imported_at = datetime.now().isoformat(timespec="microseconds")
    with db() as conn:
        rules = {r["merchant_key"]: r["category"] for r in conn.execute("SELECT merchant_key, category FROM merchant_rules")}

    use_split = cols["debit"] is not None or cols["credit"] is not None
    rows, skipped, total_seen = [], 0, 0
    occurrence: Counter = Counter()
    for row in data_rows:
        if not row or not any(v.strip() for v in row):
            continue
        total_seen += 1
        txn_date = parse_date(cell(row, cols["date"]), dayfirst)
        description = re.sub(r"\s+", " ", cell(row, cols["description"])).strip()
        if not txn_date or not description:
            skipped += 1
            continue
        if use_split:
            raw_d, raw_c = cell(row, cols["debit"]), cell(row, cols["credit"])
            debit, credit = parse_money(raw_d), parse_money(raw_c)
            if debit is None and credit is None:
                # Some exports keep a signed Amount next to empty Debit/Credit columns.
                amt = parse_money(cell(row, cols["amount"])) if cols["amount"] is not None else None
                if amt is None:
                    skipped += 1
                    continue
                amount_cents = -amt if positive_is_expense else amt
            else:
                amount_cents = abs(credit or 0) - abs(debit or 0)
        else:
            amount_cents = parse_money(cell(row, cols["amount"]))
            if amount_cents is None:
                skipped += 1
                continue
            if positive_is_expense:
                amount_cents = -amount_cents
            ttype = norm_header(cell(row, cols["type"])) if cols["type"] is not None else ""
            if ttype in _TYPE_DEBIT:
                amount_cents = -abs(amount_cents)
            elif ttype in _TYPE_CREDIT:
                amount_cents = abs(amount_cents)
        account = cell(row, cols["account"])[:100]
        merchant = clean_merchant(description)
        source_category = cell(row, cols["category"])
        category = (rules.get(merchant) or rules.get(merchant_key(description))
                    or suggest_category(description, amount_cents, source_category))
        # Same formula as v1.x so re-importing an old file is still detected as duplicate.
        key = (txn_date, description.casefold(), amount_cents, account.casefold())
        occurrence[key] += 1
        fp_raw = "|".join([txn_date, description.casefold(), str(amount_cents), account.casefold(), str(occurrence[key])])
        fingerprint = hashlib.sha256(fp_raw.encode("utf-8")).hexdigest()
        rows.append([txn_date, description, amount_cents, category, account, filename[:255], fingerprint,
                     imported_at, merchant])

    file_hash = hashlib.sha256(file_bytes).hexdigest()
    with db() as conn:
        cur = conn.execute("""
            INSERT INTO import_log(source_file, file_hash, imported_at, rows_seen, rows_added, rows_duplicate, rows_skipped)
            VALUES (?, ?, ?, ?, 0, 0, ?)""", (filename[:255], file_hash, imported_at, total_seen, skipped))
        import_id = cur.lastrowid
        before = conn.total_changes
        conn.executemany("""
            INSERT OR IGNORE INTO transactions
            (txn_date, description, amount_cents, category, account, source_file, fingerprint, imported_at, merchant, import_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", [r + [import_id] for r in rows])
        added = conn.total_changes - before
        duplicate = max(0, len(rows) - added)
        conn.execute("UPDATE import_log SET rows_added=?, rows_duplicate=? WHERE id=?", (added, duplicate, import_id))
    name = lambda i: headers[i] if i is not None and i < len(headers) else None  # noqa: E731
    return {"filename": filename, "import_id": import_id, "rows_seen": total_seen, "rows_added": added,
            "rows_duplicate": duplicate, "rows_skipped": skipped, "headers": headers,
            "date_order": "DD/MM" if dayfirst else "MM/DD",
            "detected": {k: name(cols[k]) for k in ("date", "description", "amount", "debit", "credit", "type")}}


# --------------------------------------------------------------------------------------
# Date ranges
# --------------------------------------------------------------------------------------
_MONTHS = {m: i for i, m in enumerate(["january", "february", "march", "april", "may", "june", "july",
                                       "august", "september", "october", "november", "december"], 1)}
_MONTHS.update({k[:3]: v for k, v in list(_MONTHS.items())})
_MONTHS["sept"] = 9


def add_months(d: date, n: int) -> date:
    y, m = divmod(d.month - 1 + n, 12)
    y += d.year
    m += 1
    last = (date(y + (m == 12), m % 12 + 1, 1) - timedelta(days=1)).day
    return date(y, m, min(d.day, last))


def month_end(y: int, m: int) -> date:
    return add_months(date(y, m, 1), 1) - timedelta(days=1)


def default_date_range(question: str, today: date | None = None) -> tuple[str | None, str | None]:
    """Deterministic interpretation of common relative/explicit periods in the user's message."""
    q = re.sub(r"\s+", " ", (question or "").lower())
    today = today or date.today()
    iso = re.findall(r"\b(\d{4}-\d{2}-\d{2})\b", q)
    if len(iso) >= 2:
        try:
            a, b = sorted(date.fromisoformat(x) for x in iso[:2])
            return a.isoformat(), b.isoformat()
        except ValueError:
            pass
    if re.search(r"\btoday\b", q):
        return today.isoformat(), today.isoformat()
    if re.search(r"\byesterday\b", q):
        y = today - timedelta(days=1)
        return y.isoformat(), y.isoformat()
    if re.search(r"\bthis week\b|\bweek to date\b", q):
        return (today - timedelta(days=today.weekday())).isoformat(), today.isoformat()
    if re.search(r"\b(last|previous) week\b", q):
        start = today - timedelta(days=today.weekday() + 7)
        return start.isoformat(), (start + timedelta(days=6)).isoformat()
    if re.search(r"\bthis month\b|\bmonth to date\b|\bmtd\b", q):
        return date(today.year, today.month, 1).isoformat(), today.isoformat()
    if re.search(r"\b(last|previous) month\b", q):
        first = add_months(date(today.year, today.month, 1), -1)
        return first.isoformat(), month_end(first.year, first.month).isoformat()
    if re.search(r"\bthis year\b|\byear to date\b|\bytd\b", q):
        return date(today.year, 1, 1).isoformat(), today.isoformat()
    if re.search(r"\b(last|previous) year\b", q):
        return date(today.year - 1, 1, 1).isoformat(), date(today.year - 1, 12, 31).isoformat()
    m = re.search(r"\b(?:last|past|previous)\s+(\d{1,3}|two|three|four|five|six|seven|eight|nine|ten|twelve)\s+(days?|weeks?|months?|years?)\b", q)
    if m:
        words = {"two": 2, "three": 3, "four": 4, "five": 5, "six": 6, "seven": 7, "eight": 8, "nine": 9, "ten": 10, "twelve": 12}
        n = int(m.group(1)) if m.group(1).isdigit() else words[m.group(1)]
        unit = m.group(2)
        if unit.startswith("day"):
            start = today - timedelta(days=n)
        elif unit.startswith("week"):
            start = today - timedelta(days=7 * n)
        elif unit.startswith("month"):
            start = add_months(today, -n)
        else:
            start = add_months(today, -12 * n)
        return start.isoformat(), today.isoformat()
    m = re.search(r"\b(?:the\s+)?(?:last|past)\s+(day|week|month|year)\b", q)
    if m:
        unit = m.group(1)
        start = {"day": today - timedelta(days=1), "week": today - timedelta(days=7),
                 "month": add_months(today, -1), "year": add_months(today, -12)}[unit]
        return start.isoformat(), today.isoformat()
    month_names = "|".join(sorted(_MONTHS, key=len, reverse=True))
    m = re.search(rf"\b(?:(in|for|during|of|since)\s+)?({month_names})\.?(?:\s+(?:of\s+)?(\d{{4}}))?\b", q)
    if m and (m.group(1) or m.group(3)) and not (m.group(2) == "may" and not m.group(3) and m.group(1) not in ("in", "during", "for")):
        mon = _MONTHS[m.group(2)]
        if m.group(3):
            yr = int(m.group(3))
        else:
            yr = today.year if mon <= today.month else today.year - 1
        if m.group(1) == "since":
            return date(yr, mon, 1).isoformat(), today.isoformat()
        return date(yr, mon, 1).isoformat(), month_end(yr, mon).isoformat()
    m = re.search(r"\b(?:in|for|during|of|since)\s+(19[7-9]\d|20\d\d)\b", q)
    if m:
        yr = int(m.group(1))
        if q[m.start():].startswith("since"):
            return date(yr, 1, 1).isoformat(), today.isoformat()
        return date(yr, 1, 1).isoformat(), date(yr, 12, 31).isoformat()
    return None, None


def _valid_date_arg(value) -> str | None:
    if value in (None, ""):
        return None
    try:
        return date.fromisoformat(str(value).strip()[:10]).isoformat()
    except ValueError:
        raise ValueError("Invalid date; use YYYY-MM-DD.")


def _int_arg(value, default: int, lo: int, hi: int) -> int:
    try:
        n = int(float(value))
    except (TypeError, ValueError):
        n = default
    return max(lo, min(n, hi))


def _bool_arg(value) -> bool:
    return value is True or str(value).strip().lower() in ("true", "1", "yes")


def _like(value: str) -> str:
    return "%" + value.lower().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"


def build_where(args: dict) -> tuple[list[str], list]:
    clauses, params = [], []
    start, end = _valid_date_arg(args.get("date_from")), _valid_date_arg(args.get("date_to"))
    if start and end and start > end:
        start, end = end, start
    if start:
        clauses.append("txn_date >= ?")
        params.append(start)
    if end:
        clauses.append("txn_date <= ?")
        params.append(end)
    category = str(args.get("category") or "").strip()
    merchant = str(args.get("merchant") or "").strip()
    if category:
        aliases = CATEGORY_ALIASES.get(category.casefold())
        if aliases:
            clauses.append(f"LOWER(category) IN ({','.join('?' for _ in aliases)})")
            params.extend(aliases)
        elif category.casefold() in _CANONICAL:
            clauses.append("LOWER(category) = ?")
            params.append(category.casefold())
        else:
            clauses.append("LOWER(category) LIKE ? ESCAPE '\\'")
            params.append(_like(category))
    if merchant:
        clauses.append("(LOWER(description) LIKE ? ESCAPE '\\' OR merchant LIKE ? ESCAPE '\\')")
        params.extend([_like(merchant), _like(merchant)])
    return clauses, params


def _where(clauses: list[str], extra: str | None = None) -> str:
    c = clauses + ([extra] if extra else [])
    return (" WHERE " + " AND ".join(c)) if c else ""


def _round_div(total: int, n: int) -> int:
    if not n:
        return 0
    return int((Decimal(total) / Decimal(n)).quantize(Decimal("1"), rounding=ROUND_HALF_UP))


def _months_between(a: str, b: str) -> int:
    da, dbb = date.fromisoformat(a), date.fromisoformat(b)
    return (dbb.year - da.year) * 12 + dbb.month - da.month + 1


def query_summary(args: dict | None = None) -> dict:
    clauses, params = build_where(args or {})
    where = _where(clauses)
    with db() as conn:
        row = conn.execute(f"""
            SELECT COUNT(*) AS count,
                   COALESCE(SUM(CASE WHEN {income_cond()} THEN amount_cents ELSE 0 END),0) AS income,
                   COALESCE(SUM(CASE WHEN {spend_cond()} THEN -amount_cents ELSE 0 END),0) AS spending,
                   COALESCE(SUM(CASE WHEN NOT {IS_TRANSFER} THEN amount_cents ELSE 0 END),0) AS net,
                   MIN(txn_date) AS first_date, MAX(txn_date) AS last_date,
                   COUNT(DISTINCT substr(txn_date,1,7)) AS months
            FROM transactions{where}""", params).fetchone()
    return {"count": row["count"], "income_cents": row["income"], "spending_cents": row["spending"],
            "net_cents": row["net"], "months_with_activity": row["months"] or 0,
            "first_date": row["first_date"], "last_date": row["last_date"]}


ANALYZE_OPS = ("total_spending", "total_income", "net_cash_flow", "transaction_count", "average_spending",
               "category_breakdown", "monthly_spending", "top_merchants", "largest_transactions",
               "category_total", "merchant_total")


def analyze_transactions(args: dict) -> dict:
    op = args.get("operation") or "total_spending"
    if op not in ANALYZE_OPS:
        raise ValueError("Unsupported analysis operation.")
    default_limit = 120 if op == "monthly_spending" else 10
    limit = _int_arg(args.get("limit"), default_limit, 1, 120 if op == "monthly_spending" else 50)
    inc_t = _bool_arg(args.get("include_transfers", False))
    clauses, params = build_where(args)
    spend_w = _where(clauses, spend_cond(inc_t))
    income_w = _where(clauses, income_cond(inc_t))
    with db() as conn:
        if op in ("total_spending", "category_total", "merchant_total"):
            if op == "category_total" and not args.get("category"):
                raise ValueError("Specify the category to total.")
            if op == "merchant_total" and not args.get("merchant"):
                raise ValueError("Specify the merchant to total.")
            r = conn.execute(f"SELECT COALESCE(SUM(-amount_cents),0) AS total, COUNT(*) AS n FROM transactions{spend_w}", params).fetchone()
            out = {"operation": op, "total_cents": r["total"], "transaction_count": r["n"]}
            if op == "category_total":
                out["category"] = args["category"]
            if op == "merchant_total":
                out["merchant"] = args["merchant"]
            return out
        if op == "total_income":
            r = conn.execute(f"SELECT COALESCE(SUM(amount_cents),0) AS total, COUNT(*) AS n FROM transactions{income_w}", params).fetchone()
            return {"operation": op, "total_cents": r["total"], "transaction_count": r["n"]}
        if op == "net_cash_flow":
            w = _where(clauses, None if inc_t else f"NOT {IS_TRANSFER}")
            r = conn.execute(f"SELECT COALESCE(SUM(amount_cents),0) AS total, COUNT(*) AS n FROM transactions{w}", params).fetchone()
            return {"operation": op, "total_cents": r["total"], "transaction_count": r["n"]}
        if op == "transaction_count":
            r = conn.execute(f"SELECT COUNT(*) AS n FROM transactions{_where(clauses)}", params).fetchone()
            return {"operation": op, "transaction_count": r["n"]}
        if op == "average_spending":
            r = conn.execute(f"""SELECT COALESCE(SUM(-amount_cents),0) AS total, COUNT(*) AS n,
                                        COUNT(DISTINCT substr(txn_date,1,7)) AS active
                                 FROM transactions{spend_w}""", params).fetchone()
            span = conn.execute(f"SELECT MIN(txn_date) AS a, MAX(txn_date) AS b FROM transactions{_where(clauses)}", params).fetchone()
            start = _valid_date_arg(args.get("date_from")) or span["a"]
            end = _valid_date_arg(args.get("date_to")) or span["b"]
            if end and span["b"] and end > span["b"] and not args.get("date_to"):
                end = span["b"]
            months = _months_between(start, end) if start and end and start <= end else 0
            return {"operation": op, "total_spending_cents": r["total"], "calendar_months": months,
                    "months_with_activity": r["active"], "average_monthly_cents": _round_div(r["total"], months),
                    "transaction_count": r["n"]}
        if op == "category_breakdown":
            rows = conn.execute(f"""SELECT category AS label, SUM(-amount_cents) AS total_cents, COUNT(*) AS n
                                   FROM transactions{spend_w} GROUP BY category ORDER BY total_cents DESC LIMIT ?""",
                                params + [limit]).fetchall()
        elif op == "monthly_spending":
            rows = conn.execute(f"""SELECT * FROM (SELECT substr(txn_date,1,7) AS label, SUM(-amount_cents) AS total_cents,
                                   COUNT(*) AS n FROM transactions{spend_w} GROUP BY label ORDER BY label DESC LIMIT ?)
                                   ORDER BY label""", params + [limit]).fetchall()
        elif op == "top_merchants":
            rows = conn.execute(f"""SELECT MIN(description) AS example, merchant AS label, SUM(-amount_cents) AS total_cents,
                                   COUNT(*) AS n FROM transactions{spend_w} GROUP BY merchant
                                   ORDER BY total_cents DESC LIMIT ?""", params + [limit]).fetchall()
        else:  # largest_transactions
            w = _where(clauses, spend_cond(inc_t) + " AND amount_cents < 0")
            rows = conn.execute(f"""SELECT txn_date, description, category, amount_cents FROM transactions{w}
                                   ORDER BY amount_cents ASC, txn_date DESC LIMIT ?""", params + [limit]).fetchall()
        return {"operation": op, "rows": [dict(r) for r in rows], "limit": limit}


def search_transactions(args: dict) -> dict:
    clauses, params = build_where(args)
    limit = _int_arg(args.get("limit"), 20, 1, 100)
    for key, op in (("min_amount", ">="), ("max_amount", "<=")):
        if args.get(key) not in (None, ""):
            cents = parse_money(str(args[key]))
            if cents is None:
                raise ValueError(f"Invalid {key}.")
            clauses.append(f"ABS(amount_cents) {op} ?")
            params.append(abs(cents))
    where = _where(clauses)
    with db() as conn:
        rows = conn.execute(f"""SELECT txn_date, description, category, account, amount_cents FROM transactions{where}
                               ORDER BY txn_date DESC, id DESC LIMIT ?""", params + [limit]).fetchall()
        count = conn.execute(f"SELECT COUNT(*) AS n FROM transactions{where}", params).fetchone()["n"]
    return {"operation": "search_transactions", "total_matches": count, "shown": len(rows), "rows": [dict(r) for r in rows]}


def _cell_text(v) -> str:
    return str(v).replace("|", "/").replace("\n", " ")


def render_result(result: dict, interpreted_as: str) -> str:
    op = result.get("operation")
    foot = f"\n\n_Interpreted as: {interpreted_as}_"
    excl = "Transfers are excluded; refunds in spending categories reduce spending."
    if op == "total_spending":
        return f"**Total spending: {money(result['total_cents'])}**\n\n{result['transaction_count']:,} transactions. {excl}{foot}"
    if op == "total_income":
        return f"**Total income: {money(result['total_cents'])}**\n\n{result['transaction_count']:,} income transactions. Transfers and refunds are excluded.{foot}"
    if op == "net_cash_flow":
        return f"**Net cash flow: {money(result['total_cents'])}**\n\nIncome minus spending across {result['transaction_count']:,} non-transfer transactions.{foot}"
    if op == "transaction_count":
        return f"**{result['transaction_count']:,} transactions** match.{foot}"
    if op == "average_spending":
        return (f"**Average monthly spending: {money(result['average_monthly_cents'])}**\n\n"
                f"{money(result['total_spending_cents'])} total over {result['calendar_months']:,} calendar months "
                f"({result['months_with_activity']:,} with spending, {result['transaction_count']:,} transactions). "
                f"First and last months may be partial. {excl}{foot}")
    if op in ("category_breakdown", "monthly_spending", "top_merchants"):
        title = {"category_breakdown": "Spending by category", "monthly_spending": "Monthly spending",
                 "top_merchants": "Top merchants by spending"}[op]
        lines = [f"**{title}**", "", "| Item | Spending | Transactions |", "|---|---:|---:|"]
        for r in result.get("rows", []):
            label = r["label"].title() if op == "top_merchants" and r["label"] else (r["label"] or r.get("example") or "?")
            lines.append(f"| {_cell_text(label)} | {money(r['total_cents'])} | {r['n']:,} |")
        if not result.get("rows"):
            lines.append("| No matching spending | | |")
        return "\n".join(lines) + f"\n\n{excl}{foot}"
    if op in ("largest_transactions", "search_transactions"):
        if op == "largest_transactions":
            head = "**Largest purchases**"
        else:
            head = f"**Found {result['total_matches']:,} matching transactions** (showing {result['shown']:,})"
        lines = [head, "", "| Date | Description | Category | Amount |", "|---|---|---|---:|"]
        for r in result.get("rows", []):
            lines.append(f"| {r['txn_date']} | {_cell_text(r['description'])} | {_cell_text(r['category'])} | {money(r['amount_cents'])} |")
        if not result.get("rows"):
            lines.append("| | No transactions matched | | |")
        return "\n".join(lines) + foot
    if op in ("category_total", "merchant_total"):
        label = result.get("category") or result.get("merchant") or "Selection"
        return f"**{label}: {money(result['total_cents'])} spent**\n\n{result['transaction_count']:,} transactions. {excl}{foot}"
    return "```\n" + json.dumps(result, indent=2) + "\n```"


TOOL_DEFINITIONS = [
    {"type": "function", "function": {
        "name": "analyze_transactions",
        "description": "Calculate exact totals and breakdowns from the user's local banking database. Use for every "
                       "question about their spending, income, averages, counts, categories, merchants, or trends. "
                       "Never calculate these yourself.",
        "parameters": {"type": "object", "properties": {
            "operation": {"type": "string", "enum": list(ANALYZE_OPS)},
            "date_from": {"type": "string", "description": "Inclusive start date YYYY-MM-DD, only if the user names a period"},
            "date_to": {"type": "string", "description": "Inclusive end date YYYY-MM-DD, only if the user names a period"},
            "category": {"type": "string"}, "merchant": {"type": "string"},
            "limit": {"type": "integer", "description": "Rows for list operations, 1 to 50"},
            "include_transfers": {"type": "boolean", "description": "Include transfers; default false"}},
            "required": ["operation"]}}},
    {"type": "function", "function": {
        "name": "search_transactions",
        "description": "Find actual transaction records when the user asks to find, show, list or inspect transactions.",
        "parameters": {"type": "object", "properties": {
            "date_from": {"type": "string"}, "date_to": {"type": "string"}, "merchant": {"type": "string"},
            "category": {"type": "string"}, "min_amount": {"type": "number"}, "max_amount": {"type": "number"},
            "limit": {"type": "integer"}}, "required": []}}},
]


def is_personal_finance_question(question: str) -> bool:
    q = re.sub(r"\s+", " ", (question or "").casefold()).strip()
    explicit = (
        "my transactions", "my transaction", "my spending", "my expenses", "my deposits", "my income",
        "my withdrawals", "my purchases", "my bank", "my banking", "my account", "my statement",
        "my cash flow", "my merchants", "my subscriptions", "my financial history", "my finances",
        "bank statement", "bank csv", "banking csv", "banking history", "imported transactions",
        "transactions in the csv", "from the csv", "from my account", "on my account",
        "how much did i spend", "how much have i spent", "where did i spend", "what did i spend",
        "how much did i earn", "how much have i earned", "how much did i make", "find my transactions",
        "show my transactions", "did i spend", "have i spent", "i spent",
    )
    if any(m in q for m in explicit):
        return True
    first_person = re.search(r"\b(i|me|my|mine|we|our|ours)\b", q) is not None
    terms = ("transaction", "deposit", "withdrawal", "cash flow", "merchant", "bank account", "spending",
             "spend", "spent", "expenses", "income", "paycheck", "purchases")
    return first_person and any(t in q for t in terms)


def fallback_tool_plan(question: str) -> tuple[str, dict] | None:
    q = question.lower()
    args: dict = {}
    if any(x in q for x in ("by category", "category breakdown", "spending categories", "spend by category", "per category")):
        args["operation"] = "category_breakdown"
    elif any(x in q for x in ("monthly spending", "spending per month", "spend each month", "by month", "month by month",
                               "monthly trend", "per month")) and "average" not in q:
        args["operation"] = "monthly_spending"
    elif any(x in q for x in ("largest purchase", "largest transaction", "biggest purchase", "biggest transaction",
                               "most expensive", "largest expense", "biggest expense")):
        args["operation"] = "largest_transactions"
    elif any(x in q for x in ("top merchants", "top stores", "where do i spend", "where am i spending", "which merchants",
                               "where did i spend", "most money at")):
        args["operation"] = "top_merchants"
    elif "average" in q and any(x in q for x in ("spend", "expense", "monthly")):
        args["operation"] = "average_spending"
    elif "net cash" in q or "cash flow" in q:
        args["operation"] = "net_cash_flow"
    elif any(x in q for x in ("how many transactions", "transaction count", "number of transactions")):
        args["operation"] = "transaction_count"
    elif any(x in q for x in ("total income", "how much did i earn", "how much have i earned", "how much did i make",
                               "my deposits", "total deposits", "paycheck total", "my income")):
        args["operation"] = "total_income"
    elif any(x in q for x in ("total spend", "total spending", "how much did i spend", "how much have i spent",
                               "my expenses", "spending total", "my spending", "i spent")):
        args["operation"] = "total_spending"
        cat = _category_in(q)
        if cat:
            args["operation"], args["category"] = "category_total", cat
    elif any(x in q for x in ("show transactions", "find transactions", "list transactions", "search transactions",
                               "show me transactions", "show my transactions", "find my transactions")):
        return "search_transactions", args
    else:
        return None
    return "analyze_transactions", args


def _category_in(q: str) -> str | None:
    for alias in sorted(CATEGORY_ALIASES, key=len, reverse=True):
        if re.search(r"\b" + re.escape(alias) + r"\b", q):
            return alias
    for c in CATEGORIES:
        if c not in ("Income", "Transfers", "Other") and re.search(r"\b" + re.escape(c.lower()) + r"\b", q):
            return c
    return None


def run_tool(name: str, args: dict, user_message: str) -> tuple[dict, str]:
    if not isinstance(args, dict):
        args = {}
    args = dict(args)
    # Prefer the deterministic reading of an explicit period in the user's own words over the
    # model's (models sometimes use the wrong year for "this month" or "last year").
    df, dt = default_date_range(user_message)
    if df or dt:
        args["date_from"], args["date_to"] = df, dt
    if name == "analyze_transactions":
        result = analyze_transactions(args)
        interp = str(args.get("operation", "analysis")).replace("_", " ")
    elif name == "search_transactions":
        result = search_transactions(args)
        interp = "transaction search"
    else:
        raise ValueError("Unknown tool")
    if args.get("category"):
        interp += f", category {args['category']}"
    if args.get("merchant"):
        interp += f", merchant {args['merchant']}"
    if args.get("date_from") or args.get("date_to"):
        interp += f", {args.get('date_from') or 'start of history'} to {args.get('date_to') or 'latest'}"
    else:
        interp += ", all imported history"
    return result, render_result(result, interp)


# --------------------------------------------------------------------------------------
# Reasoning effort
# --------------------------------------------------------------------------------------
_XHIGH = ("prove ", "proof ", "formal proof", "derive ", "deep dive", "exhaustive", "rigorous", "architect a",
          "system architecture", "multi-file", "entire codebase", "security audit", "complex debugging",
          "root cause analysis", "optimize this algorithm", "advanced mathematics", "mathematical derivation",
          "step-by-step proof", "all edge cases", "thoroughly investigate", "complex reasoning", "very difficult",
          "hard problem", "solve this rigorously", "olympiad", "think very carefully", "think hard")
_MEDIUM = ("analyze", "analyse", "compare", "evaluate", "assess", "debug", "troubleshoot", "review this", "design",
           "architect", "plan ", "strategy", "pros and cons", "trade-off", "tradeoff", "step by step", "walk me through",
           "explain how", "explain why", "how does", "why does", "why would", "write code", "implement", "refactor",
           "forecast", "break down", "in depth", "detailed", "comprehensive", "multiple scenarios",
           "what are the implications", "difference between", "versus", " vs ", " vs.", "write a program",
           "create a script", "generate code", "build an app", "fix this", "optimize", "regex", "sql query")


def auto_reasoning_effort(question: str) -> str:
    """Fast local heuristic (no extra model call). Harder signals are checked before 'off'."""
    q = re.sub(r"\s+", " ", (question or "").strip().casefold())
    if not q:
        return "low"
    if len(q) <= 60 and re.fullmatch(
            r"(?:hi|hello|hey|yo|thanks|thank you|thx|ok|okay|cool|nice|great|got it|sounds good|good morning|"
            r"good night|bye|goodbye|who are you|what can you do)(?: there| so much| again)?[!.? ]*", q):
        return "off"
    if any(m in q for m in _XHIGH) or len(q) > 2600:
        return "xhigh"
    has_code = "```" in q or bool(re.search(r"(?:\bdef |\bclass |\bfunction\b|\bimport |traceback|exception|stack trace|=>|\{\s*$)", q))
    if any(m in q for m in _MEDIUM) or has_code or len(q) > 650 or q.count("?") >= 3:
        return "medium"
    if is_personal_finance_question(q):
        return "low"
    if re.fullmatch(r"(?:what(?:'s| is)|calculate|compute|solve)?\s*[\d\s+\-*/x×÷^().,%=]+\??", q) and re.search(r"\d", q):
        return "off"
    if len(q) <= 80 and re.match(r"^(?:what is|what's|who is|who's|where is|where's|when is|when was|when did|define|"
                                 r"translate|spell|how do you say|convert|what does .{1,30} mean)\b", q):
        return "off"
    return "low"


def resolve_reasoning_effort(requested: str, question: str, supported: list) -> tuple[object, str, str]:
    """Return (think value for Ollama or None to omit it, tier used, label)."""
    mode = requested if requested in EFFORTS else "auto"
    tier = auto_reasoning_effort(question) if mode == "auto" else mode
    who = "Auto" if mode == "auto" else "Manual"
    if not supported:
        return None, "off", f"{who} · model has no reasoning mode"
    levels = [v for v in supported if isinstance(v, str)]
    if not levels:  # boolean-only thinking (on/off)
        if tier == "off" and any(v is False for v in supported):
            return False, "off", f"{who} · OFF"
        if any(v is True for v in supported):
            return True, tier, f"{who} · {tier.upper()} (thinking on)"
        return False, "off", f"{who} · OFF"
    if tier == "off":
        if any(v is False for v in supported):
            return False, "off", f"{who} · OFF"
        tier = "low"
    prefs = {"low": ["low", "medium", "high"], "medium": ["medium", "high", "low"],
             "xhigh": ["xhigh", "max", "high", "medium"]}[tier]
    for p in prefs:
        if p in levels:
            note = "" if p == tier else " (closest supported level)"
            return p, tier if p == tier else p, f"{who} · {p.upper()}{note}"
    return levels[-1], levels[-1], f"{who} · {levels[-1].upper()}"


# --------------------------------------------------------------------------------------
# Ollama
# --------------------------------------------------------------------------------------
def ollama_open(path: str, payload: dict | None = None, timeout: float = 10):
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    req = Request(OLLAMA_URL + path, data=data, headers={"Content-Type": "application/json"},
                  method="POST" if data is not None else "GET")
    return _OPENER.open(req, timeout=timeout)


def ollama_json(path: str, payload: dict | None = None, timeout: float = 10) -> dict:
    with ollama_open(path, payload, timeout) as r:
        return json.loads(r.read().decode("utf-8") or "{}")


_SHOW_CACHE: dict[str, tuple[float, dict]] = {}
_TAGS_CACHE: dict = {"at": 0.0, "models": None}


def installed_models(force: bool = False) -> list[str] | None:
    """Names of installed models, or None if Ollama is not reachable."""
    now = time.time()
    if not force and _TAGS_CACHE["models"] is not None and now - _TAGS_CACHE["at"] < 5:
        return _TAGS_CACHE["models"]
    try:
        data = ollama_json("/api/tags", timeout=3)
        models = [m.get("name") or m.get("model") or "" for m in data.get("models", [])]
    except Exception:
        models = None
    _TAGS_CACHE.update(at=now, models=models)
    return models


def is_installed(tag: str, models: list[str] | None) -> bool:
    if not models:
        return False
    return tag in models or (":" not in tag and tag + ":latest" in models)


def model_info(model_id: str, tag: str) -> dict:
    """Capabilities and thinking levels from /api/show (cached), with safe fallbacks."""
    now = time.time()
    hit = _SHOW_CACHE.get(tag)
    if hit and now - hit[0] < 300:
        return hit[1]
    info = {"capabilities": None, "thinking": list(MODELS[model_id]["fallback_thinking"]), "source": "fallback"}
    try:
        data = ollama_json("/api/show", {"model": tag}, timeout=8)
        caps = data.get("capabilities")
        if isinstance(caps, list):
            info["capabilities"] = caps
        thinking = data.get("thinking") if isinstance(data.get("thinking"), dict) else {}
        values = thinking.get("values")
        if isinstance(values, list) and values:
            info["thinking"], info["source"] = values, "ollama"
        elif isinstance(caps, list):
            info["thinking"] = [False, True] if "thinking" in caps else []
            info["source"] = "ollama"
        _SHOW_CACHE[tag] = (now, info)
    except Exception as e:
        log(f"/api/show failed for {tag}: {type(e).__name__}")
        _SHOW_CACHE[tag] = (now - 240, info)  # retry within a minute
    return info


def loaded_split() -> list[dict]:
    try:
        data = ollama_json("/api/ps", timeout=3)
    except Exception:
        return []
    out = []
    for m in data.get("models", []):
        size, vram = int(m.get("size") or 0), int(m.get("size_vram") or 0)
        gpu = round(100 * vram / size) if size else 0
        out.append({"name": m.get("name"), "gpu_percent": gpu, "cpu_percent": 100 - gpu,
                    "size_gb": round(size / 1e9, 1), "context": m.get("context_length")})
    return out


def ollama_exposed_warning() -> str | None:
    h = (os.environ.get("OLLAMA_HOST") or "").strip().lower()
    if not h:
        return None
    host = re.sub(r"^https?://", "", h).rsplit(":", 1)[0].strip("[]")
    if host in ("", "127.0.0.1", "localhost", "::1"):
        return None
    return ("OLLAMA_HOST is set to '" + h + "', so Ollama may be reachable from other devices on your network. "
            "Remove that Windows environment variable to keep Ollama private to this PC.")


_PULLS: dict[str, dict] = {}
_PULL_LOCK = threading.Lock()


def start_pull(tag: str) -> None:
    with _PULL_LOCK:
        st = _PULLS.get(tag)
        if st and st["state"] == "running":
            return
        _PULLS[tag] = {"state": "running", "status": "starting", "completed": 0, "total": 0, "error": None}
    threading.Thread(target=_pull_worker, args=(tag,), daemon=True).start()


def _pull_worker(tag: str) -> None:
    st = _PULLS[tag]
    try:
        with ollama_open("/api/pull", {"model": tag, "stream": True}, timeout=900) as r:
            for line in r:
                if not line.strip():
                    continue
                obj = json.loads(line)
                if obj.get("error"):
                    raise RuntimeError(obj["error"])
                st["status"] = obj.get("status", st["status"])
                if obj.get("total"):
                    st["total"], st["completed"] = int(obj["total"]), int(obj.get("completed") or 0)
        st["state"] = "done"
    except HTTPError as e:
        st["state"], st["error"] = "error", _http_error_text(e)
    except Exception as e:
        st["state"], st["error"] = "error", f"{type(e).__name__}: {e}"[:300]
    log(f"Pull {tag}: {st['state']} {st.get('error') or ''}")
    installed_models(force=True)
    _SHOW_CACHE.pop(tag, None)


def _http_error_text(e: HTTPError) -> str:
    try:
        body = e.read().decode("utf-8", "replace")
        msg = json.loads(body).get("error") or body
    except Exception:
        msg = ""
    return f"Ollama HTTP {e.code}: {msg}"[:400]


def warm_model(tag: str, keep_alive: str, unload: str | None = None) -> None:
    def work():
        if unload and unload != tag:
            try:
                ollama_json("/api/generate", {"model": unload, "keep_alive": 0}, timeout=30)
            except Exception:
                pass  # not loaded / not installed
        try:
            ollama_json("/api/generate", {"model": tag, "keep_alive": keep_alive}, timeout=600)
        except Exception as e:
            log(f"Warm-up of {tag} failed: {type(e).__name__}")
    threading.Thread(target=work, daemon=True).start()


def find_ollama_exe() -> str | None:
    cands = []
    if os.name == "nt":
        la = os.environ.get("LOCALAPPDATA", "")
        pf = os.environ.get("ProgramFiles", r"C:\Program Files")
        cands += [Path(la) / "Programs" / "Ollama" / "ollama.exe", Path(pf) / "Ollama" / "ollama.exe"]
    try:
        p = (BASE_DIR / "ollama.path").read_text(encoding="utf-8-sig").strip()
        if p:
            cands.append(Path(p))
    except Exception:
        pass
    for c in cands:
        if c.is_file():
            return str(c)
    return shutil.which("ollama")


_OLLAMA_START = {"state": "unknown"}


def ensure_ollama_running() -> None:
    if installed_models(force=True) is not None:
        _OLLAMA_START["state"] = "running"
        return
    exe = find_ollama_exe()
    if not exe:
        _OLLAMA_START["state"] = "missing"
        return
    _OLLAMA_START["state"] = "starting"
    try:
        tray = Path(exe).with_name("ollama app.exe")
        # Detached, so closing the Local AI Studio console window does not also stop Ollama.
        flags = getattr(subprocess, "DETACHED_PROCESS", 0) | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0)
        if os.name == "nt" and tray.is_file():
            subprocess.Popen([str(tray)], creationflags=flags, close_fds=True)
        else:
            subprocess.Popen([exe, "serve"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                             creationflags=flags, close_fds=True)
    except Exception as e:
        log(f"Could not start Ollama: {e}")
        _OLLAMA_START["state"] = "failed"
        return
    for _ in range(60):
        time.sleep(1)
        if installed_models(force=True) is not None:
            _OLLAMA_START["state"] = "running"
            return
    _OLLAMA_START["state"] = "failed"


def app_status() -> dict:
    settings = load_settings()
    models = installed_models()
    active = settings["model"]
    out_models = []
    for mid, cfg in MODELS.items():
        tag = model_tag(mid, settings)
        out_models.append({"id": mid, "label": cfg["label"], "short": cfg["short"], "tag": tag,
                           "description": cfg["description"], "size_gb": cfg["size_gb"],
                           "installed": is_installed(tag, models), "num_ctx": settings["num_ctx"][mid],
                           "pull": _PULLS.get(tag)})
    tag = model_tag(active, settings)
    thinking = model_info(active, tag)["thinking"] if models is not None and is_installed(tag, models) else \
        MODELS[active]["fallback_thinking"]
    return {"ok": True, "version": APP_VERSION, "connected": models is not None,
            "ollama_start": _OLLAMA_START["state"], "active": active, "models": out_models,
            "model_ready": is_installed(tag, models), "thinking_values": thinking,
            "loaded": loaded_split() if models is not None else [], "allowed_ctx": list(ALLOWED_CTX),
            "warning": ollama_exposed_warning()}


# --------------------------------------------------------------------------------------
# Chat
# --------------------------------------------------------------------------------------
def has_transactions() -> bool:
    with db() as conn:
        return conn.execute("SELECT 1 FROM transactions LIMIT 1").fetchone() is not None


def data_context() -> str:
    s = query_summary({})
    with db() as conn:
        cats = conn.execute("SELECT category, COUNT(*) AS n FROM transactions GROUP BY category ORDER BY n DESC LIMIT 30").fetchall()
    cat_text = ", ".join(f"{r['category']} ({r['n']})" for r in cats) or "none"
    return (f"Imported banking data: {s['count']} transactions from {s['first_date']} to {s['last_date']}. "
            f"Categories: {cat_text}. Currency: USD.")


def _est_tokens(text: str) -> int:
    return len(text) // 3 + 4  # conservative (real ratio is ~3.5-4 chars/token for English)


def compose_user_content(message: str, documents: list | None) -> str:
    parts = []
    for d in documents or []:
        fence = "````" if "```" in d["text"] else "```"
        parts.append(f"Attached file: {d['name']}\n{fence}\n{d['text']}\n{fence}")
    parts.append(message)
    return "\n\n".join(parts)


def build_messages(user_message: str, history: list, num_ctx: int, out_tokens: int, mode: str = "chat",
                   finance: bool = False, tools_ok: bool = False, images: list | None = None,
                   vision: bool = True) -> tuple[list, int]:
    today = f"Today's date is {date.today().strftime('%A, %B %d, %Y')}."
    if mode != "money":
        # Chat mode: a plain assistant. It is never given banking data or banking tools.
        system = ("You are a capable, general-purpose AI assistant running privately on the user's own PC. Help with "
                  "conversation, explanations, writing, brainstorming, learning, coding, planning and reasoning. "
                  "Answer directly. Use Markdown (headings, lists, tables, fenced code blocks) when it helps. "
                  f"{today} You have no internet access; say so if asked about very recent events. You cannot see "
                  "the user's bank data in this mode; if they ask about their own transactions, tell them to switch "
                  "to Money mode (top of the app). "
                  "ARTIFACTS: when the user asks for something visual or interactive (a web page, game, calculator, "
                  "chart, animation, form, small tool), write ONE complete, self-contained HTML document in a single "
                  "```html code block, with all CSS and JavaScript inline. Do not load external files, libraries, "
                  "fonts or CDNs and make no network requests: they are blocked. The app shows a Run button that "
                  "displays it right in the chat. "
                  "SCRIPTS: you cannot run code yourself; the user runs it. For Windows scripts, write PowerShell that "
                  "works in Windows PowerShell 5.1 unless asked otherwise, explain what it does, and warn clearly "
                  "before anything that deletes, overwrites or changes system settings.")
    else:
        system = ("You are a private personal-finance and money-management assistant running on the user's own PC. "
                  "Help with budgeting, saving, debt payoff plans, spending habits and understanding their "
                  "transactions. Be practical and clear; use Markdown tables when useful. You are not a licensed "
                  f"financial, tax or legal adviser; say so when advice would need one. {today}")
        if finance and tools_ok:
            system += (" You have two tools that read the user's imported bank transactions. For ANY figure about "
                       "their own money (totals, averages, counts, categories, merchants, trends, lists) you MUST call "
                       "a tool; never invent or compute those figures yourself. Spending excludes transfers. Resolve "
                       "relative periods with today's date. " + data_context())
        elif finance:
            system += (" The user has imported bank data, but you cannot read it directly. Never state figures about "
                       "their transactions; the app computes those itself.")
        else:
            system += (" No bank data has been imported yet. For questions about their own transactions, tell them "
                       "to import a bank CSV with the Import panel on this page. General money questions are fine.")
    budget = num_ctx - out_tokens - 64
    used = _est_tokens(system) + _est_tokens(user_message) + 1100 * len(images or [])
    if used > budget:
        raise ValueError(f"That message (with its attachments) is too long for the current context size "
                         f"({num_ctx:,} tokens). Attach less, or pick a larger context at the top right (up to 32K).")
    kept: list[dict] = []
    for item in reversed((history or [])[-MAX_HISTORY_ITEMS:]):
        if not isinstance(item, dict):
            continue
        role, content = item.get("role"), str(item.get("content") or "")[:MAX_MESSAGE_CHARS]
        if role not in ("user", "assistant") or not content:
            continue
        t = _est_tokens(content)
        pics = []
        if vision and role == "user" and item.get("images"):
            try:
                pics = clean_images(item["images"])
            except ValueError:
                pics = []
            t += 1100 * len(pics)
        if used + t > budget:
            break
        used += t
        kept.append({"role": role, "content": content, **({"images": pics} if pics else {})})
    kept.reverse()
    if kept and kept[0]["role"] == "assistant":
        kept = kept[1:]
    user = {"role": "user", "content": user_message}
    if images:
        user["images"] = images
    return [{"role": "system", "content": system}] + kept + [user], used


class ClientGone(Exception):
    pass


CHAT_TOOLS = [
    {"type": "function", "function": {
        "name": "list_chats",
        "description": "List the titles of the user's other saved chats. Use it when the user refers to another chat "
                       "and you are not sure of its exact title.",
        "parameters": {"type": "object", "properties": {}, "required": []}}},
    {"type": "function", "function": {
        "name": "read_chat",
        "description": "Read another saved chat (its messages, code, artifacts and attached documents) for context. Use "
                       "it when the user asks you to look at, check, use or continue something from another chat.",
        "parameters": {"type": "object", "properties": {
            "title": {"type": "string", "description": "The chat's title, or a distinctive part of it"}},
            "required": ["title"]}}},
    {"type": "function", "function": {
        "name": "send_to_chat",
        "description": "Send something to another saved chat (or a new chat with that title) so it is there when the "
                       "user opens it. ONLY use this when the user explicitly asks you to send, share, pass, forward "
                       "or copy something to another chat. Put the full thing to send in 'content' (e.g. the complete "
                       "code block or artifact, or a summary the user asked for).",
        "parameters": {"type": "object", "properties": {
            "title": {"type": "string", "description": "Title of the chat to send to"},
            "content": {"type": "string", "description": "Exactly what to send, in Markdown"},
            "include_attachments": {"type": "boolean",
                                    "description": "Also pass the documents and pictures the user attached (the current "
                                                   "message's, or the most recent pictures in this chat)"}},
            "required": ["title", "content"]}}},
]
CHAT_TOOLS.append({"type": "function", "function": {
    "name": "create_word_document",
    "description": "Save a Microsoft Word (.docx) file to the user's Downloads folder. Use it ONLY when the user asks "
                   "for a Word document / .docx / to export something to Word. Write the COMPLETE document in "
                   "'content' as Markdown (# headings, lists, **bold**, *italic*, tables, code blocks); it becomes "
                   "the Word formatting. Do not paste the whole document into your reply as well: briefly say what "
                   "you saved.",
    "parameters": {"type": "object", "properties": {
        "title": {"type": "string", "description": "Document title, also used as the file name"},
        "content": {"type": "string", "description": "The full document body in Markdown"}},
        "required": ["title", "content"]}}})
_WORD_WORDS = re.compile(r"\b(word|docx|doc|document|export)\b", re.I)
_EXPORTS: dict = {}


def downloads_dir() -> Path:
    d = Path(os.environ.get("USERPROFILE") or Path.home()) / "Downloads"
    d.mkdir(parents=True, exist_ok=True)
    return d


def save_word_file(title: str, markdown: str) -> tuple[str, Path]:
    base = re.sub(r"[^A-Za-z0-9 _.,()-]+", "", title).strip(" .")[:80] or "Document"
    folder = downloads_dir()
    path = folder / f"{base}.docx"
    n = 2
    while path.exists():
        path = folder / f"{base} ({n}).docx"
        n += 1
    path.write_bytes(markdown_to_docx(markdown, title))
    fid = secrets.token_urlsafe(12)
    _EXPORTS[fid] = path
    return fid, path


_SEND_WORDS = re.compile(r"\b(send|sent|share|pass|forward|copy|post|move|put|give|add|drop|transfer|export)\b", re.I)
_MENTION_RE = re.compile(r"@\[([^\]\n]{1,120})\]")


def _stream_round(payload: dict, emit) -> tuple[list, list, dict] | None:
    """One streaming /api/chat call. Returns (content parts, tool calls, final chunk) or None after an error."""
    content, tool_calls, final = [], [], {}
    try:
        with ollama_open("/api/chat", payload, timeout=900) as resp:
            for line in resp:
                if not line.strip():
                    continue
                obj = json.loads(line)
                if obj.get("error"):
                    emit({"type": "error", "error": "Ollama: " + str(obj["error"])[:400]})
                    return None
                msg = obj.get("message") or {}
                if msg.get("thinking"):
                    emit({"type": "thinking", "text": msg["thinking"]})
                if msg.get("content"):
                    content.append(msg["content"])
                    emit({"type": "content", "text": msg["content"]})
                if msg.get("tool_calls"):
                    tool_calls.extend(c for c in msg["tool_calls"] if isinstance(c, dict))
                if obj.get("done"):
                    final = obj
                    break
    except HTTPError as e:
        text = _http_error_text(e)
        log(text)
        if "memory" in text.lower():
            text += " Close other memory-heavy apps, choose a smaller Context, or switch to the other model."
        emit({"type": "error", "error": text})
        return None
    except ClientGone:
        raise
    except (URLError, TimeoutError, OSError) as e:
        log(f"Chat connection error: {type(e).__name__}: {e}")
        emit({"type": "error", "error": "Lost the connection to Ollama. It may have run out of memory or been closed."})
        return None
    return content, tool_calls, final


def _call_args(call: dict) -> tuple[str, dict]:
    fn = call.get("function") or {}
    args = fn.get("arguments") or {}
    if isinstance(args, str):
        try:
            args = json.loads(args or "{}")
        except json.JSONDecodeError:
            args = {}
    return str(fn.get("name") or ""), args if isinstance(args, dict) else {}


def run_chat_tool(name: str, args: dict, ctx: dict, emit) -> str:
    """Chat-mode tools: read or send to the user's other saved chats (same mode only)."""
    mode, current_id = ctx["mode"], ctx["chat_id"]
    if name == "create_word_document":
        if not _WORD_WORDS.search(ctx["user_message"]):
            return "Not saved: the user did not ask for a Word document. Answer in the chat instead."
        title = re.sub(r"\s+", " ", str(args.get("title") or "Document")).strip()[:120]
        content = str(args.get("content") or "").strip()
        if not content:
            return "Not saved: the document content was empty. Call again with the full document in 'content'."
        fid, path = save_word_file(title, content[:500_000])
        emit({"type": "tool", "text": f"Saved Word document \"{path.name}\" to Downloads", "file": fid,
              "file_name": path.name})
        return f"Done: saved {path.name} in the user's Downloads folder. Tell the user briefly; do not repeat the document."
    if name == "list_chats":
        rows = list_chat_titles(mode, current_id)
        emit({"type": "tool", "text": "Looked at the list of your saved chats"})
        return "Saved chats (newest first):\n" + ("\n".join(f"- {r['title']}" for r in rows[:100]) or "(none)")
    if name == "read_chat":
        row, cands = find_chat(mode, str(args.get("title") or ""), current_id)
        if not row:
            return _not_found(args.get("title"), cands)
        msgs = json.loads(row["messages"])
        emit({"type": "tool", "text": f"Read chat \"{row['title']}\""})
        return f"Contents of the chat \"{row['title']}\" (most recent part):\n\n" + chat_transcript(msgs, ctx["read_chars"])
    if name == "send_to_chat":
        if not _SEND_WORDS.search(ctx["user_message"]):
            return "Not sent: the user did not ask to send anything to another chat. Do not send unless asked."
        title = re.sub(r"\s+", " ", str(args.get("title") or "")).strip()[:120]
        text = str(args.get("content") or "").strip()
        if not title or not text:
            return "Not sent: both a chat title and the content are required."
        row, cands = find_chat(mode, title, current_id)
        if not row and len(cands) > 1:
            return _not_found(title, cands)
        att = _bool_arg(args.get("include_attachments", False))
        docs = ctx["documents"] if att else []
        pics = ctx.get("images", []) if att else []
        target_id, target_title, created = deliver_to_chat(mode, row, title, text, ctx["source_title"], docs, pics)
        emit({"type": "tool", "text": ("Created chat" if created else "Sent to chat") + f" \"{target_title}\"",
              "sent_to": target_id})
        return f"Done: sent to the chat \"{target_title}\"" + (" (created it)." if created else ".")
    return "Unknown tool."


def _not_found(title, cands) -> str:
    if cands:
        return f"Several chats match \"{title}\": " + "; ".join(c["title"] for c in cands[:15]) + ". Ask the user which one."
    return f"No saved chat matches \"{title}\". Use list_chats to see the titles."


def chat_stream(emit, user_message: str, history: list, reasoning_mode: str, mode: str = "chat",
                images: list | None = None, documents: list | None = None, chat_id: int | None = None) -> None:
    """Run one chat turn, calling emit(dict) for each event sent to the browser."""
    settings = load_settings()
    mid = settings["model"]
    cfg = MODELS[mid]
    tag = model_tag(mid, settings)
    models = installed_models(force=True)
    if models is None:
        emit({"type": "error", "error": "Ollama isn't running yet. Wait a few seconds; if it persists, open Ollama "
                                         "from the Start menu or run INSTALL.bat again."})
        return
    if not is_installed(tag, models):
        emit({"type": "error", "error": f"{cfg['label']} ({tag}) isn't downloaded yet. Use the Download button next to "
                                         "the model switch, or switch to the other model."})
        return
    info = model_info(mid, tag)
    if images and isinstance(info["capabilities"], list) and "vision" not in info["capabilities"]:
        other = next((m["label"] for k, m in MODELS.items() if k != mid), "the other model")
        emit({"type": "error", "error": f"{cfg['label']} can't look at pictures. Switch to {other} with the Model "
                                         "menu (top right), or remove the picture."})
        return
    think, tier, label = resolve_reasoning_effort(reasoning_mode, user_message, info["thinking"])
    num_ctx = settings["num_ctx"][mid]
    vision = info["capabilities"] is None or "vision" in info["capabilities"]
    mode = "money" if mode == "money" else "chat"
    can_tools = info["capabilities"] is None or "tools" in info["capabilities"]
    finance = mode == "money" and has_transactions()
    tools_ok = finance and can_tools
    want_out = EFFORT_OUTPUT.get(tier, 4096) if think not in (None, False) else EFFORT_OUTPUT["off"]
    out_tokens = max(1024, min(want_out, num_ctx // 2 if tier != "xhigh" else num_ctx - 2048))

    # @[Chat title] mentions: include those chats as context, read by the app itself (works even without tools).
    documents = list(documents or [])
    mentions = list(dict.fromkeys(m.strip() for m in _MENTION_RE.findall(user_message)))[:3]
    if mentions:
        per_chat = max(2000, ((num_ctx - out_tokens) * 3 // 2) // len(mentions))
        for title in mentions:
            row, cands = find_chat(mode, title, chat_id)
            if row:
                documents.append({"name": f"saved chat \"{row['title']}\"",
                                  "text": chat_transcript(json.loads(row["messages"]), per_chat)})
                emit({"type": "tool", "text": f"Included chat \"{row['title']}\""})
            else:
                emit({"type": "tool", "text": f"No saved chat called \"{title}\" (ignored)"})

    messages, prompt_est = build_messages(compose_user_content(user_message, documents), history, num_ctx, out_tokens,
                                         mode, finance, tools_ok, images, vision)
    num_predict = max(1024, min(want_out, num_ctx - prompt_est - 64))
    payload = {"model": tag, "messages": messages, "stream": True, "keep_alive": settings["keep_alive"],
               "options": {"num_ctx": num_ctx, "num_predict": num_predict}}
    if think is not None:
        payload["think"] = think
    if tools_ok:
        payload["tools"] = TOOL_DEFINITIONS
    elif mode == "chat" and can_tools:
        payload["tools"] = CHAT_TOOLS
        messages[0]["content"] += (" OTHER CHATS: the user's other saved chats are available through the list_chats, "
                                   "read_chat and send_to_chat tools. Use them only when the user refers to another "
                                   "chat; never send anything unless asked. Mentions like @[Title] are already "
                                   "included below as attached files. WORD FILES: when the user asks for a Word "
                                   "document (.docx) or to export something to Word, call create_word_document with "
                                   "the full document; it saves to their Downloads folder.")
    emit({"type": "meta", "model": cfg["label"], "tag": tag, "reasoning_label": label, "reasoning_effort": tier,
          "num_ctx": num_ctx, "mode": mode})

    source_title = "an unsaved chat"
    if chat_id:
        with db() as conn:
            r = conn.execute("SELECT title FROM chats WHERE id=?", (chat_id,)).fetchone()
        if r:
            source_title = r["title"]
    recent_pics = images or next((h["images"] for h in reversed(history or []) if isinstance(h, dict)
                                  and h.get("role") == "user" and isinstance(h.get("images"), list) and h["images"]), [])
    try:
        recent_pics = clean_images(recent_pics)
    except ValueError:
        recent_pics = []
    ctx = {"mode": mode, "chat_id": chat_id, "user_message": user_message, "documents": documents, "images": recent_pics,
           "source_title": source_title, "read_chars": max(3000, num_ctx * 3 // 2)}

    all_content: list[str] = []
    rounds = 0
    while True:
        res = _stream_round(payload, emit)
        if res is None:
            return
        content, tool_calls, final = res
        all_content += content
        if mode == "chat" and tool_calls and rounds < 3:
            rounds += 1
            messages.append({"role": "assistant", "content": "".join(content), "tool_calls": tool_calls})
            used = sum(_est_tokens(str(m.get("content") or "")) for m in messages) + 1100 * len(images or [])
            for call in tool_calls[:4]:
                name, args = _call_args(call)
                try:
                    result = run_chat_tool(name, args, ctx, emit)
                except (ValueError, sqlite3.Error) as e:
                    result = f"Tool error: {e}"
                room = max(800, (num_ctx - used - 1024 - 64) * 3)
                result = result if len(result) <= room else result[-room:]
                used += _est_tokens(result)
                messages.append({"role": "tool", "content": result, "tool_name": name})
            payload["options"]["num_predict"] = max(512, min(want_out, num_ctx - used - 64))
            if content:
                emit({"type": "content", "text": "\n\n"})
                all_content.append("\n\n")
            continue
        break

    answer_source = "model"
    replaced = None
    if mode == "money":
        try:
            call = next(iter(tool_calls), None)
            if call:
                name, args = _call_args(call)
                _, replaced = run_tool(name, args, user_message)
                answer_source = "exact local calculation"
            elif finance:  # if the model skipped the tool, use exact local rules for common questions
                plan = fallback_tool_plan(user_message)
                if plan:
                    _, replaced = run_tool(plan[0], plan[1], user_message)
                    answer_source = "exact local calculation"
        except (ValueError, sqlite3.Error) as e:
            replaced = f"I couldn't run that calculation on your data: {e}"
    if replaced is not None:
        emit({"type": "replace", "text": replaced})
    elif not "".join(all_content).strip():
        emit({"type": "replace", "text": "The model finished without an answer (it may have used its whole budget "
                                         "thinking). Try again with a lower reasoning effort or a larger Context."})
    stats = {}
    if final.get("eval_count") and final.get("eval_duration"):
        stats["tokens_per_second"] = round(final["eval_count"] / (final["eval_duration"] / 1e9), 1)
        stats["output_tokens"] = final["eval_count"]
    if final.get("prompt_eval_count"):
        stats["prompt_tokens"] = final["prompt_eval_count"]
    emit({"type": "done", "source": answer_source, "truncated": final.get("done_reason") == "length",
          "stats": stats, "reasoning_label": label})


# --------------------------------------------------------------------------------------
# Artifacts, attachments, saved chats
# --------------------------------------------------------------------------------------
_ARTIFACTS: "OrderedDict[str, bytes]" = OrderedDict()
_ARTIFACT_LOCK = threading.Lock()


def store_artifact(html_text: str) -> str:
    data = html_text.encode("utf-8")
    if len(data) > MAX_ARTIFACT_BYTES:
        raise ValueError("That artifact is too large to run (3 MB limit).")
    aid = secrets.token_urlsafe(18)
    with _ARTIFACT_LOCK:
        _ARTIFACTS[aid] = data
        while len(_ARTIFACTS) > 100:
            _ARTIFACTS.popitem(last=False)
    return aid


TEXT_EXTENSIONS = {".txt", ".md", ".markdown", ".csv", ".tsv", ".json", ".xml", ".yaml", ".yml", ".ini", ".cfg",
                   ".toml", ".log", ".py", ".ps1", ".psm1", ".bat", ".cmd", ".sh", ".js", ".ts", ".jsx", ".tsx",
                   ".html", ".htm", ".css", ".java", ".c", ".h", ".cpp", ".hpp", ".cs", ".go", ".rs", ".rb", ".php",
                   ".sql", ".kt", ".swift", ".lua", ".r", ".m", ".tex", ".rtf", ".srt", ".vbs", ".reg", ""}


def extract_text(filename: str, data: bytes) -> str:
    ext = Path(filename).suffix.lower()
    if ext == ".docx":
        try:
            with zipfile.ZipFile(io.BytesIO(data)) as z:
                info = z.getinfo("word/document.xml")
                if info.file_size > 50 * 1024 * 1024:
                    raise ValueError("That Word document is too large.")
                xml = z.read(info).decode("utf-8", "replace")
        except (zipfile.BadZipFile, KeyError):
            raise ValueError("That .docx file could not be read.")
        xml = re.sub(r"</w:p>\s*</w:tc>", "</w:tc>", xml)
        xml = re.sub(r"</w:tc>", "\t", xml)
        xml = re.sub(r"</w:p>", "\n", xml)
        xml = re.sub(r"\t?</w:tr>", "\n", xml)
        xml = re.sub(r"<w:tab\s*/>", "\t", xml)
        xml = re.sub(r"<w:br\s*/>", "\n", xml)
        text = html_lib.unescape(re.sub(r"<[^>]+>", "", xml))
    elif ext == ".pdf":
        raise ValueError("PDF files aren't supported yet. Open the PDF, copy the text, and paste it into the chat "
                         "(or save it as .txt or .docx).")
    elif ext == ".doc":
        text = extract_legacy_doc(data)
    elif ext in (".xls", ".xlsx", ".ppt", ".pptx", ".zip", ".exe", ".dll"):
        raise ValueError(f"{ext} files aren't supported. Attach text, code, CSV, Markdown or .docx files, or pictures.")
    else:
        if ext not in TEXT_EXTENSIONS and b"\x00" in data[:4096] and data[:2] not in (b"\xff\xfe", b"\xfe\xff"):
            raise ValueError("That file doesn't look like text.")
        text = _decode_csv(data) if data else ""
    text = text.replace("\r\n", "\n").replace("\x00", "")
    text = re.sub(r"\n{4,}", "\n\n\n", text).strip()
    if not text:
        raise ValueError("No text was found in that file.")
    return text[:MAX_ATTACHED_TEXT]


def clean_images(raw) -> list[str]:
    out = []
    for item in (raw or [])[:MAX_IMAGES + 1]:
        if not isinstance(item, str):
            continue
        b64 = item.split(",", 1)[1] if item.startswith("data:") else item
        if len(b64) > MAX_IMAGE_B64:
            raise ValueError("A picture is too large (limit about 6 MB).")
        try:
            base64.b64decode(b64[:64] + "=" * (-len(b64[:64]) % 4), validate=True)
        except Exception:
            raise ValueError("A picture could not be read.")
        out.append(b64)
    if len(out) > MAX_IMAGES:
        raise ValueError(f"Attach at most {MAX_IMAGES} pictures per message.")
    return out


def clean_documents(raw) -> list[dict]:
    docs, total = [], 0
    for d in raw or []:
        if not isinstance(d, dict):
            continue
        name = Path(str(d.get("name") or "file.txt")).name[:120]
        text = str(d.get("text") or "")
        total += len(text)
        if total > MAX_ATTACHED_TEXT:
            raise ValueError("The attached files are too long. Attach fewer or shorter files.")
        if text.strip():
            docs.append({"name": name, "text": text})
    return docs[:10]


def clean_chat_messages(raw) -> list[dict]:
    if not isinstance(raw, list):
        raise ValueError("Bad chat data")
    out, total = [], 0
    for m in raw[-400:]:
        if not isinstance(m, dict) or m.get("role") not in ("user", "assistant"):
            continue
        item = {"role": m["role"], "content": str(m.get("content") or "")[:200_000]}
        for k in ("meta", "attachments", "thinking", "tools"):
            if isinstance(m.get(k), str):
                item[k] = m[k][:20_000 if k == "thinking" else 1000]
        if isinstance(m.get("files"), list):
            files = [{"id": str(f.get("id"))[:40], "name": str(f.get("name"))[:120]} for f in m["files"][:10]
                     if isinstance(f, dict) and f.get("id") and f.get("name")]
            if files:
                item["files"] = files
        if isinstance(m.get("docs"), list):
            docs = [{"name": Path(str(d.get("name") or "file.txt")).name[:120], "text": str(d.get("text") or "")[:MAX_ATTACHED_TEXT]}
                    for d in m["docs"][:10] if isinstance(d, dict) and d.get("text")]
            if docs:
                item["docs"] = docs
                total += sum(len(d["text"]) for d in docs)
        if isinstance(m.get("images"), list):
            pics = [i for i in m["images"][:MAX_IMAGES] if isinstance(i, str)
                    and re.match(r"data:image/(jpeg|png|gif|webp);base64,[A-Za-z0-9+/=]+$", i) and len(i) <= MAX_IMAGE_B64]
            if pics:
                item["images"] = pics
                total += sum(len(i) for i in pics)
        total += len(item["content"]) + len(item.get("thinking", ""))
        out.append(item)
    if total > 80_000_000:
        raise ValueError("This chat is too long to save.")
    return out


def list_chat_titles(mode: str, exclude_id: int | None = None) -> list:
    with db() as conn:
        return conn.execute("SELECT id, title FROM chats WHERE mode=? AND id IS NOT ? ORDER BY updated_at DESC LIMIT 300",
                            (mode, exclude_id)).fetchall()


def find_chat(mode: str, title: str, exclude_id: int | None = None):
    """Find a saved chat by title (exact, then partial match). Returns (row or None, candidate rows)."""
    t = re.sub(r"\s+", " ", (title or "")).strip().strip('"\'').casefold()
    if not t:
        return None, []
    with db() as conn:
        rows = conn.execute("SELECT id, title, messages FROM chats WHERE mode=? AND id IS NOT ? ORDER BY updated_at DESC",
                            (mode, exclude_id)).fetchall()
    exact = [r for r in rows if r["title"].casefold() == t]
    if exact:
        return exact[0], exact
    part = [r for r in rows if t in r["title"].casefold()]
    if len(part) == 1:
        return part[0], part
    if not part:
        words = [w for w in re.findall(r"[a-z0-9]+", t) if len(w) > 2]
        part = [r for r in rows if words and all(w in r["title"].casefold() for w in words)]
        if len(part) == 1:
            return part[0], part
    return None, part


def chat_transcript(messages: list[dict], limit_chars: int) -> str:
    """Readable transcript, keeping the most recent part that fits in limit_chars."""
    blocks = []
    for m in messages:
        who = "User" if m.get("role") == "user" else "Assistant"
        text = str(m.get("content") or "")
        for d in m.get("docs") or []:
            text += f"\n[Attached document {d.get('name')}]\n{d.get('text', '')}"
        if m.get("images"):
            text += f"\n[{len(m['images'])} picture(s) attached]"
        blocks.append(f"{who}: {text}")
    out, used = [], 0
    for b in reversed(blocks):
        if used + len(b) > limit_chars:
            if not out:
                out.append("..." + b[-max(200, limit_chars):])
            break
        out.append(b)
        used += len(b) + 2
    out.reverse()
    skipped = len(blocks) - len(out)
    return (f"[{skipped} earlier messages not shown]\n\n" if skipped > 0 else "") + "\n\n".join(out)


def deliver_to_chat(mode: str, row, title: str, text: str, source_title: str, docs: list | None = None,
                    images: list | None = None):
    """Append a message from another chat. Creates the chat (with that title) if row is None."""
    now = datetime.now().isoformat(timespec="seconds")
    msg = {"role": "user", "content": f"📨 From chat \"{source_title}\":\n\n{text}", "meta": "Sent from another chat"}
    if docs:
        msg["docs"] = [{"name": d["name"], "text": d["text"]} for d in docs][:10]
        msg["attachments"] = ", ".join(d["name"] for d in docs)[:1000]
    if images:
        msg["images"] = [i if i.startswith("data:") else "data:image/jpeg;base64," + i for i in images][:MAX_IMAGES]
    with db() as conn:
        if row is None:
            msgs = clean_chat_messages([msg])
            cid = conn.execute("INSERT INTO chats(mode, title, created_at, updated_at, messages, title_custom) "
                               "VALUES(?,?,?,?,?,1)", (mode, title[:120], now, now, json.dumps(msgs, ensure_ascii=False))).lastrowid
            return cid, title[:120], True
        cur = conn.execute("SELECT messages FROM chats WHERE id=?", (row["id"],)).fetchone()
        msgs = clean_chat_messages(json.loads(cur["messages"]) + [msg])
        conn.execute("UPDATE chats SET messages=?, updated_at=? WHERE id=?",
                     (json.dumps(msgs, ensure_ascii=False), now, row["id"]))
        return row["id"], row["title"], False


def _cfb_streams(data: bytes) -> dict:
    """Minimal reader for the OLE compound files that old Office documents use. Returns {name: bytes}."""
    import struct
    if data[:8] != b"\xd0\xcf\x11\xe0\xa1\xb1\x1a\xe1":
        raise ValueError("not OLE")
    ssz = 1 << struct.unpack_from("<H", data, 0x1E)[0]
    mssz = 1 << struct.unpack_from("<H", data, 0x20)[0]
    dir_start = struct.unpack_from("<I", data, 0x30)[0]
    cutoff, minifat_start = struct.unpack_from("<II", data, 0x38)
    difat_start, ndifat = struct.unpack_from("<II", data, 0x44)
    sect = lambda n: data[512 + n * ssz: 512 + (n + 1) * ssz]
    fat_ids = [x for x in struct.unpack_from("<109I", data, 0x4C) if x < 0xFFFFFFFA]
    n = difat_start
    for _ in range(min(ndifat, 10000)):
        if n >= 0xFFFFFFFA:
            break
        vals = struct.unpack("<%dI" % (ssz // 4), sect(n))
        fat_ids += [x for x in vals[:-1] if x < 0xFFFFFFFA]
        n = vals[-1]
    fat = []
    for f in fat_ids:
        fat += struct.unpack("<%dI" % (ssz // 4), sect(f))

    def chain(start, table, limit=1_000_000):
        out, n = [], start
        while n < 0xFFFFFFFA and n < len(table) and len(out) < limit:
            out.append(n)
            n = table[n]
        return out
    directory = b"".join(sect(x) for x in chain(dir_start, fat))
    entries = []
    for k in range(0, len(directory) - 127, 128):
        e = directory[k:k + 128]
        nl = struct.unpack_from("<H", e, 0x40)[0]
        entries.append((e[:max(0, nl - 2)].decode("utf-16-le", "replace"), e[0x42],
                        struct.unpack_from("<I", e, 0x74)[0], struct.unpack_from("<I", e, 0x78)[0]))
    root = next(e for e in entries if e[1] == 5)
    ministream = b"".join(sect(x) for x in chain(root[2], fat))
    minifat_raw = b"".join(sect(x) for x in chain(minifat_start, fat))
    minifat = list(struct.unpack("<%dI" % (len(minifat_raw) // 4), minifat_raw))
    out = {}
    for name, typ, start, size in entries:
        if typ != 2:
            continue
        if size < cutoff:
            raw = b"".join(ministream[x * mssz:(x + 1) * mssz] for x in chain(start, minifat))
        else:
            raw = b"".join(sect(x) for x in chain(start, fat))
        out[name] = raw[:size]
    return out


def extract_legacy_doc(data: bytes) -> str:
    """Old Word 97-2003 .doc: read the document text through its piece table."""
    import struct
    try:
        streams = _cfb_streams(data)
        wd = streams["WordDocument"]
        if struct.unpack_from("<H", wd, 0)[0] != 0xA5EC:
            raise ValueError
        flags = struct.unpack_from("<H", wd, 0x0A)[0]
        if flags & 0x0100:
            raise ValueError("That .doc file is password-protected. Open it in Word and save it as .docx.")
        table = streams["1Table" if flags & 0x0200 else "0Table"]
        pos = 32
        csw = struct.unpack_from("<H", wd, pos)[0]; pos += 2 + csw * 2
        cslw = struct.unpack_from("<H", wd, pos)[0]
        ccp_text = struct.unpack_from("<I", wd, pos + 2 + 12)[0]
        pos += 2 + cslw * 4 + 2
        fc_clx, lcb_clx = struct.unpack_from("<II", wd, pos + 33 * 8)
        clx = table[fc_clx:fc_clx + lcb_clx]
        k = 0
        while k < len(clx) and clx[k] == 1:
            k += 3 + struct.unpack_from("<h", clx, k + 1)[0]
        if clx[k] != 2:
            raise ValueError
        lcb = struct.unpack_from("<I", clx, k + 1)[0]
        plc = clx[k + 5:k + 5 + lcb]
        n = (lcb - 4) // 12
        cps = struct.unpack_from("<%dI" % (n + 1), plc, 0)
        parts, got = [], 0
        for p in range(n):
            fc = struct.unpack_from("<I", plc, (n + 1) * 4 + p * 8 + 2)[0]
            count = cps[p + 1] - cps[p]
            if fc & 0x40000000:
                off = (fc & 0x3FFFFFFF) // 2
                parts.append(wd[off:off + count].decode("cp1252", "replace"))
            else:
                parts.append(wd[fc:fc + count * 2].decode("utf-16-le", "replace"))
            got += count
            if got >= ccp_text:
                break
        text = "".join(parts)[:ccp_text]
    except ValueError as e:
        if str(e):
            raise
        raise ValueError("That .doc file could not be read. Open it in Word and save it as .docx.")
    except Exception:
        raise ValueError("That .doc file could not be read. Open it in Word and save it as .docx.")
    text = re.sub(r"\x13[^\x13\x14\x15]*\x14", "", text)          # field instructions, keep results
    text = re.sub(r"\x13[^\x13\x14\x15]*\x15", "", text)
    text = text.replace("\x07\x07", "\n").replace("\x07\r", "\n").replace("\x07", "\t").replace("\r", "\n").replace("\x0b", "\n").replace("\x0c", "\n")
    text = re.sub(r"[\x00-\x08\x0e-\x1f]", "", text)
    if not text.strip():
        raise ValueError("No text found in that .doc file.")
    return text


def _docx_runs(text: str) -> str:
    out = []
    for part in re.split(r"(\*\*[^*]+\*\*|`[^`]+`|\*[^*\s][^*]*\*)", text):
        if not part:
            continue
        props = ""
        if part.startswith("**") and part.endswith("**") and len(part) > 4:
            part, props = part[2:-2], "<w:b/>"
        elif part.startswith("`") and part.endswith("`") and len(part) > 2:
            part, props = part[1:-1], '<w:rFonts w:ascii="Consolas" w:hAnsi="Consolas"/>'
        elif part.startswith("*") and part.endswith("*") and len(part) > 2:
            part, props = part[1:-1], "<w:i/>"
        part = re.sub(r"\[([^\]]+)\]\(([^)]+)\)", r"\1 (\2)", part)
        out.append(f'<w:r>{"<w:rPr>" + props + "</w:rPr>" if props else ""}<w:t xml:space="preserve">'
                   f'{html_lib.escape(part, quote=False)}</w:t></w:r>')
    return "".join(out)


def _docx_p(text: str, style: str = "", extra: str = "") -> str:
    sty = '<w:pStyle w:val="%s"/>' % style if style else ""
    ppr = "<w:pPr>" + sty + extra + "</w:pPr>" if (style or extra) else ""
    return f"<w:p>{ppr}{_docx_runs(text)}</w:p>"


def markdown_to_docx(md: str, title: str = "") -> bytes:
    """Turn a Markdown answer into a simple Word document (headings, lists, bold/italic, code, tables)."""
    body, lines, i = [], md.replace("\r\n", "\n").split("\n"), 0
    code_props = '<w:shd w:val="clear" w:color="auto" w:fill="F2F2F2"/><w:spacing w:after="0"/>'
    while i < len(lines):
        line = lines[i]
        fence = re.match(r"^\s*(```+|~~~+)", line)
        if fence:
            i += 1
            while i < len(lines) and not lines[i].strip().startswith(fence.group(1)):
                t = html_lib.escape(lines[i], quote=False)
                body.append(f'<w:p><w:pPr>{code_props}</w:pPr><w:r><w:rPr><w:rFonts w:ascii="Consolas" '
                            f'w:hAnsi="Consolas"/><w:sz w:val="19"/></w:rPr><w:t xml:space="preserve">{t}</w:t></w:r></w:p>')
                i += 1
            i += 1
            continue
        if line.strip().startswith("|") and i + 1 < len(lines) and re.match(r"^\s*\|?[\s:|-]+\|?\s*$", lines[i + 1]) \
                and "-" in lines[i + 1]:
            rows = []
            while i < len(lines) and lines[i].strip().startswith("|"):
                if not re.match(r"^\s*\|?[\s:|-]+\|?\s*$", lines[i]):
                    rows.append([c.strip() for c in lines[i].strip().strip("|").split("|")])
                i += 1
            cols = max(len(r) for r in rows)
            border = "".join(f'<w:{b} w:val="single" w:sz="4" w:color="999999"/>'
                             for b in ("top", "left", "bottom", "right", "insideH", "insideV"))
            xml = f'<w:tbl><w:tblPr><w:tblW w:w="0" w:type="auto"/><w:tblBorders>{border}</w:tblBorders></w:tblPr>'
            for ri, r in enumerate(rows):
                xml += "<w:tr>" + "".join(
                    "<w:tc><w:tcPr><w:tcW w:w=\"0\" w:type=\"auto\"/></w:tcPr>"
                    + _docx_p(("**" + c + "**") if ri == 0 and c else c) + "</w:tc>"
                    for c in r + [""] * (cols - len(r))) + "</w:tr>"
            body.append(xml + "</w:tbl>" + "<w:p/>")
            continue
        h = re.match(r"^(#{1,6})\s+(.*)$", line)
        b = re.match(r"^(\s*)[-*+]\s+(.*)$", line)
        n = re.match(r"^(\s*)(\d+)[.)]\s+(.*)$", line)
        if h:
            body.append(_docx_p(h.group(2).strip("# "), f"Heading{min(len(h.group(1)), 3)}"))
        elif b:
            body.append(_docx_p("\u2022 " + b.group(2), "", f'<w:ind w:left="{360 + 360 * (len(b.group(1)) // 2)}" w:hanging="240"/>'))
        elif n:
            body.append(_docx_p(f"{n.group(2)}. " + n.group(3), "", f'<w:ind w:left="{360 + 360 * (len(n.group(1)) // 2)}" w:hanging="300"/>'))
        elif re.match(r"^\s*(---+|\*\*\*+)\s*$", line):
            body.append('<w:p><w:pPr><w:pBdr><w:bottom w:val="single" w:sz="6" w:color="999999"/></w:pBdr></w:pPr></w:p>')
        elif line.startswith(">"):
            body.append(_docx_p(line.lstrip("> "), "", '<w:ind w:left="480"/>'))
        elif line.strip():
            body.append(_docx_p(line))
        i += 1
    if title.strip():
        body.insert(0, _docx_p(title.strip(), "Title"))
    ns = 'xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"'
    document = (f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:document {ns}><w:body>{"".join(body)}'
                '<w:sectPr><w:pgSz w:w="12240" w:h="15840"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" '
                'w:left="1440" w:header="720" w:footer="720" w:gutter="0"/></w:sectPr></w:body></w:document>')
    def style(sid, name, size, extra=""):
        return (f'<w:style w:type="paragraph" w:styleId="{sid}"><w:name w:val="{name}"/><w:basedOn w:val="Normal"/>'
                f'<w:next w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="240" w:after="80"/></w:pPr>'
                f'<w:rPr><w:b/>{extra}<w:sz w:val="{size}"/></w:rPr></w:style>')
    styles = (f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:styles {ns}>'
              '<w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:cs="Calibri"/>'
              '<w:sz w:val="22"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after="120" w:line="276" '
              'w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults>'
              '<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style>'
              + style("Title", "Title", 40) + style("Heading1", "heading 1", 32) + style("Heading2", "heading 2", 28)
              + style("Heading3", "heading 3", 24) + "</w:styles>")
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("[Content_Types].xml",
                   '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
                   '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
                   '<Default Extension="xml" ContentType="application/xml"/>'
                   '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
                   '<Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>')
        z.writestr("_rels/.rels",
                   '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
                   '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>')
        z.writestr("word/_rels/document.xml.rels",
                   '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
                   '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>')
        z.writestr("word/document.xml", document)
        z.writestr("word/styles.xml", styles)
    return buf.getvalue()


def chat_title(messages: list[dict]) -> str:
    first = next((m["content"] for m in messages if m["role"] == "user" and m["content"].strip()), "New chat")
    t = re.sub(r"\s+", " ", first).strip()
    return (t[:70] + "...") if len(t) > 70 else t


# --------------------------------------------------------------------------------------
# HTTP
# --------------------------------------------------------------------------------------
ARTIFACT_HEADERS = {
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "SAMEORIGIN",
    "Referrer-Policy": "no-referrer",
    # The artifact runs in a sandbox with an opaque origin: it cannot read the app's data or API, and
    # connect-src/default-src 'none' stop it reaching the network.
    "Content-Security-Policy": ("sandbox allow-scripts allow-modals allow-forms allow-pointer-lock allow-downloads; "
                                "default-src 'none'; script-src 'unsafe-inline' 'unsafe-eval'; "
                                "style-src 'unsafe-inline'; img-src data: blob:; media-src data: blob:; font-src data:; "
                                "connect-src 'none'; form-action 'none'; base-uri 'none'; frame-ancestors 'self'"),
}
SECURITY_HEADERS = {
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "DENY",
    "Referrer-Policy": "no-referrer",
    "Cross-Origin-Opener-Policy": "same-origin",
    "Cross-Origin-Resource-Policy": "same-origin",
    "Content-Security-Policy": ("default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
                                "img-src 'self' data: blob:; connect-src 'self'; frame-src 'self'; base-uri 'none'; "
                                "form-action 'none'; frame-ancestors 'none'"),
}


class Handler(BaseHTTPRequestHandler):
    server_version = f"LocalAIStudio/{APP_VERSION}"
    sys_version = ""

    def log_message(self, fmt, *args):
        # Strip query strings so search terms (merchant names) never reach the log file.
        log((fmt % args).split("?", 1)[0])

    def _headers(self, status: int, content_type: str, length: int | None = None, headers: dict | None = None):
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        if length is not None:
            self.send_header("Content-Length", str(length))
        for k, v in (headers or SECURITY_HEADERS).items():
            self.send_header(k, v)
        self.end_headers()

    def _send(self, status: int, body: bytes, content_type: str = "application/json; charset=utf-8"):
        self._headers(status, content_type, len(body))
        self.wfile.write(body)

    def _json(self, status: int, obj: dict):
        self._send(status, json.dumps(obj, ensure_ascii=False, default=str).encode("utf-8"))

    def _local_request_ok(self, api: bool) -> bool:
        host = (self.headers.get("Host") or "").strip().lower()
        if host not in (f"127.0.0.1:{PORT}", f"localhost:{PORT}", "127.0.0.1", "localhost"):
            return False  # blocks DNS-rebinding
        if not api:
            return True
        # A custom header cannot be sent cross-origin without a CORS preflight, which this
        # server never approves, so other websites can't drive the API (CSRF).
        if self.headers.get("X-Local-AI-Studio") != "1":
            return False
        origin = self.headers.get("Origin")
        if origin and origin not in (f"http://127.0.0.1:{PORT}", f"http://localhost:{PORT}"):
            return False
        site = self.headers.get("Sec-Fetch-Site")
        return not site or site in ("same-origin", "none")

    def _read_body(self, limit: int) -> bytes:
        try:
            length = int(self.headers.get("Content-Length") or "0")
        except ValueError:
            raise ValueError("Bad Content-Length")
        if length < 0 or length > limit:
            raise ValueError("Request too large")
        return self.rfile.read(length) if length else b""

    def _read_json(self, limit: int = 2 * 1024 * 1024) -> dict:
        if "application/json" not in (self.headers.get("Content-Type") or ""):
            raise ValueError("Expected JSON")
        raw = self._read_body(limit)
        data = json.loads(raw.decode("utf-8")) if raw else {}
        if not isinstance(data, dict):
            raise ValueError("Expected a JSON object")
        return data

    def do_OPTIONS(self):
        self._json(405, {"ok": False, "error": "Not allowed"})

    def do_GET(self):
        path = urlparse(self.path).path
        is_api = path.startswith("/api/")
        if not self._local_request_ok(is_api):
            return self._json(403, {"ok": False, "error": "Local access only."})
        try:
            if path in STATIC_FILES:
                name, ctype = STATIC_FILES[path]
                return self._send(200, (STATIC_DIR / name).read_bytes(), ctype)
            if path.startswith("/artifact/"):
                with _ARTIFACT_LOCK:
                    body = _ARTIFACTS.get(path[len("/artifact/"):])
                if body is None:
                    body = b"<!doctype html><p style='font:14px sans-serif;color:#888'>This preview expired. Click Run again.</p>"
                self._headers(200, "text/html; charset=utf-8", len(body), ARTIFACT_HEADERS)
                self.wfile.write(body)
                return None
            if path == "/api/chats":
                q = parse_qs(urlparse(self.path).query)
                mode = "money" if q.get("mode", ["chat"])[0] == "money" else "chat"
                with db() as conn:
                    rows = conn.execute("SELECT id, title, title_custom, updated_at FROM chats WHERE mode=? ORDER BY updated_at DESC LIMIT 300",
                                        (mode,)).fetchall()
                return self._json(200, {"ok": True, "chats": [dict(r) for r in rows]})
            if re.fullmatch(r"/api/chats/\d+", path):
                with db() as conn:
                    row = conn.execute("SELECT id, mode, title, messages FROM chats WHERE id=?", (int(path.rsplit("/", 1)[1]),)).fetchone()
                if not row:
                    return self._json(404, {"ok": False, "error": "That chat no longer exists."})
                return self._json(200, {"ok": True, "id": row["id"], "mode": row["mode"], "title": row["title"],
                                        "messages": json.loads(row["messages"])})
            if path == "/favicon.ico":
                return self._send(204, b"", "image/x-icon")
            if path == "/api/status":
                return self._json(200, app_status())
            if path == "/api/stats":
                s = query_summary({})
                with db() as conn:
                    imports = conn.execute("SELECT COUNT(*) AS n FROM import_log").fetchone()["n"]
                    cats = conn.execute(f"""SELECT category, COUNT(*) AS n,
                        COALESCE(SUM(CASE WHEN {spend_cond()} THEN -amount_cents ELSE 0 END),0) AS spend
                        FROM transactions GROUP BY category ORDER BY spend DESC""").fetchall()
                return self._json(200, {"ok": True, "summary": s, "imports": imports,
                                        "categories": [dict(r) for r in cats], "category_options": CATEGORIES})
            if path == "/api/transactions":
                q = parse_qs(urlparse(self.path).query)
                limit = _int_arg(q.get("limit", ["50"])[0], 50, 1, 500)
                search = q.get("q", [""])[0].strip()[:200]
                category = q.get("category", [""])[0].strip()[:100]
                clauses, params = [], []
                if search:
                    clauses.append("(LOWER(description) LIKE ? ESCAPE '\\' OR merchant LIKE ? ESCAPE '\\')")
                    params += [_like(search), _like(search)]
                if category:
                    clauses.append("category = ?")
                    params.append(category)
                where = _where(clauses)
                with db() as conn:
                    rows = conn.execute(f"""SELECT id, txn_date, description, amount_cents, category, account
                        FROM transactions{where} ORDER BY txn_date DESC, id DESC LIMIT ?""", params + [limit]).fetchall()
                    count = conn.execute(f"SELECT COUNT(*) AS n FROM transactions{where}", params).fetchone()["n"]
                return self._json(200, {"ok": True, "rows": [dict(r) for r in rows], "total": count})
            return self._json(404, {"ok": False, "error": "Not found"})
        except Exception as e:
            log(f"GET {path} error: {type(e).__name__}: {e}")
            return self._json(500, {"ok": False, "error": "A local application error occurred. See logs\\app.log."})

    def do_POST(self):
        path = urlparse(self.path).path
        if not self._local_request_ok(True):
            return self._json(403, {"ok": False, "error": "Local access only."})
        try:
            if path == "/api/chat":
                return self._chat()
            if path == "/api/exports/open":
                data = self._read_json()
                fpath = _EXPORTS.get(str(data.get("id") or ""))
                if not fpath or not fpath.exists():
                    return self._json(404, {"ok": False, "error": "File not found here any more. Look in your Downloads folder."})
                if os.name == "nt":
                    subprocess.Popen(["explorer", "/select,", str(fpath)])
                return self._json(200, {"ok": True})
            if path == "/api/artifact":
                data = self._read_json(MAX_ARTIFACT_BYTES * 2)
                return self._json(200, {"ok": True, "id": store_artifact(str(data.get("html") or ""))})
            if path == "/api/extract":
                q = parse_qs(urlparse(self.path).query)
                name = Path(unquote(q.get("filename", ["file.txt"])[0])).name[:120] or "file.txt"
                text = extract_text(name, self._read_body(MAX_DOC_UPLOAD))
                return self._json(200, {"ok": True, "name": name, "text": text, "chars": len(text)})
            if path == "/api/chats/save":
                data = self._read_json(12 * 1024 * 1024)
                msgs = clean_chat_messages(data.get("messages"))
                mode = "money" if data.get("mode") == "money" else "chat"
                now = datetime.now().isoformat(timespec="seconds")
                with db() as conn:
                    cid = data.get("id")
                    if isinstance(cid, int) and conn.execute("SELECT 1 FROM chats WHERE id=?", (cid,)).fetchone():
                        conn.execute("UPDATE chats SET title=CASE WHEN title_custom=1 THEN title ELSE ? END, updated_at=?, "
                                     "messages=? WHERE id=?", (chat_title(msgs), now, json.dumps(msgs, ensure_ascii=False), cid))
                    else:
                        cid = conn.execute("INSERT INTO chats(mode, title, created_at, updated_at, messages) VALUES(?,?,?,?,?)",
                                           (mode, chat_title(msgs), now, now, json.dumps(msgs, ensure_ascii=False))).lastrowid
                    title = conn.execute("SELECT title FROM chats WHERE id=?", (cid,)).fetchone()["title"]
                return self._json(200, {"ok": True, "id": cid, "title": title})
            if path == "/api/chats/rename":
                data = self._read_json()
                title = re.sub(r"\s+", " ", str(data.get("title") or "")).strip()[:120]
                if not title:
                    return self._json(400, {"ok": False, "error": "Type a title."})
                with db() as conn:
                    conn.execute("UPDATE chats SET title=?, title_custom=1 WHERE id=?", (title, int(data.get("id"))))
                return self._json(200, {"ok": True, "title": title})
            if path == "/api/chats/send":
                data = self._read_json(48 * 1024 * 1024)
                mode = "money" if data.get("mode") == "money" else "chat"
                text = str(data.get("content") or "").strip()[:200_000]
                docs = clean_documents(data.get("docs"))
                pics = clean_images(data.get("images"))
                if not text and not docs and not pics:
                    return self._json(400, {"ok": False, "error": "Nothing to send."})
                src = "an unsaved chat"
                row = None
                with db() as conn:
                    if isinstance(data.get("source_id"), int):
                        r = conn.execute("SELECT title FROM chats WHERE id=?", (data["source_id"],)).fetchone()
                        src = r["title"] if r else src
                    if isinstance(data.get("target_id"), int):
                        row = conn.execute("SELECT id, title FROM chats WHERE id=? AND mode=?", (data["target_id"], mode)).fetchone()
                        if not row:
                            return self._json(404, {"ok": False, "error": "That chat no longer exists."})
                new_title = re.sub(r"\s+", " ", str(data.get("new_title") or "")).strip()[:120]
                if row is None and not new_title:
                    return self._json(400, {"ok": False, "error": "Pick a chat or type a new chat name."})
                cid, title, created = deliver_to_chat(mode, row, new_title, text or "(attachments)", src, docs, pics)
                return self._json(200, {"ok": True, "id": cid, "title": title, "created": created})
            if path == "/api/chats/delete":
                data = self._read_json()
                with db() as conn:
                    if data.get("all") is True:
                        conn.execute("DELETE FROM chats WHERE mode=?", ("money" if data.get("mode") == "money" else "chat",))
                    else:
                        conn.execute("DELETE FROM chats WHERE id=?", (int(data.get("id")),))
                return self._json(200, {"ok": True})
            if path == "/api/import":
                q = parse_qs(urlparse(self.path).query)
                filename = Path(unquote(q.get("filename", ["bank.csv"])[0])).name[:255] or "bank.csv"
                pie = _bool_arg(q.get("positive_is_expense", ["false"])[0])
                order = q.get("date_order", ["auto"])[0]
                body = self._read_body(MAX_UPLOAD_BYTES)
                if not body:
                    return self._json(400, {"ok": False, "error": "No CSV file was received."})
                result = parse_csv_bytes(body, filename, pie, order if order in ("auto", "mdy", "dmy") else "auto")
                return self._json(200, {"ok": True, "result": result})
            if path == "/api/category":
                data = self._read_json()
                txn_id = int(data.get("id"))
                category = re.sub(r"\s+", " ", str(data.get("category") or "")).strip()[:50] or "Other"
                category = _CANONICAL.get(category.lower(), category)
                with db() as conn:
                    row = conn.execute("SELECT description, merchant FROM transactions WHERE id=?", (txn_id,)).fetchone()
                    if not row:
                        return self._json(404, {"ok": False, "error": "Transaction not found."})
                    key = row["merchant"] or clean_merchant(row["description"])
                    conn.execute("INSERT INTO merchant_rules(merchant_key, category, updated_at) VALUES(?,?,?) "
                                 "ON CONFLICT(merchant_key) DO UPDATE SET category=excluded.category, updated_at=excluded.updated_at",
                                 (key, category, datetime.now().isoformat(timespec="seconds")))
                    cur = conn.execute("UPDATE transactions SET category=? WHERE id=? OR (merchant=? AND merchant<>'' "
                                       "AND (amount_cents<0) = (SELECT amount_cents<0 FROM transactions WHERE id=?))",
                                       (category, txn_id, key, txn_id))
                return self._json(200, {"ok": True, "updated": cur.rowcount})
            if path == "/api/undo-import":
                with db() as conn:
                    latest = conn.execute("SELECT id, source_file, imported_at FROM import_log ORDER BY id DESC LIMIT 1").fetchone()
                    if not latest:
                        return self._json(404, {"ok": False, "error": "There is no import to undo."})
                    cur = conn.execute("DELETE FROM transactions WHERE import_id=? OR (import_id IS NULL AND source_file=? AND imported_at=?)",
                                       (latest["id"], latest["source_file"], latest["imported_at"]))
                    conn.execute("DELETE FROM import_log WHERE id=?", (latest["id"],))
                return self._json(200, {"ok": True, "filename": latest["source_file"], "rows_removed": cur.rowcount})
            if path == "/api/model":
                data = self._read_json()
                mid = data.get("id")
                if mid not in MODELS:
                    return self._json(400, {"ok": False, "error": "Unknown model."})
                s = load_settings()
                prev = model_tag(s["model"], s)
                s["model"] = mid
                save_settings(s)
                tag = model_tag(mid, s)
                if is_installed(tag, installed_models(force=True)):
                    warm_model(tag, s["keep_alive"], unload=prev)
                return self._json(200, app_status())
            if path == "/api/pull":
                data = self._read_json()
                mid = data.get("id")
                if mid not in MODELS:
                    return self._json(400, {"ok": False, "error": "Unknown model."})
                if installed_models(force=True) is None:
                    return self._json(503, {"ok": False, "error": "Ollama isn't running."})
                start_pull(model_tag(mid))
                return self._json(200, app_status())
            if path == "/api/settings":
                data = self._read_json()
                s = load_settings()
                mid = data.get("id") if data.get("id") in MODELS else s["model"]
                if "num_ctx" in data:
                    if data["num_ctx"] not in ALLOWED_CTX:
                        return self._json(400, {"ok": False, "error": "Unsupported context size."})
                    s["num_ctx"][mid] = data["num_ctx"]
                save_settings(s)
                return self._json(200, app_status())
            return self._json(404, {"ok": False, "error": "Not found"})
        except ClientGone:
            return None
        except (ValueError, TypeError, json.JSONDecodeError) as e:
            return self._json(400, {"ok": False, "error": str(e)[:300]})
        except Exception as e:
            log(f"POST {path} error: {type(e).__name__}: {e}\n{traceback.format_exc()}")
            return self._json(500, {"ok": False, "error": "A local application error occurred. See logs\\app.log."})

    def _chat(self):
        data = self._read_json(48 * 1024 * 1024)
        message = str(data.get("message") or "").strip()
        has_files = bool(data.get("images") or data.get("documents"))
        if not message and has_files:
            message = "Please look at the attached file(s)."
        if not message:
            return self._json(400, {"ok": False, "error": "Type a message first."})
        if len(message) > MAX_MESSAGE_CHARS:
            return self._json(400, {"ok": False, "error": f"Messages are limited to {MAX_MESSAGE_CHARS:,} characters."})
        history = data.get("history") if isinstance(data.get("history"), list) else []
        images = clean_images(data.get("images"))
        documents = clean_documents(data.get("documents"))
        self.close_connection = True
        self._headers(200, "application/x-ndjson; charset=utf-8")

        def emit(obj: dict) -> None:
            try:
                self.wfile.write((json.dumps(obj, ensure_ascii=False) + "\n").encode("utf-8"))
                self.wfile.flush()
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError, OSError):
                raise ClientGone()  # user pressed Stop / closed the window: abort generation

        try:
            chat_stream(emit, message, history, str(data.get("reasoning_mode") or "auto"), str(data.get("mode") or "chat"),
                        images, documents, data.get("chat_id") if isinstance(data.get("chat_id"), int) else None)
        except ClientGone:
            log("Chat stopped by the user.")
        except ValueError as e:
            try:
                emit({"type": "error", "error": str(e)})
            except ClientGone:
                pass
        except Exception as e:
            log(f"Chat error: {type(e).__name__}: {e}\n{traceback.format_exc()}")
            try:
                emit({"type": "error", "error": "Unexpected local error. See logs\\app.log."})
            except ClientGone:
                pass


def open_browser():
    time.sleep(1.0)
    url = f"http://{HOST}:{PORT}/"
    try:
        if os.name == "nt":
            pf86 = os.environ.get("ProgramFiles(x86)", r"C:\Program Files (x86)")
            pf = os.environ.get("ProgramFiles", r"C:\Program Files")
            cands = [Path(pf86) / "Microsoft/Edge/Application/msedge.exe", Path(pf) / "Microsoft/Edge/Application/msedge.exe",
                     Path(os.environ.get("LOCALAPPDATA", "")) / "Microsoft/Edge/Application/msedge.exe"]
            edge = next((p for p in cands if p.is_file()), None)
            if edge:
                # Separate browser profile: no extensions (which could read your financial data),
                # no sync of this page into your normal browser history.
                profile = DATA_DIR / "browser-profile"
                subprocess.Popen([str(edge), f"--app={url}", f"--user-data-dir={profile}", "--no-first-run",
                                  "--no-default-browser-check", "--disable-sync", "--window-size=1400,950"],
                                 stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                return
        webbrowser.open(url, new=2)
    except Exception as e:
        log(f"Browser open failed: {e}")


def main():
    initialize_db()
    try:
        server = ThreadingHTTPServer((HOST, PORT), Handler)
    except OSError as e:
        try:
            with _OPENER.open(f"http://{HOST}:{PORT}/", timeout=2) as r:
                page = r.read(4096).decode("utf-8", "replace")
            if "Local AI Studio" in page:
                print("Local AI Studio is already running. Opening its window...")
                open_browser()
                time.sleep(2)
                return
        except Exception:
            pass
        print(f"Could not start Local AI Studio on port {PORT}: {e}")
        print("Close the other program using this port (or set LOCAL_AI_STUDIO_PORT), then try again.")
        input("Press Enter to close...")
        return
    server.daemon_threads = True
    threading.Thread(target=ensure_ollama_running, daemon=True).start()
    threading.Thread(target=open_browser, daemon=True).start()
    print("=" * 62)
    print(f"  LOCAL AI STUDIO {APP_VERSION}")
    print("  Private: only reachable from this PC (127.0.0.1)")
    print(f"  Open: http://{HOST}:{PORT}/")
    print(f"  Data: {DATA_DIR}")
    print("  Keep this window open while you use the app. Close it to quit.")
    print("=" * 62)
    try:
        server.serve_forever(poll_interval=0.5)
    except KeyboardInterrupt:
        print("Stopping Local AI Studio...")
    finally:
        server.server_close()


if __name__ == "__main__":
    try:
        main()
    except Exception:
        traceback.print_exc()
        log("Fatal: " + traceback.format_exc())
        try:
            input("\nLocal AI Studio stopped because of the error above. Press Enter to close...")
        except Exception:
            pass
        sys.exit(1)
