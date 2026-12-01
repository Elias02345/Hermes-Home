"""hermes home-display pair | list | revoke <id> | mcp"""

from __future__ import annotations

import time
from urllib.parse import quote

from .hub import lan_ip
from .store import CODE_TTL, Store


def setup(parser) -> None:
    sub = parser.add_subparsers(dest="home_display_cmd")
    pair = sub.add_parser("pair", help="Create a one-time pairing code")
    pair.add_argument("--url", default="", help="Address the device should use, e.g. wss://home.example.org")
    sub.add_parser("list", help="List paired devices")
    sub.add_parser("revoke", help="Revoke a device").add_argument("device")
    sub.add_parser("mcp", help="Show MCP address and token")


def handle(args) -> None:
    store = Store.open()
    cmd = getattr(args, "home_display_cmd", None)
    if cmd == "pair":
        code = store.new_code()
        url = args.url or f"ws://{lan_ip()}:8655"
        print(f"Pairing code: {code}  (valid {CODE_TTL // 60} minutes, single use)")
        print(f"Address:      {url}")
        print(f"Link:         hermeshome://pair?url={quote(url, safe='')}&code={code}")
    elif cmd == "revoke":
        print("Revoked." if store.revoke(args.device) else "No such device.")
    elif cmd == "mcp":
        from .mcp_http import token
        print("URL:    http://127.0.0.1:8656/mcp")
        print(f"Header: Authorization: Bearer {token()}")
    else:
        for d in store.devices():
            state = "revoked" if d["revoked"] else "active"
            day = time.strftime("%Y-%m-%d", time.localtime(d["created"]))
            print(f"{d['id']}  {d['name'] or '-':<20} {d['room'] or '-':<14} {state}  {day}")
