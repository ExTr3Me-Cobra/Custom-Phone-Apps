"""MCP helper: lets Demi edit a picture with Viper Vision's tools.

This process does no editing itself. It hands the steps to the Medusa app on this PC (127.0.0.1
only), with a key the app made when it started. The app works on the picture open in Viper
Vision, or reads a picture file of the user's and makes a new download; it never changes the
user's file and never downloads a model.
"""
from __future__ import annotations

import asyncio
import json
import os
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from mcp.server import Server  # noqa: E402
from mcp.server.stdio import stdio_server  # noqa: E402
from mcp.types import TextContent, Tool  # noqa: E402

from localstudio import netguard  # noqa: E402

netguard.install()

from localstudio.viper_demi import STEPS_HELP  # noqa: E402

server = Server("lsviper")
URL = os.environ.get("LS_VIPER_URL", "")
KEY = os.environ.get("LS_VIPER_KEY", "")


def _post(body: dict) -> dict:
    req = urllib.request.Request(URL + "/lo/api/viper/demi", data=json.dumps(body).encode(), method="POST",
                                 headers={"Content-Type": "application/json", "X-Viper-Key": KEY, "X-LocalStudio": "1"})
    with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req, timeout=30) as r:
        return json.loads(r.read(200_000))


def _send(args: dict) -> str:
    if not URL.startswith("http://127.0.0.1:") or not KEY:
        return "Picture editing is not available right now."
    try:
        job = str(_post(args).get("job") or "")
        if not job:
            return "Picture editing did not work."
        end = time.time() + 1800                     # a big upscale on a slow PC can take minutes
        while time.time() < end:
            time.sleep(0.5)
            state = _post({"job": job})
            if state.get("done"):
                return str((state.get("result") or {}).get("text") or "Nothing was done.")
        return "Picture editing took too long and was left running."
    except urllib.error.HTTPError as e:
        return f"Picture editing did not work (the app answered {e.code})."
    except Exception as e:
        return f"Picture editing did not work ({type(e).__name__})."


@server.list_tools()
async def list_tools() -> list[Tool]:
    return [Tool(
        name="edit_picture",
        description=("Edit a picture with Viper Vision's tools. picture is \"open\" for the picture the user has open in "
                     "Viper Vision (the change shows there and can be undone), or the full path of a picture file in "
                     "the user's folder (the file is only read; you get a download link to a new edited copy). "
                     "You cannot see the picture through this tool: when a step needs a position and you do not know "
                     "it, ask the user or look with inspect_media first. " + STEPS_HELP),
        inputSchema={
            "type": "object",
            "properties": {
                "picture": {"type": "string", "description": "\"open\", or the full path of a picture file"},
                "steps": {"type": "array", "description": "The steps, done in order",
                          "items": {"type": "object", "properties": {"do": {"type": "string"}}, "required": ["do"]}},
                "format": {"type": "string", "description": "For a file: jpg, png or webp. Leave out to keep its type."},
            },
            "required": ["steps"],
        },
    )]


@server.call_tool(validate_input=False)
async def call_tool(name: str, arguments: dict) -> list[TextContent]:
    if name != "edit_picture":
        return [TextContent(type="text", text=f"Unknown tool {name}")]
    args = arguments if isinstance(arguments, dict) else {}
    steps = args.get("steps")
    if steps is None:                                # the list under another name, or one step given directly
        steps = next((args[k] for k in ("step", "edits", "operations", "actions", "ops") if args.get(k)), None)
        if steps is None and (args.get("do") or args.get("op")):
            steps = [{k: v for k, v in args.items() if k not in ("picture", "format")}]
    if isinstance(steps, str):                       # some models send the list as text
        try:
            steps = json.loads(steps)
        except ValueError:
            steps = None
    if isinstance(steps, dict):
        steps = [steps]
    text = await asyncio.to_thread(_send, {"picture": args.get("picture") or "open", "steps": steps,
                                           "format": args.get("format") or ""})
    return [TextContent(type="text", text=text)]


async def main() -> None:
    async with stdio_server() as (read, write):
        await server.run(read, write, server.create_initialization_options())


if __name__ == "__main__":
    asyncio.run(main())
