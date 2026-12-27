"""MCP helper: make a downloadable file (Word, text, CSV, PowerShell...) for the user.

Files are written only into the app's own export folder, never into the
user's folders. The user gets a download link and saves it where they like.
"""
from __future__ import annotations

import asyncio
import json
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from mcp.server import Server  # noqa: E402
from mcp.server.stdio import stdio_server  # noqa: E402
from mcp.types import TextContent, Tool  # noqa: E402

from localstudio import netguard  # noqa: E402

netguard.install()

from localstudio import new_export_token, state  # noqa: E402
from localstudio.docx_writer import markdown_to_docx  # noqa: E402

TEXT_FORMATS = {
    "txt": "txt", "text": "txt", "md": "md", "markdown": "md", "csv": "csv", "tsv": "tsv",
    "ps1": "ps1", "powershell": "ps1", "psm1": "psm1", "bat": "bat", "cmd": "cmd",
    "html": "html", "htm": "html", "css": "css", "js": "js", "json": "json", "xml": "xml",
    "yaml": "yaml", "yml": "yml", "ini": "ini", "log": "log", "py": "py", "svg": "svg",
    "reg": "reg", "srt": "srt",
}
MAX_CHARS = 2_000_000

server = Server("lsfiles")


def _safe_name(filename: str, ext: str) -> str:
    stem = Path(str(filename or "").replace("\\", "/").split("/")[-1]).stem or "document"
    # No brackets: a ")" in the name would cut the download link short in the chat window.
    stem = re.sub(r"[^\w\- .]+", "_", stem).strip(" ._")[:80] or "document"
    if stem.upper() in ("CON", "PRN", "AUX", "NUL") or re.fullmatch(r"(?i)(COM|LPT)\d", stem):
        stem += "_file"                                  # names Windows keeps for devices
    return f"{stem}.{ext}"


def make_file(filename: str, fmt: str, content: str, title: str = "") -> dict:
    fmt = str(fmt or "").lower().lstrip(".")
    if not fmt and "." in str(filename or ""):
        fmt = str(filename).rsplit(".", 1)[-1].lower()
    if fmt in ("doc", "word"):
        fmt = "docx"
    content = str(content or "")
    if len(content) > MAX_CHARS:
        raise ValueError("That file is too large to create.")
    if fmt == "docx":
        name = _safe_name(filename, "docx")
        data = markdown_to_docx(content, title)
    elif fmt in TEXT_FORMATS:
        ext = TEXT_FORMATS[fmt]
        name = _safe_name(filename, ext)
        text = content.replace("\r\n", "\n")
        if ext in ("txt", "ps1", "psm1", "bat", "cmd", "reg", "csv", "log", "ini"):
            text = text.replace("\n", "\r\n")  # Windows line endings for Notepad and friends
        # BOM so PowerShell 5 and Excel read UTF-8 correctly
        bom = "﻿" if ext in ("ps1", "psm1", "csv", "txt") else ""
        data = (bom + text).encode("utf-8")
    else:
        raise ValueError(f"Unsupported format '{fmt}'. Use docx, txt, md, csv, ps1, html, json and similar.")
    token = new_export_token()
    folder = state.exports_dir() / token
    folder.mkdir(parents=True, exist_ok=True)
    (folder / name).write_bytes(data)
    return {"name": name, "url": f"/lo/exports/{token}/{name}", "bytes": len(data)}


@server.list_tools()
async def list_tools() -> list[Tool]:
    return [Tool(
        name="create_file",
        description=("Create a file the user can download: a Word document (format 'docx', write the content "
                     "in Markdown: headings, lists, bold, tables), or a text-type file (txt, md, csv, ps1, "
                     "html, json, xml, yaml...). Returns a download link to give the user. Never use this "
                     "to change the user's existing files; it only makes new downloads."),
        inputSchema={
            "type": "object",
            "properties": {
                "filename": {"type": "string", "description": "File name, e.g. 'Budget plan.docx'"},
                "format": {"type": "string", "description": "docx, txt, md, csv, ps1, html, json, ..."},
                "content": {"type": "string", "description": "The full file content (Markdown for docx)"},
                "title": {"type": "string", "description": "Optional document title (docx)"},
            },
            "required": ["filename", "content"],
        },
    )]


@server.call_tool()
async def call_tool(name: str, arguments: dict) -> list[TextContent]:
    if name != "create_file":
        return [TextContent(type="text", text=f"Unknown tool {name}")]
    try:
        info = make_file(arguments.get("filename", ""), arguments.get("format", ""),
                         arguments.get("content", ""), arguments.get("title", ""))
    except Exception as e:
        return [TextContent(type="text", text=f"Could not create the file: {e}")]
    text = (f"Created {info['name']} ({info['bytes']:,} bytes). Give the user this download link "
            f"exactly: [Download {info['name']}]({info['url']})")
    return [TextContent(type="text", text=text + "\n" + json.dumps(info))]


async def main() -> None:
    async with stdio_server() as (read, write):
        await server.run(read, write, server.create_initialization_options())


if __name__ == "__main__":
    asyncio.run(main())
