"""Process-wide outbound network guard for the main Odysseus process.

Medusa AI Studio's rule: the process that holds your files, chats and memory
never talks to the internet. Only the separate web-helper process may, and it
is never given any of that data.

This module patches the socket layer so that, in this process, name lookups
and connections are only allowed to:
  * loopback addresses (Ollama, the app itself, local MCP helpers), and
  * a small fixed list of model-download hosts, used only by explicit
    "download this model file" actions (image-editor add-ons, embeddings).
Everything else raises ``PermissionError`` before a single packet leaves.

Web research is done only by the separate web-helper process (see
web_agent_server.py), so nothing in this process ever needs the general web.

The guard blocks DNS too: a name lookup can itself carry data out.
"""
from __future__ import annotations

import ipaddress
import logging
import socket

logger = logging.getLogger("localstudio.netguard")

# Model files only. Fixed hosts, no user data in the URLs that use them.
DOWNLOAD_HOSTS = (
    "huggingface.co", "cdn-lfs.huggingface.co", "cdn-lfs-us-1.huggingface.co",
    "cas-bridge.xethub.hf.co", "transfer.xethub.hf.co",
    "github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com",
    "raw.githubusercontent.com",
)

_installed = False
_orig_getaddrinfo = socket.getaddrinfo
_orig_connect = socket.socket.connect
_orig_connect_ex = socket.socket.connect_ex
_resolved_ok: dict[str, float] = {}


def _host_is_download(host: str) -> bool:
    h = (host or "").lower().rstrip(".")
    return any(h == d or h.endswith("." + d) for d in DOWNLOAD_HOSTS)


def _is_loopback(addr: str) -> bool:
    try:
        ip = ipaddress.ip_address(addr.split("%", 1)[0])
    except ValueError:
        return False
    if ip.is_loopback:
        return True
    if isinstance(ip, ipaddress.IPv6Address) and ip.ipv4_mapped and ip.ipv4_mapped.is_loopback:
        return True
    return ip.is_unspecified


def _name_ok(host) -> bool:
    if host is None:
        return True
    if isinstance(host, bytes):
        host = host.decode("idna", "ignore")
    host = str(host).strip().lower().rstrip(".")
    if host in ("localhost", "localhost.localdomain", "ip6-localhost", "ip6-loopback", ""):
        return True
    if _is_loopback(host):
        return True
    return _host_is_download(host)


def _guarded_getaddrinfo(host, *args, **kwargs):
    if not _name_ok(host):
        logger.warning("Blocked outbound lookup from the main process: %s", host)
        raise PermissionError(f"Medusa AI Studio blocked an internet lookup for {host!r} "
                              "(the main app is not allowed online)")
    res = _orig_getaddrinfo(host, *args, **kwargs)
    if host and not _is_loopback(str(host)) and str(host).lower() not in ("localhost",):
        for r in res:
            try:
                _resolved_ok[r[4][0]] = 1.0
            except Exception:
                pass
    return res


def _addr_ok(address) -> bool:
    try:
        host = address[0]
    except (TypeError, IndexError):
        return True  # AF_UNIX and friends
    if not isinstance(host, str):
        return True
    if _is_loopback(host) or host == "localhost":
        return True
    # A literal IP is only allowed if it came from a permitted name lookup.
    return host in _resolved_ok


def _guarded_connect(self, address):
    if self.family in (socket.AF_INET, socket.AF_INET6) and not _addr_ok(address):
        logger.warning("Blocked outbound connection from the main process: %s", address)
        raise PermissionError(f"Medusa AI Studio blocked an internet connection to {address!r}")
    return _orig_connect(self, address)


def _guarded_connect_ex(self, address):
    if self.family in (socket.AF_INET, socket.AF_INET6) and not _addr_ok(address):
        logger.warning("Blocked outbound connection from the main process: %s", address)
        raise PermissionError(f"Medusa AI Studio blocked an internet connection to {address!r}")
    return _orig_connect_ex(self, address)


def install() -> None:
    global _installed
    if _installed:
        return
    socket.getaddrinfo = _guarded_getaddrinfo
    socket.socket.connect = _guarded_connect
    socket.socket.connect_ex = _guarded_connect_ex
    _installed = True
    logger.info("Outbound network guard active: main process limited to this PC")
