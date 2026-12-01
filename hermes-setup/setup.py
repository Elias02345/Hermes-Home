#!/usr/bin/env python3
"""Adds Hermes Home to an existing Hermes Agent. Standard library only, Python 3.10+.

  python3 setup.py check                      look, change nothing
  python3 setup.py plan   [options]           show every step, change nothing
  python3 setup.py apply  [options]           do it (safe to repeat)
  python3 setup.py verify                     check the result
  python3 setup.py pair   [--url URL]         pairing code for a display
  python3 setup.py rollback                   back to the state before the last apply

Options for plan/apply:
  --profile default     Hermes profile the displays use. The profile of your Telegram or other chat (usually default):
                        same memory, same conversations, chats stay as they are. A new name such as 'home' creates a
                        separate profile instead, with its own memory and conversations
  --bind 192.168.1.50   LAN address of this host for the server (default 127.0.0.1, then a reverse proxy is needed)
  --server local|URL|off   local = Hermes Home server (web UI and speech) as a Docker container on this host;
                        URL = it runs elsewhere; off = without
  --no-voice            server with web UI only, the phones do speech themselves
  --server-dir PATH     folder of the server (default ~/hermes-home)
  --secret-from FILE    file with a VOICE_SECRET= line, copied from a server that already runs
  --home-assistant      add ha-mcp to the profile (needs HASS_URL and HASS_TOKEN in the profile's .env)
  --link-default        the default profile (Telegram and others) may control the displays over MCP
  --no-restart          do not restart the gateway

No secrets are printed. Nothing is deleted; replaced files go to the backup folder.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import secrets
import shutil
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
PLUGIN = "home-display"
HA_MCP = "ha-mcp==@HA_MCP_VERSION@"
WS_PORT, MCP_PORT, VOICE_PORT = 8655, 8656, 8657
DEFAULT_TAG = "@TAG@"
TOOLSETS = ["web", "home_display", "homeassistant", "memory", "todo", "cronjob", "session_search", "vision", "clarify"]
SKILLS = ["home-display-control", "home-display-drawing", "home-display-delight", "home-display-computer-use", "home-automation", "home-music", "hermes-home-admin"]


def say(kind: str, text: str) -> None:
    print(f"[{kind}] {text}", flush=True)


def ok(t): say("OK", t)
def info(t): say("INFO", t)
def warn(t): say("WARNING", t)


def die(t: str) -> None:
    say("ERROR", t)
    sys.exit(1)


# ---- Hermes ----

def hermes_bin() -> str:
    b = os.environ.get("HERMES_BIN") or shutil.which("hermes")
    if not b:
        die("hermes not found. Run this in the container where Hermes runs, or set HERMES_BIN.")
    return b


def run(args: list[str], check: bool = True, timeout: int = 300) -> subprocess.CompletedProcess:
    env = {**os.environ, "PYTHONUTF8": "1", "NO_COLOR": "1"}
    p = subprocess.run(args, capture_output=True, text=True, encoding="utf-8", errors="replace", stdin=subprocess.DEVNULL, timeout=timeout, env=env)
    if check and p.returncode:
        die(f"{' '.join(args[:6])}: {(p.stderr or p.stdout).strip()[-400:]}")
    return p


def hermes(*a: str, profile: str = "", check: bool = True) -> subprocess.CompletedProcess:
    return run([hermes_bin(), *(["-p", profile] if profile and profile != "default" else []), *a], check)


def base_home() -> Path:
    h = Path(os.environ.get("HERMES_HOME") or Path.home() / ".hermes").expanduser()
    # Inside a profile HERMES_HOME may point at the profile itself.
    return h.parent.parent if h.parent.name == "profiles" else h


def profile_home(name: str) -> Path:
    return base_home() if name in ("", "default") else base_home() / "profiles" / name


def config_get(key: str, profile: str) -> str:
    p = hermes("config", "get", key, profile=profile, check=False)
    return p.stdout.strip() if p.returncode == 0 else ""


def env_keys(home: Path) -> dict[str, str]:
    return env_keys_of(home / ".env")


def env_keys_of(f: Path) -> dict[str, str]:
    out = {}
    for line in f.read_text(encoding="utf-8").splitlines() if f.exists() else []:
        m = re.match(r"\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)", line)
        if m:
            out[m[1]] = m[2].strip().strip("'\"")
    return out


def env_set(home: Path, values: dict[str, str]) -> None:
    """Keeps every other line; the file stays readable by the owner only."""
    f = home / ".env"
    lines = f.read_text(encoding="utf-8").splitlines() if f.exists() else []
    for k, v in values.items():
        hit = [i for i, l in enumerate(lines) if re.match(rf"\s*(export\s+)?{k}\s*=", l)]
        if hit:
            lines[hit[-1]] = f"{k}={v}"
        else:
            lines.append(f"{k}={v}")
    tmp = f.with_name(".env.hermes-home.tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as h:
        h.write("\n".join(lines) + "\n")
    os.replace(tmp, f)


# ---- environment ----

def lan_ip() -> str:
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("192.0.2.1", 9))  # no packet is sent
            return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"


def health(url: str) -> str:
    try:
        with urllib.request.urlopen(url, timeout=4) as r:
            return "ok" if r.status == 200 else str(r.status)
    except urllib.error.HTTPError as e:
        return e.read(80).decode(errors="replace").strip() or str(e.code)
    except OSError as e:
        return f"not reachable ({e.__class__.__name__})"


def docker() -> list[str] | None:
    if not shutil.which("docker"):
        return None
    return ["docker", "compose"] if run(["docker", "compose", "version"], check=False).returncode == 0 else None


def in_container() -> bool:
    return Path("/.dockerenv").exists() or Path("/run/.containerenv").exists()


def check_package() -> None:
    f = HERE / "SHA256SUMS"
    if not f.exists():
        return warn("SHA256SUMS is missing, package not checked")
    for line in f.read_text().splitlines():
        want, name = line.split("  ", 1)
        p = HERE / name
        if not p.exists() or hashlib.sha256(p.read_bytes()).hexdigest() != want:
            die(f"package damaged or changed: {name}")
    ok("package is unchanged")


def cmd_check(a) -> None:
    check_package()
    v = hermes("--version", check=False).stdout.strip().splitlines()
    ok(f"{v[0] if v else 'Hermes found'}")
    m = re.search(r"(\d+)\.(\d+)", v[0] if v else "")
    if m and (int(m[1]), int(m[2])) < (0, 23):
        warn("Tested with Hermes 0.23.5. Older versions: run hermes update first.")
    info(f"Hermes folder: {base_home()}")
    profs = sorted(p.name for p in (base_home() / "profiles").glob("*") if p.is_dir()) if (base_home() / "profiles").exists() else []
    info(f"Profiles: {', '.join(['default', *profs])}")
    info(f"Profile '{a.profile}': {'exists, displays share its memory and conversations' if profile_home(a.profile).exists() else 'will be created (own memory and conversations)'}")
    info(f"Network address of this machine: {lan_ip()}")
    if in_container():
        warn(f"Hermes runs in a container. Port {WS_PORT} must be published there, and --bind must be 0.0.0.0.")
    info("Docker: " + ("available, server possible (--server local)" if docker() else "not available, server only on another host"))
    keys = env_keys(profile_home(a.profile) if profile_home(a.profile).exists() else base_home())
    info("Home Assistant: " + ("access found in .env" if keys.get("HASS_URL") and keys.get("HASS_TOKEN") else "HASS_URL and HASS_TOKEN are missing in .env"))
    info("uvx (for ha-mcp): " + ("available" if shutil.which("uvx") else "missing"))
    for port, what in ((WS_PORT, "displays"), (MCP_PORT, "MCP"), (VOICE_PORT, "server")):
        with socket.socket() as s:
            s.settimeout(1)
            info(f"Port {port} ({what}): {'in use' if s.connect_ex(('127.0.0.1', port)) == 0 else 'free'}")
    bind, server = "0.0.0.0" if in_container() else lan_ip(), "local" if docker() else "off"
    print(f"\nSuggestion:\n  python3 {HERE / 'setup.py'} plan --profile {a.profile} --bind {bind} --server {server}")


# ---- plan ----

def tree(root: Path) -> dict[str, bytes]:
    return {p.relative_to(root).as_posix(): p.read_bytes() for p in root.rglob("*") if p.is_file() and "__pycache__" not in p.parts}


class Plan:
    def __init__(self, a, dry: bool):
        self.a, self.dry = a, dry
        self.home = profile_home(a.profile)
        self.backup = base_home() / "hermes-home-backups" / time.strftime("%Y%m%d-%H%M%S")
        self.log: dict = {"profile": a.profile, "saved": [], "new": [], "created_profile": False, "voice_dir": ""}

    def step(self, text: str, fn) -> None:
        if self.dry:
            return say("PLAN", text)
        fn()
        ok(text)

    def save(self, path: Path) -> None:
        """Copies a file or folder aside before it changes."""
        if str(path) in [x["path"] for x in self.log["saved"]] or str(path) in self.log["new"]:
            return
        if not path.exists():
            self.log["new"].append(str(path))
        else:
            target = self.backup / str(len(self.log["saved"]))
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copytree(path, target) if path.is_dir() else shutil.copy2(path, target)
            self.log["saved"].append({"path": str(path), "copy": str(target)})
        self.write_log()

    def write_log(self) -> None:
        self.backup.mkdir(parents=True, exist_ok=True)
        try:
            self.backup.chmod(0o700)
        except OSError:
            pass
        (self.backup / "state.json").write_text(json.dumps(self.log, indent=1), encoding="utf-8")

    def put_dir(self, src: Path, dst: Path) -> None:
        if tree(src) == tree(dst):
            return
        self.save(dst)
        if dst.exists():
            shutil.rmtree(dst)  # saved above
        shutil.copytree(src, dst, ignore=shutil.ignore_patterns("__pycache__"))

    def set(self, key: str, value: str) -> None:
        if not self.dry and config_get(key, self.a.profile) == value:
            return
        self.step(f"{self.a.profile}: {key} = {value or '(empty)'}", lambda: hermes("config", "set", key, value, profile=self.a.profile))


def cmd_apply(a, dry: bool) -> None:
    check_package()
    p = Plan(a, dry)
    if not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,30}", a.profile):
        die("profile name: only a-z, 0-9, - and _")
    if a.bind == "127.0.0.1" and a.server == "local":
        info("--bind 127.0.0.1: displays reach Hermes and the server only through a TLS reverse proxy.")
    # Everything that can be known up front stops here, before anything changes.
    if a.server == "local" and not docker():
        die("Docker Compose is missing. Use --server off, or start the folder server/ on a Docker host and pass --server ws://HOST:8657.")
    if a.server not in ("local", "off") and not re.match(r"(wss?://[A-Za-z0-9.:\[\]_/-]+|:\d+)$", a.server):
        die("--server: local, off, ws://…, wss://… or :PORT")
    if a.home_assistant:
        need_home_assistant(p)
    if not dry:
        p.write_log()

    if not p.home.exists():
        def create():
            hermes("profile", "create", a.profile, "--clone", "--no-alias", "--description", "Voice of the displays in the house (Hermes Home)")
            p.log["created_profile"] = True
            p.write_log()
        p.step(f"Create profile '{a.profile}' (takes over model, keys and skills, no messengers)", create)
    elif not dry:
        p.save(p.home / "config.yaml")
        p.save(p.home / ".env")

    p.step(f"Install plugin {PLUGIN}", lambda: p.put_dir(HERE / "plugin" / PLUGIN, p.home / "plugins" / PLUGIN))
    for s in SKILLS:
        p.step(f"Install skill {s}", lambda s=s: p.put_dir(HERE / "skills" / s, p.home / "skills" / "smart-home" / s))
    # The assistant the user normally talks to should be able to maintain the displays.
    if a.profile != "default":
        p.step("Install skill hermes-home-admin in the default profile", lambda: p.put_dir(HERE / "skills" / "hermes-home-admin", base_home() / "skills" / "smart-home" / "hermes-home-admin"))

    def enable():
        now = config_get("plugins.enabled", a.profile)
        try:
            have = json.loads(now.replace("'", '"')) if now.startswith("[") else [x.strip("- ").strip() for x in now.splitlines() if x.strip()]
        except ValueError:
            have = []
        have = [x for x in have if re.fullmatch(r"[A-Za-z0-9._/-]+", str(x))]
        if PLUGIN not in have:
            hermes("config", "set", "plugins.enabled", json.dumps([*have, PLUGIN]), profile=a.profile)
    p.step(f"{a.profile}: enable plugin {PLUGIN} (others stay enabled)", enable)

    p.set("gateway.platforms.home_display.enabled", "true")
    # With a server the displays never talk to this port; it only answers health checks.
    p.set("gateway.platforms.home_display.extra.host", "127.0.0.1" if a.server != "off" else a.bind)
    streaming(p)
    # No terminal and no files: a microphone in the room must not reach those.
    p.set("platform_toolsets.home_display", json.dumps(TOOLSETS))

    if a.server != "off":
        voice(p)
    if a.home_assistant:
        home_assistant(p)
    if a.link_default and a.profile != "default":
        link_default(p)

    if not a.no_restart:
        if dry:
            say("PLAN", "Restart the gateway (one gateway serves all profiles)")
        else:
            restart()
    else:
        info("Gateway not restarted. Later: hermes gateway restart")
    if dry:
        print("\nNothing changed. Use 'apply' instead of 'plan' to do it.")
    else:
        p.write_log()
        print(f"\nBackup: {p.backup}\nCheck:  python3 {HERE / 'setup.py'} verify --profile {a.profile}"
              f"\nPair:   python3 {HERE / 'setup.py'} pair --profile {a.profile}")
        if a.server == "local":
            b = "127.0.0.1" if a.bind == "0.0.0.0" else a.bind
            print(f"Web UI: http://{b}:{VOICE_PORT}  (setup code: docker compose --project-directory {Path(a.server_dir).expanduser()} exec server python main.py setup-code)")


def service() -> list[str] | None:
    """The systemd unit that runs the gateway. Without one "hermes gateway restart" would stay in the foreground."""
    if not shutil.which("systemctl"):
        return None
    for scope in (["--user"], []):
        r = run(["systemctl", *scope, "list-units", "--all", "--plain", "--no-legend", "hermes-gateway*"], check=False)
        if r.returncode == 0 and "hermes-gateway" in r.stdout:
            return scope
    return None


def streaming(p: Plan) -> None:
    """Speech needs streamed answers. Where streaming was off, the other chats of this profile keep it off."""
    now = config_get("streaming.enabled", p.a.profile).lower() if p.home.exists() else ""
    if now == "true":
        return
    if p.home.exists():
        for name in chats(p.a.profile):
            p.set(f"display.platforms.{name}.streaming", "false")
    p.set("streaming.enabled", "true")


def chats(profile: str) -> list[str]:
    """Messaging platforms configured in this profile, by section and by their tokens."""
    known = ("telegram", "discord", "slack", "whatsapp", "signal", "matrix", "mattermost", "email", "sms", "teams", "google_chat", "line", "feishu", "dingtalk", "wecom", "qqbot", "weixin", "bluebubbles", "irc", "ntfy")
    keys = " ".join(env_keys(profile_home(profile))).lower()
    text = config_get("gateway.platforms", profile).lower() + config_get("platforms", profile).lower()
    return [n for n in known if n in text or f"{n}_" in keys]


def restart() -> None:
    if service() is None:
        return warn("No systemd service found. Please restart the gateway yourself now (Docker: restart the Hermes container).")
    r = hermes("gateway", "restart", check=False)
    if r.returncode:
        warn("could not restart the gateway: " + (r.stderr or r.stdout).strip()[-200:])
    else:
        ok("gateway restarted")


def voice(p: Plan) -> None:
    a = p.a
    remote = a.server != "local"
    root = Path(a.server_dir).expanduser()
    known = env_keys(p.home).get("HOMEDISPLAY_VOICE_SECRET", "") or (env_keys(root).get("VOICE_SECRET", "") if not remote else "")
    if a.secret_from:
        known = env_keys_of(Path(a.secret_from).expanduser()).get("VOICE_SECRET", "")
        if len(known) < 32:
            die(f"no VOICE_SECRET= line with at least 32 characters in {a.secret_from}")
    key = known if len(known) >= 32 else secrets.token_urlsafe(48)
    local = f"ws://{'127.0.0.1' if a.bind == '0.0.0.0' else a.bind}:{VOICE_PORT}"

    def hermes_side():
        p.save(p.home / ".env")
        env_set(p.home, {"HOMEDISPLAY_VOICE_URL": a.server.rstrip("/") if remote else local, "HOMEDISPLAY_VOICE_SECRET": key})
    p.step("Enter the server in the Hermes profile (the secret is generated and not shown)", hermes_side)
    if remote:
        info(f"VOICE_SECRET on the server must equal HOMEDISPLAY_VOICE_SECRET in {p.home / '.env'}.")
        return
    dc = docker()
    def files():
        root.mkdir(parents=True, exist_ok=True)
        for n in ("docker-compose.yml", "docker-compose.hostnet.yml"):
            p.save(root / n)
            shutil.copy2(HERE / "server" / n, root / n)
        (root / "data").mkdir(exist_ok=True)
        p.save(root / ".env")
        if not (root / ".env").exists():
            shutil.copy2(HERE / "server" / ".env.example", root / ".env")
        bind = "0.0.0.0" if a.bind == "0.0.0.0" else a.bind
        if "TAG" not in env_keys(root):
            env_set(root, {"TAG": DEFAULT_TAG})
        env_set(root, {"VOICE_SECRET": key, "BIND_ADDR": bind, "VOICE": "off" if a.no_voice else "on"})
        p.log["voice_dir"] = str(root)
        p.write_log()
    p.step(f"Server folder {root} (data only in {root / 'data'})", files)

    def image():
        tag = env_keys(root)["TAG"]
        name = env_keys(root).get("IMAGE") or "ghcr.io/elias02345/hermes-home"
        if run(["docker", "image", "inspect", f"{name}:{tag}"], check=False).returncode == 0:
            return
        if run(["docker", "pull", f"{name}:{tag}"], check=False, timeout=1800).returncode == 0:
            return
        warn("the image is not available in the registry; building it once from this package.")
        run(["docker", "build", "-t", f"{name}:{tag}", str(HERE / "server")], timeout=1800)
    p.step("Get the server image", image)
    p.step("Start the server" + ("" if a.no_voice else " (first start downloads about 850 MB of models)"),
           lambda: run([*dc, "--project-directory", str(root), "-f", str(root / "docker-compose.yml"), "up", "-d", "--remove-orphans"], timeout=1800))


def need_home_assistant(p: Plan) -> None:
    keys = env_keys(p.home if p.home.exists() else base_home())
    if not (keys.get("HASS_URL") and keys.get("HASS_TOKEN")):
        die(f"HASS_URL and HASS_TOKEN are missing in {p.home / '.env'}. The user enters them there (never in the chat), then repeat apply.")
    if not shutil.which("uvx"):
        die("uvx is missing. Install it: https://docs.astral.sh/uv/ (or leave out --home-assistant)")


def home_assistant(p: Plan) -> None:
    entry = {"command": "uvx", "args": ["--from", HA_MCP, "ha-mcp"],
             "env": {"HOMEASSISTANT_URL": "${HASS_URL}", "HOMEASSISTANT_TOKEN": "${HASS_TOKEN}"}}
    p.step(f"{p.a.profile}: MCP server homeassistant ({HA_MCP})",
           lambda: hermes("config", "set", "mcp_servers.homeassistant", json.dumps(entry), profile=p.a.profile))


def link_default(p: Plan) -> None:
    def link():
        p.save(base_home() / "config.yaml")
        p.save(base_home() / ".env")
        out = hermes("home-display", "mcp", profile=p.a.profile).stdout
        token = re.search(r"Bearer (\S+)", out)
        if not token:
            die("MCP token not readable")
        env_set(base_home(), {"HOMEDISPLAY_MCP_TOKEN": token[1]})
        hermes("config", "set", "mcp_servers.home_display", json.dumps(
            {"url": f"http://127.0.0.1:{MCP_PORT}/mcp", "headers": {"Authorization": "Bearer ${HOMEDISPLAY_MCP_TOKEN}"}}))
    p.step("Default profile: MCP server home_display (announcements and display control from Telegram and others)", link)


# ---- verify, pair, rollback ----

def cmd_verify(a) -> None:
    bad = 0
    home = profile_home(a.profile)

    def test(name: str, good: bool, hint: str = ""):
        nonlocal bad
        bad += not good
        say("OK" if good else "ERROR", name + (f": {hint}" if hint else ""))
    test("Profile", home.exists(), str(home))
    v = hermes("plugins", "validate", str(home / "plugins" / PLUGIN), check=False)
    test("Plugin valid", v.returncode == 0, "" if v.returncode == 0 else (v.stdout + v.stderr).strip()[-200:])
    test("Plugin enabled", PLUGIN in config_get("plugins.enabled", a.profile))
    for s in SKILLS:
        test(f"Skill {s}", (home / "skills" / "smart-home" / s / "SKILL.md").exists())
    bind = config_get("gateway.platforms.home_display.extra.host", a.profile) or "127.0.0.1"
    host = "127.0.0.1" if bind == "0.0.0.0" else bind
    for _ in range(20):
        h = health(f"http://{host}:{WS_PORT}/health")
        if h == "ok":
            break
        time.sleep(2)
    test(f"Plugin runs in the gateway ({host}:{WS_PORT})", h == "ok", h)
    env = env_keys(home)
    url = env.get("HOMEDISPLAY_VOICE_URL", "")
    if url:
        u = f"http://{host}{url}" if url.startswith(":") else url.replace("ws", "http", 1)
        s = health(u.rstrip("/") + "/health")
        test("Server", s == "ok", s if s != "loading" else "still loading the models, check again later")
        linked = health(u.rstrip("/") + "/health/hermes")
        test("Server and Hermes are connected", linked == "ok", "" if linked == "ok" else f"{linked}; same secret on both sides?")
        test("Shared secret", len(env.get("HOMEDISPLAY_VOICE_SECRET", "")) >= 32)
    if config_get("mcp_servers.homeassistant.command", a.profile):
        r = hermes("mcp", "test", "homeassistant", profile=a.profile, check=False)
        test("ha-mcp", r.returncode == 0, "" if r.returncode == 0 else (r.stdout + r.stderr).strip()[-200:])
    print(f"\n{'All good.' if not bad else f'{bad} item(s) open.'}")
    sys.exit(1 if bad else 0)


def cmd_pair(a) -> None:
    bind = config_get("gateway.platforms.home_display.extra.host", a.profile) or "127.0.0.1"
    server = env_keys(profile_home(a.profile)).get("HOMEDISPLAY_VOICE_URL", "")
    url = a.url or (server if server.startswith("ws") else f"ws://{lan_ip() if bind in ('0.0.0.0', '127.0.0.1') else bind}{server or f':{WS_PORT}'}")
    if "127.0.0.1" in url and not a.url:
        warn("This address works on this machine only. Pass the address of the reverse proxy with --url wss://…")
    print(hermes("home-display", "pair", "--url", url, profile=a.profile).stdout.strip())


def cmd_rollback(a) -> None:
    all_ = sorted((base_home() / "hermes-home-backups").glob("*/state.json"))
    if not all_:
        die("no backup found")
    st = json.loads(all_[-1].read_text(encoding="utf-8"))
    info(f"Backup: {all_[-1].parent}")
    aside = all_[-1].parent / "replaced"
    if st["voice_dir"]:
        dc = docker()
        if dc:
            run([*dc, "--project-directory", st["voice_dir"], "-f", str(Path(st["voice_dir"]) / "docker-compose.yml"), "stop"], check=False)
            ok("server stopped (data stays)")
    for x in [*st["saved"], *({"path": n, "copy": ""} for n in st["new"])]:
        path = Path(x["path"])
        if path.exists():
            aside.mkdir(exist_ok=True)
            shutil.move(str(path), str(aside / f"{len(list(aside.iterdir()))}-{path.name}"))
        if x["copy"]:
            src = Path(x["copy"])
            shutil.copytree(src, path) if src.is_dir() else shutil.copy2(src, path)
        ok(("restored: " if x["copy"] else "removed: ") + str(path))
    if st["created_profile"]:
        hermes("config", "set", "gateway.platforms.home_display.enabled", "false", profile=st["profile"], check=False)
        info(f"Profile '{st['profile']}' stays (pairings, history). Delete it only on request: hermes profile delete {st['profile']}")
    all_[-1].rename(all_[-1].with_name("state.rolled-back.json"))
    restart()


def main() -> None:
    for s in (sys.stdout, sys.stderr):
        s.reconfigure(encoding="utf-8", errors="replace")
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("cmd", choices=["check", "plan", "apply", "verify", "pair", "rollback"])
    ap.add_argument("--profile", default="default")
    ap.add_argument("--bind", default="127.0.0.1")
    ap.add_argument("--server", default="off")
    ap.add_argument("--no-voice", action="store_true")
    ap.add_argument("--secret-from", default="")
    ap.add_argument("--server-dir", default="~/hermes-home")
    ap.add_argument("--home-assistant", action="store_true")
    ap.add_argument("--link-default", action="store_true")
    ap.add_argument("--no-restart", action="store_true")
    ap.add_argument("--url", default="")
    a = ap.parse_args()
    {"check": cmd_check, "plan": lambda a: cmd_apply(a, True), "apply": lambda a: cmd_apply(a, False),
     "verify": cmd_verify, "pair": cmd_pair, "rollback": cmd_rollback}[a.cmd](a)


if __name__ == "__main__":
    main()
