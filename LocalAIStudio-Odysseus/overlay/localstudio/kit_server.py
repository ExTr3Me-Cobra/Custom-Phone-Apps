"""MCP helper: exact answers (arithmetic, units, dates, counting and sorting text, spreadsheet totals,
random picks). See kit.py. Nothing is written and nothing goes on a network; the table tool only reads
a file inside the user's own folder.
"""
from __future__ import annotations

import asyncio
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from mcp.server import Server  # noqa: E402
from mcp.server.stdio import stdio_server  # noqa: E402
from mcp.types import TextContent, Tool  # noqa: E402

from localstudio import netguard  # noqa: E402

netguard.install()

from localstudio import kit  # noqa: E402

# Everything the tools need is loaded NOW, before the server starts listening. On Windows a module
# that is first imported in the middle of a call can freeze the helper until the next message
# arrives (a first spreadsheet call once waited ten minutes).
try:
    from localstudio import lab as _lab  # noqa: E402,F401
except Exception:
    pass
try:
    import codecs  # noqa: E402,F401
    import openpyxl  # noqa: E402,F401
except Exception:
    pass

try:
    # The first spreadsheet call used to load the app's settings module in the middle of the call,
    # and on Windows that froze until the next message came in. Walk the whole path once now.
    kit._allowed_roots()
    Path.home().resolve()
    for _enc in ("utf-8-sig", "utf-16", "cp1252", "latin-1"):
        b"a,b".decode(_enc, "replace")
    import csv as _csv, io as _io  # noqa: E402
    list(_csv.reader(_io.StringIO("a,b\n1,2")))
    kit.calculate("1+1")
    kit.date_calc({"action": "today"})
except Exception:
    pass

server = Server("lskit")

_S = {"type": "string"}
TOOLS = [
    Tool(name="calculate",
         description=("Exact arithmetic and unit conversion. Use it for ANY sum you would otherwise work out in your head: "
                      "totals, percentages, tips, averages, interest, areas, powers, roots. expression is plain maths "
                      "such as (1250 * 12) / 7, 15% of 80, 80 + 15%, sqrt(2), 2^10, round(19.99 * 3, 2), avg(3, 4, 8), "
                      "or a conversion such as 5 miles in km, 72 F to C, 2.5 GB in MB. Several expressions: separate "
                      "them with ; and each gets its own line. Put the numbers themselves in, not names."),
         inputSchema={"type": "object", "properties": {"expression": _S}, "required": ["expression"]}),
    Tool(name="date_calc",
         description=("Exact date arithmetic. action 'between': days, weeks, months and years from one date to another "
                      "(from, to). action 'add': a date plus or minus days, weeks, months, years (negative goes back). "
                      "action 'weekday': which day of the week a date is. Dates as 2026-03-05 or March 5 2026; 'today' works."),
         inputSchema={"type": "object", "properties": {
             "action": {"type": "string", "enum": ["between", "add", "weekday", "today"]},
             "from": _S, "to": _S, "date": _S, "days": {"type": "integer"}, "weeks": {"type": "integer"},
             "months": {"type": "integer"}, "years": {"type": "integer"}}, "required": ["action"]}),
    Tool(name="text_tool",
         description=("Exact work on text you would otherwise do by eye. action 'count': characters, words, lines, and how "
                      "often 'find' (a letter, word or phrase) appears. 'sort': sort a list (one item per line or comma "
                      "separated; numbers sort as numbers; order 'desc' reverses; unique true drops repeats). 'unique': "
                      "drop repeats. 'compare': what differs between text and text2. 'find': every match of a regular "
                      "expression (pattern). 'encode'/'decode' (how: base64, url, hex) and 'hash' (how: sha256, md5)."),
         inputSchema={"type": "object", "properties": {
             "action": {"type": "string", "enum": ["count", "sort", "unique", "reverse", "compare", "find", "encode", "decode", "hash"]},
             "text": _S, "text2": _S, "find": _S, "pattern": _S, "order": _S, "unique": {"type": "boolean"}, "how": _S},
             "required": ["action", "text"]}),
    Tool(name="table",
         description=("Exact figures from a spreadsheet file (.csv, .tsv, .xlsx) in the user's folder, without reading it "
                      "all into the chat. path is the file's full path (find it with glob or ls). action 'describe': "
                      "columns, row count, first rows (do this first if you do not know the columns). action 'calculate': "
                      "stat (sum, average, min, max, median, count, distinct) of column, optionally for each value of "
                      "group_by. column may be a formula over columns such as units * unit_price. action 'rows': show "
                      "rows, with sort_by, descending and limit. where filters rows in every action, for example "
                      "[\"region = North\", \"units > 50\", \"date >= 2026-03-01\", \"name contains smith\"]. The file is only read."),
         inputSchema={"type": "object", "properties": {
             "path": _S, "action": {"type": "string", "enum": ["describe", "calculate", "rows"]},
             "stat": {"type": "string", "enum": ["sum", "average", "min", "max", "median", "count", "distinct"]},
             "column": _S, "group_by": _S, "where": {"type": "array", "items": _S}, "sort_by": _S,
             "descending": {"type": "boolean"}, "limit": {"type": "integer"}, "sheet": _S}, "required": ["path"]}),
    Tool(name="random",
         description=("Real randomness (you cannot produce it yourself). action 'pick': one or count of items. 'shuffle': "
                      "items in random order. 'number': whole number from min to max. 'dice': dice such as 2d6. 'coin'. "
                      "'password': a random password of length. 'uuid'."),
         inputSchema={"type": "object", "properties": {
             "action": {"type": "string", "enum": ["pick", "shuffle", "number", "dice", "coin", "password", "uuid"]},
             "items": {"type": "array", "items": _S}, "count": {"type": "integer"}, "min": {"type": "integer"},
             "max": {"type": "integer"}, "dice": _S, "length": {"type": "integer"}}, "required": ["action"]}),
]


def run(name: str, args: dict) -> str:
    if name == "calculate":
        expr = args.get("expression")
        if expr in (None, ""):
            expr = args.get("expressions") or args.get("expr") or args.get("input") or args.get("query") or ""
        return kit.calculate(expr)
    if name == "date_calc":
        return kit.date_calc(args)
    if name == "text_tool":
        return kit.text_tool(args)
    if name == "table":
        return kit.table(args)
    if name == "random":
        return kit.random_tool(args)
    raise kit.KitError(f"Unknown tool {name}")


@server.list_tools()
async def list_tools() -> list[Tool]:
    return TOOLS


@server.call_tool(validate_input=False)
async def call_tool(name: str, arguments: dict) -> list[TextContent]:
    args = arguments if isinstance(arguments, dict) else {}
    try:
        text = await asyncio.to_thread(run, name, args)
    except kit.KitError as e:
        text = f"Not done: {e}"
    except RecursionError:
        text = "Not done: that is nested too deeply."
    except Exception as e:                                   # never a Python traceback to the model
        text = f"Not done: the tool failed on that input ({type(e).__name__}). Check the values and try once more."
    if len(text) > 24000:
        text = text[:24000] + "\n... (cut short; narrow it down with a filter or limit)"
    return [TextContent(type="text", text=text)]


async def main() -> None:
    async with stdio_server() as (read, write):
        await server.run(read, write, server.create_initialization_options())


if __name__ == "__main__":
    asyncio.run(main())
