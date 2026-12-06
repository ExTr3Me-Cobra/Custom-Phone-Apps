"""Unit tests for Local AI Studio. Run from the LocalAIStudio folder:  python -m unittest discover tests"""
import base64
import json
import sys
import tempfile
import unittest
from datetime import date
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import app  # noqa: E402


class TempDB(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        app.DATA_DIR = Path(self.tmp.name)
        app.DB_PATH = app.DATA_DIR / "t.sqlite3"
        app.SETTINGS_PATH = app.DATA_DIR / "settings.json"
        app.LOG_DIR = app.DATA_DIR / "logs"
        app.initialize_db()

    def tearDown(self):
        self.tmp.cleanup()

    def imp(self, text, **kw):
        return app.parse_csv_bytes(text.encode("utf-8"), "t.csv", **kw)


class Money(unittest.TestCase):
    def test_parse(self):
        cases = {"12.34": 1234, "-12.34": -1234, "$1,234.56": 123456, "(45.00)": -4500, "45.00-": -4500,
                 "-$12.00": -1200, "$-12.00": -1200, "+3": 300, "12.345": 1235, ".5": 50, "1.234,56": 123456,
                 "12,50": 1250, "100.00 CR": 10000, "100.00 DR": -10000, "100.00DR": -10000, "−12.00": -1200,
                 "USD 5.00": 500}
        for raw, want in cases.items():
            self.assertEqual(app.parse_money(raw), want, raw)

    def test_rejects_garbage(self):
        for raw in ("NaN", "Infinity", "1e5", "abc", "", "-", "1.2.3", "12-34"):
            self.assertIsNone(app.parse_money(raw), raw)

    def test_format(self):
        self.assertEqual(app.money(-123456), "-$1,234.56")
        self.assertEqual(app.money(5), "$0.05")


class Dates(unittest.TestCase):
    def test_parse(self):
        self.assertEqual(app.parse_date("01/31/2024"), "2024-01-31")
        self.assertEqual(app.parse_date("2024-01-31T10:00:00Z"), "2024-01-31")
        self.assertEqual(app.parse_date("31/01/2024"), "2024-01-31")  # unambiguous day-first
        self.assertEqual(app.parse_date("05/01/2024", dayfirst=True), "2024-01-05")
        self.assertEqual(app.parse_date("01/31/2024 1:45:00 PM"), "2024-01-31")
        self.assertEqual(app.parse_date("Jan 5, 2024"), "2024-01-05")
        self.assertEqual(app.parse_date("31.01.2024"), "2024-01-31")
        self.assertIsNone(app.parse_date("2024-13-45"))
        self.assertIsNone(app.parse_date("hello"))

    def test_dayfirst(self):
        self.assertTrue(app.detect_dayfirst(["05/01/2024", "25/01/2024"]))
        self.assertFalse(app.detect_dayfirst(["01/25/2024"]))
        self.assertIsNone(app.detect_dayfirst(["01/02/2024"]))

    def test_ranges(self):
        t = date(2026, 3, 15)
        r = app.default_date_range
        self.assertEqual(r("spending this month", t), ("2026-03-01", "2026-03-15"))
        self.assertEqual(r("how much did I spend this month on everything", t), ("2026-03-01", "2026-03-15"))
        self.assertEqual(r("last month", t), ("2026-02-01", "2026-02-28"))
        self.assertEqual(r("last year", t), ("2025-01-01", "2025-12-31"))
        self.assertEqual(r("last 3 months", t), ("2025-12-15", "2026-03-15"))
        self.assertEqual(r("in march 2024", t), ("2024-03-01", "2024-03-31"))
        self.assertEqual(r("in december", t), ("2025-12-01", "2025-12-31"))
        self.assertEqual(r("during 2024", t), ("2024-01-01", "2024-12-31"))
        self.assertEqual(r("from 2024-02-01 to 2024-01-01", t), ("2024-01-01", "2024-02-01"))
        self.assertEqual(r("what may I buy", t), (None, None))
        self.assertEqual(r("total ever", t), (None, None))
        self.assertEqual(app.add_months(date(2026, 3, 31), -1), date(2026, 2, 28))


class Categories(unittest.TestCase):
    def test_word_boundaries(self):
        self.assertEqual(app.suggest_category("HERTZ CAR RENTAL", -5000), "Travel")
        self.assertEqual(app.suggest_category("CURRENT ACCOUNT FEE service fee", -500), "Fees")
        self.assertEqual(app.suggest_category("MCDONALDS 1234", -900), "Restaurants")
        self.assertEqual(app.suggest_category("UBER EATS", -900), "Restaurants")
        self.assertEqual(app.suggest_category("UBER TRIP", -900), "Gas & Transportation")

    def test_positive(self):
        self.assertEqual(app.suggest_category("AMAZON MKTPLACE", 2500), "Shopping")  # refund
        self.assertEqual(app.suggest_category("ACME PAYROLL", 250000), "Income")
        self.assertEqual(app.suggest_category("ZELLE FROM BOB", 2500), "Transfers")
        self.assertEqual(app.suggest_category("MOBILE DEPOSIT", 2500), "Income")

    def test_merchant(self):
        self.assertEqual(app.clean_merchant("STARBUCKS #1234 SEATTLE WA"), app.clean_merchant("STARBUCKS #987 SEATTLE WA"))
        self.assertEqual(app.clean_merchant("POS PURCHASE STARBUCKS 1234"), "starbucks")


class CsvImport(TempDB):
    def test_basic_and_duplicates(self):
        csv_text = "Date,Description,Amount\n01/05/2024,STARBUCKS #12,-5.00\n01/05/2024,STARBUCKS #12,-5.00\n01/06/2024,PAYROLL ACME,1000.00\n"
        r = self.imp(csv_text)
        self.assertEqual((r["rows_added"], r["rows_duplicate"], r["rows_skipped"]), (3, 0, 0))
        r = self.imp(csv_text)
        self.assertEqual((r["rows_added"], r["rows_duplicate"]), (0, 3))
        s = app.query_summary()
        self.assertEqual((s["income_cents"], s["spending_cents"], s["net_cents"]), (100000, 1000, 99000))

    def test_transaction_date_vs_merchant_name(self):
        r = self.imp("Transaction Date,Merchant Name,Amount\n2024-01-05,COFFEE SHOP,-3.50\n")
        self.assertEqual(r["detected"]["description"], "Merchant Name")
        self.assertEqual(r["rows_added"], 1)

    def test_value_date_not_amount(self):
        r = self.imp("Booking Date,Value Date,Details,Amount\n2024-01-05,2024-01-06,SHOP,-3.50\n")
        self.assertEqual(r["detected"]["amount"], "Amount")

    def test_debit_credit_and_blank(self):
        r = self.imp("Date,Description,Debit,Credit\n01/05/2024,GROCERY,12.00,\n01/06/2024,DEPOSIT,,50.00\n01/07/2024,EMPTY,,\n")
        self.assertEqual((r["rows_added"], r["rows_skipped"]), (2, 1))
        s = app.query_summary()
        self.assertEqual((s["spending_cents"], s["income_cents"]), (1200, 5000))

    def test_type_column(self):
        self.imp("Date,Description,Amount,Type\n01/05/2024,GROCERY,12.00,Debit\n01/06/2024,PAYCHECK,50.00,Credit\n")
        s = app.query_summary()
        self.assertEqual((s["spending_cents"], s["income_cents"]), (1200, 5000))

    def test_preamble_and_headerless(self):
        r = self.imp("Account: Checking\nExported 2024-02-01\n\nDate,Description,Amount\n01/05/2024,SHOP,-1.00\n")
        self.assertEqual(r["rows_added"], 1)
        r = self.imp('"01/08/2024","-25.00","*","","CHECKCARD WALGREENS 123"\n"01/09/2024","100.00","*","","DEPOSIT"\n')
        self.assertEqual(r["rows_added"], 2)
        self.assertEqual(r["detected"]["description"], "Column 5")

    def test_bad_amount_skipped_not_crash(self):
        r = self.imp("Date,Description,Amount\n01/05/2024,A,Infinity\n01/05/2024,B,NaN\n01/05/2024,C,-1\n")
        self.assertEqual((r["rows_added"], r["rows_skipped"]), (1, 2))

    def test_dayfirst_file(self):
        r = self.imp("Date,Description,Amount\n05/01/2024,A,-1\n25/01/2024,B,-1\n")
        self.assertEqual(r["date_order"], "DD/MM")
        self.assertEqual(app.query_summary()["first_date"], "2024-01-05")

    def test_utf16(self):
        data = "Date,Description,Amount\n01/05/2024,CAFÉ,-1\n".encode("utf-16")
        r = app.parse_csv_bytes(data, "u.csv")
        self.assertEqual(r["rows_added"], 1)

    def test_refund_reduces_spending(self):
        self.imp("Date,Description,Amount\n01/05/2024,AMAZON MKTPLACE,-100.00\n01/09/2024,AMAZON MKTPLACE,30.00\n")
        s = app.query_summary()
        self.assertEqual((s["spending_cents"], s["income_cents"], s["net_cents"]), (7000, 0, -7000))

    def test_analysis_ops(self):
        self.imp("Date,Description,Amount\n"
                 "01/05/2024,STARBUCKS #1,-5.00\n02/05/2024,STARBUCKS #2,-7.00\n03/05/2024,TARGET 99,-50.00\n"
                 "03/06/2024,TRANSFER TO SAVINGS,-500.00\n03/07/2024,PAYROLL,1000.00\n")
        a = app.analyze_transactions
        self.assertEqual(a({"operation": "total_spending"})["total_cents"], 6200)
        self.assertEqual(a({"operation": "total_spending", "include_transfers": "false"})["total_cents"], 6200)
        self.assertEqual(a({"operation": "total_spending", "include_transfers": True})["total_cents"], 56200)
        avg = a({"operation": "average_spending"})
        self.assertEqual((avg["calendar_months"], avg["average_monthly_cents"]), (3, 2067))
        top = a({"operation": "top_merchants"})["rows"]
        self.assertEqual((top[0]["label"], top[1]["label"], top[1]["total_cents"]), ("target", "starbucks", 1200))
        self.assertEqual(a({"operation": "merchant_total", "merchant": "starbucks"})["total_cents"], 1200)
        self.assertEqual(a({"operation": "category_total", "category": "Restaurants"})["total_cents"], 1200)
        self.assertEqual(a({"operation": "total_spending", "date_from": "2024-03-01", "date_to": "2024-03-31"})["total_cents"], 5000)
        self.assertEqual(a({"operation": "largest_transactions"})["rows"][0]["amount_cents"], -5000)
        self.assertEqual(len(a({"operation": "monthly_spending"})["rows"]), 3)
        self.assertEqual(app.search_transactions({"merchant": "100%_x"})["total_matches"], 0)
        with self.assertRaises(ValueError):
            a({"operation": "total_spending", "date_from": "2024-13-01"})
        with self.assertRaises(ValueError):
            app.search_transactions({"min_amount": "abc"})
        out = app.render_result(a({"operation": "category_breakdown"}), "x")
        self.assertIn("| Restaurants | $12.00 | 2 |", out)


class Reasoning(unittest.TestCase):
    def test_auto(self):
        f = app.auto_reasoning_effort
        self.assertEqual(f("hi"), "off")
        self.assertEqual(f("what is 2+2"), "off")
        self.assertEqual(f("What is the capital of France?"), "off")
        self.assertEqual(f("what is the difference between TCP and UDP"), "medium")
        self.assertEqual(f("write a short poem about cats"), "low")
        self.assertEqual(f("Give me a formal proof that sqrt 2 is irrational"), "xhigh")
        self.assertEqual(f("how much did I spend this month"), "low")

    def test_resolve_levels(self):
        lv = [False, "low", "medium", "xhigh"]
        self.assertEqual(app.resolve_reasoning_effort("xhigh", "x", lv)[0], "xhigh")
        self.assertIs(app.resolve_reasoning_effort("off", "x", lv)[0], False)
        self.assertEqual(app.resolve_reasoning_effort("xhigh", "x", [False, "low", "medium", "high"])[0], "high")
        self.assertIs(app.resolve_reasoning_effort("medium", "x", [False, True])[0], True)
        self.assertIs(app.resolve_reasoning_effort("off", "x", [False, True])[0], False)
        self.assertIsNone(app.resolve_reasoning_effort("medium", "x", [])[0])

    def test_finance_detection(self):
        self.assertTrue(app.is_personal_finance_question("How much have I spent on food last month?"))
        self.assertFalse(app.is_personal_finance_question("Explain how banks create money"))
        self.assertEqual(app.fallback_tool_plan("how much did I spend on food last month")[1],
                         {"operation": "category_total", "category": "food"})


class Safety(unittest.TestCase):
    def test_tags(self):
        self.assertTrue(app.is_allowed_tag("qwen3.6:35b-a3b"))
        self.assertFalse(app.is_allowed_tag("gpt-oss:120b-cloud"))
        self.assertFalse(app.is_allowed_tag("qwen3:cloud"))
        self.assertFalse(app.is_allowed_tag("../../etc"))

    def test_ollama_url_is_loopback(self):
        self.assertTrue(app.OLLAMA_URL.startswith("http://127.0.0.1:"))


class Context(TempDB):
    def test_history_trimmed_to_fit(self):
        hist = [{"role": "user" if i % 2 == 0 else "assistant", "content": "x" * 9000} for i in range(20)]
        msgs, used = app.build_messages("hello", hist, 8192, 2048)
        self.assertLessEqual(used, 8192 - 2048)
        self.assertEqual(msgs[0]["role"], "system")
        self.assertEqual(msgs[1]["role"], "user")
        with self.assertRaises(ValueError):
            app.build_messages("y" * 60000, [], 8192, 2048)

    def test_modes_separate(self):
        chat, _ = app.build_messages("how much did I spend", [], 8192, 2048, "chat", True, True)
        money, _ = app.build_messages("how much did I spend", [], 8192, 2048, "money", True, True)
        self.assertNotIn("Imported banking data", chat[0]["content"])
        self.assertIn("MUST call", money[0]["content"])


class Attachments(TempDB):
    def test_docx_and_text(self):
        import io as _io, zipfile as _zf
        buf = _io.BytesIO()
        with _zf.ZipFile(buf, "w") as z:
            z.writestr("word/document.xml", "<w:document><w:body><w:p><w:r><w:t>Hello &amp; bye</w:t></w:r></w:p>"
                                            "<w:p><w:r><w:t>Line 2</w:t></w:r></w:p></w:body></w:document>")
        self.assertEqual(app.extract_text("a.docx", buf.getvalue()), "Hello & bye\nLine 2")
        self.assertEqual(app.extract_text("s.ps1", b"Get-ChildItem\r\n"), "Get-ChildItem")
        with self.assertRaises(ValueError):
            app.extract_text("a.pdf", b"%PDF-1.4")
        with self.assertRaises(ValueError):
            app.extract_text("x.bin", b"\x00\x01\x02" * 10)

    def test_images_and_message(self):
        imgs = app.clean_images(["data:image/jpeg;base64,/9j/4AAQSkZJRgABAQ=="])
        self.assertEqual(imgs, ["/9j/4AAQSkZJRgABAQ=="])
        with self.assertRaises(ValueError):
            app.clean_images(["x"] * 3 + ["data:,%%%"])
        content = app.compose_user_content("summarize", [{"name": "n.txt", "text": "abc"}])
        self.assertIn("Attached file: n.txt", content)
        msgs, _ = app.build_messages(content, [], 8192, 2048, images=imgs)
        self.assertEqual(msgs[-1]["images"], imgs)

    def test_chat_save_cleaning(self):
        m = app.clean_chat_messages([{"role": "user", "content": "hi"}, {"role": "system", "content": "x"},
                                     {"role": "assistant", "content": "yo", "meta": "Qwen", "evil": 1}])
        self.assertEqual(m, [{"role": "user", "content": "hi"}, {"role": "assistant", "content": "yo", "meta": "Qwen"}])
        self.assertEqual(app.chat_title(m), "hi")

    def test_artifact_store(self):
        aid = app.store_artifact("<p>x</p>")
        self.assertEqual(app._ARTIFACTS[aid], b"<p>x</p>")



class CrossChatAndWordTests(TempDB):
    def test_word_tool_saves_only_when_asked(self):
        app.downloads_dir = lambda: Path(self.tmp.name)
        ctx = {"mode": "chat", "chat_id": None, "user_message": "make this a word document", "documents": []}
        events = []
        r = app.run_chat_tool("create_word_document", {"title": "My Plan", "content": "# Plan\n\n- one"}, ctx, events.append)
        self.assertTrue(r.startswith("Done"))
        self.assertTrue((Path(self.tmp.name) / "My Plan.docx").exists())
        app.run_chat_tool("create_word_document", {"title": "My Plan", "content": "x"}, ctx, events.append)
        self.assertTrue((Path(self.tmp.name) / "My Plan (2).docx").exists())
        ctx["user_message"] = "tell me a joke"
        r = app.run_chat_tool("create_word_document", {"title": "J", "content": "x"}, ctx, events.append)
        self.assertTrue(r.startswith("Not saved"))

    def test_docx_export_round_trip(self):
        d = app.markdown_to_docx("# Title\n\nSome **bold** & <text>.\n\n- a\n\n| A | B |\n|---|---|\n| 1 | 2 |\n\n```\ncode\n```", "Doc")
        text = app.extract_text("x.docx", d)
        for part in ("Doc", "Title", "bold & <text>.", "A\tB", "1\t2", "code"):
            self.assertIn(part, text)

    def test_old_word_doc(self):
        data = (Path(__file__).parent / "sample_old_word.doc").read_bytes()
        text = app.extract_text("x.doc", data)
        self.assertTrue(text.startswith("Hello world from an old Word file."))
        self.assertIn("café", text)
        self.assertIn("Line 300 of", text)
        with self.assertRaises(ValueError):
            app.extract_text("x.doc", b"not a word file at all")

    def test_pictures_saved_and_sent(self):
        pic = "data:image/jpeg;base64," + base64.b64encode(b"\xff\xd8\xff" + b"0" * 50).decode()
        msgs = app.clean_chat_messages([{"role": "user", "content": "hi", "images": [pic, "javascript:x"]}])
        self.assertEqual(msgs[0]["images"], [pic])
        cid, title, created = app.deliver_to_chat("chat", None, "Pics", "look", "src", None, [pic.split(",", 1)[1]])
        self.assertTrue(created)
        with app.db() as conn:
            saved = json.loads(conn.execute("SELECT messages FROM chats WHERE id=?", (cid,)).fetchone()["messages"])
        self.assertEqual(saved[0]["images"], [pic])

    def test_history_pictures_only_with_vision(self):
        pic = base64.b64encode(b"\xff\xd8\xff" + b"0" * 50).decode()
        hist = [{"role": "user", "content": "see", "images": [pic]}, {"role": "assistant", "content": "ok"}]
        msgs, _ = app.build_messages("again", hist, 8192, 1024, vision=True)
        self.assertEqual(msgs[1]["images"], [pic])
        msgs, _ = app.build_messages("again", hist, 8192, 1024, vision=False)
        self.assertNotIn("images", msgs[1])

if __name__ == "__main__":
    unittest.main()
