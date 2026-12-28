#!/usr/bin/env python3
"""
Local web page for the sticker packs: shows every pack and its stickers, adds 7TV links and
removes stickers.

    python tools/7tv_ui.py            opens http://127.0.0.1:8770 in the browser
    tools/start_ui.bat                same thing, with a double click

Only a page on top of 7tv_pack.py: same conversion, same checks. It listens on this computer
only, and changes nothing until "Adaugă" or "Șterge" is pressed.
"""
from __future__ import annotations

import argparse
import dataclasses
import importlib
import json
import mimetypes
import os
import sys
import threading
import time
import traceback
import urllib.error
import urllib.parse
import urllib.request
import webbrowser
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
tv = importlib.import_module("7tv_pack")  # the name starts with a digit, so no plain import

PAGE = ROOT / "7tv_ui.html"
SERVER_NAME = "7tv-sticker-ui"
PORTS = range(8770, 8780)
MAX_BODY = 2 * 1024 * 1024


def code_version() -> list[int]:
    return [(ROOT / name).stat().st_mtime_ns for name in ("7tv_ui.py", "7tv_pack.py")]


# The page is read from disk every time, but this program is not: after an update the page may
# ask for things an old server doesn't know. STARTED_WITH tells when that is the case.
STARTED_WITH = code_version()


class UserError(Exception):
    """A problem to show in the page as it is."""


def file_info(path: Path) -> tuple[int, int]:
    """(size, modification time in ms), or zeros if the file is missing."""
    try:
        stat = path.stat()
    except OSError:
        return 0, 0
    return stat.st_size, stat.st_mtime_ns // 1_000_000


class App:
    """State shared by the request threads."""

    def __init__(self, assets: Path, jobs: int):
        self.assets = assets
        self.jobs = jobs
        self.lock = threading.Lock()
        self.write_lock = threading.Lock()  # held from reading contents.json until it is written back
        self.removal: tv.Removal | None = None  # the last one, for undo
        self.emotes: dict[str, tv.Emote] = {}  # found by check(), used again by plan() and add()
        self.job: dict = {"state": "idle"}

    # ----------------------------------------------------------------- read

    def packs(self) -> dict:
        contents, _ = tv.load_contents(self.assets)
        packs = []
        for p in contents["sticker_packs"]:
            folder = self.assets / p["identifier"]
            stickers = []
            for s in p["stickers"]:
                size, version = file_info(folder / s["image_file"])
                stickers.append({"file": s["image_file"], "emojis": s.get("emojis") or [],
                                 "text": s.get("accessibility_text") or "", "size": size, "version": version})
            packs.append({"id": p["identifier"], "name": p["name"], "base": tv.pack_base(p["identifier"]),
                          "animated": bool(p.get("animated_sticker_pack")), "tray": p["tray_image_file"],
                          "tray_version": file_info(folder / p["tray_image_file"])[1], "stickers": stickers})
        return {"packs": packs, "max": tv.PACK_MAX, "min": tv.PACK_MIN, "assets": str(self.assets),
                "outdated": code_version() != STARTED_WITH}

    def asset(self, identifier: str, file_name: str) -> Path | None:
        """Only files listed in contents.json are served."""
        contents, _ = tv.load_contents(self.assets)
        for p in contents["sticker_packs"]:
            if p["identifier"] == identifier:
                if file_name == p["tray_image_file"] or any(s["image_file"] == file_name for s in p["stickers"]):
                    path = self.assets / identifier / file_name
                    return path if path.is_file() else None
        return None

    # ----------------------------------------------------------------- check and plan

    def check(self, body: dict) -> dict:
        """Looks pasted links up on 7TV and says where each emote would go."""
        contents, _ = tv.load_contents(self.assets)
        names = tv.pack_names(contents)
        pack = str(body.get("pack") or "").strip()
        requests, errors = tv.parse_text(str(body.get("text") or ""), tv.to_base(pack, names) if pack else None,
                                         names, "rândul ")
        emotes, failed = tv.resolve_all(requests)
        items = []
        for e in emotes:
            self.emotes[e.id] = e
            items.append({"id": e.id, "pack": e.pack, "name": e.name,
                          "emojis": e.emojis or tv.guess_emojis(e.name)})
        return {"items": self.plan(items), "errors": errors + failed}

    def from_items(self, items: list[dict], contents: dict) -> list[tv.Emote]:
        """The emotes as edited in the page."""
        names = tv.pack_names(contents)
        emotes = []
        for item in items:
            # A page opened before the code changed may still name a family the old way ("LoL").
            pack = tv.to_base(str(item["pack"]), names)
            known = self.emotes.get(item["id"])
            if known is None:  # the server was restarted since the links were checked
                known = tv.resolve(tv.Request(pack, "emote", item["id"], [], None, item["id"]))[0]
                self.emotes[known.id] = known
            name = str(item["name"]).strip() or known.name
            emojis = [str(x) for x in item.get("emojis") or []][:tv.MAX_EMOJIS]
            emotes.append(dataclasses.replace(known, pack=pack, name=name, emojis=emojis,
                                              custom_name=known.custom_name or name != known.name))
        return emotes

    def plan(self, items: list[dict]) -> list[dict]:
        """Adds to every item its status and target pack, from what 7TV says is animated."""
        contents, _ = tv.load_contents(self.assets)
        emotes = self.from_items(items, contents)
        new, already = tv.split_existing(emotes, contents)
        placements, skipped = tv.plan([(e, {"animated": e.animated}) for e in new], contents)
        status = {}
        for e in already:
            file_name = f"{tv.file_stem(e.name, e.id)}.webp".lower()
            status[e.id] = {"status": "exists", "family": next(
                p["name"] for p in contents["sticker_packs"] if tv.pack_base(p["identifier"]) == e.pack
                and any(s["image_file"].lower() == file_name for s in p["stickers"]))}
        for s in skipped:
            status.update({e.id: {"status": s.kind} for e in s.emotes})
        for pl in placements:
            for _, _, e in pl.added:
                status[e.id] = {"status": "new", "target": pl.pack["name"], "target_new": pl.is_new}
        out = []
        for e in emotes:
            small = next((f["name"] for f in e.files if f.get("name") == "2x.webp"), tv.pick_file(e.files)["name"])
            host = e.host_url if e.host_url.startswith("http") else "https:" + e.host_url
            out.append({"id": e.id, "pack": e.pack, "name": e.name, "emojis": e.emojis, "animated": e.animated,
                        "image": f"{host}/{small}", "family": tv.friendly_name(tv.pack_family(e.pack, e.animated)[0]),
                        **status[e.id]})
        return out

    # ----------------------------------------------------------------- add

    def add(self, items: list[dict]) -> dict:
        if not items:
            raise UserError("Nu ai niciun emote de adăugat.")
        with self.lock:
            if self.job["state"] == "running":
                raise UserError("O adăugare e deja în curs.")
            self.job = {"state": "running", "done": 0, "total": len(items), "current": "", "errors": []}
        threading.Thread(target=self.run_job, args=(items,), daemon=True).start()
        return self.job

    def run_job(self, items: list[dict]) -> None:
        job = self.job

        def progress(done, total, emote, result, error):
            tv.log_progress(done, total, emote, result, error)
            if error:
                job["errors"].append(f"{emote.name}: {error}")
            job.update(done=done, total=total, current=emote.name)

        try:
            contents, _ = tv.load_contents(self.assets)
            new, _ = tv.split_existing(self.from_items(items, contents), contents)
            converted = tv.convert_all(new, self.jobs, 16, True, progress)
            with self.write_lock:
                contents, newline = tv.load_contents(self.assets)
                placements, skipped = tv.plan(converted, contents)
                if placements:
                    tv.write(placements, contents, newline, self.assets)
            job["errors"] += [s.reason for s in skipped]
            if placements:
                errors, _ = tv.validate(self.assets, only={pl.pack["identifier"] for pl in placements})
                job["errors"] += errors
            added = [{"pack": pl.pack["identifier"], "pack_name": pl.pack["name"], "pack_new": pl.is_new,
                      "file": file_name, "size": len(result["webp"])}
                     for pl in placements for file_name, result, _ in pl.added]
            job.update(state="done", added=added)
        except Exception as e:  # noqa: BLE001 - the page must learn that the job ended
            traceback.print_exc()
            job["errors"].append(str(e) or type(e).__name__)
            job.update(state="done", added=[])


    # ----------------------------------------------------------------- remove

    def remove(self, identifier: str, files: list[str]) -> dict:
        with self.write_lock:
            self.removal = tv.remove(self.assets, identifier, set(files))
        tv.log(f"Șterse din {identifier}: {', '.join(files)} (copie în {self.removal.trash})")
        return {"undo": self.removal.trash.name, "pack": identifier, "name": self.removal.name,
                "count": len(files), "pack_removed": self.removal.pack is not None}

    def undo(self, trash_name: str) -> dict:
        with self.write_lock:
            if self.removal is None or self.removal.trash.name != trash_name:
                raise UserError("Ștergerea asta nu mai poate fi anulată de aici. Fișierele sunt în tools/.trash.")
            tv.restore(self.assets, self.removal)
            identifier, self.removal = self.removal.identifier, None
        tv.log(f"Ștergere anulată în {identifier}")
        return {"pack": identifier}


class Handler(BaseHTTPRequestHandler):
    app: App
    server: Server
    server_version = SERVER_NAME
    protocol_version = "HTTP/1.1"

    def log_message(self, *args) -> None:
        pass  # one line per image would hide the useful messages

    def local(self) -> bool:
        """Only this page may call the server, not other sites open in the same browser."""
        hosts = {f"{h}:{self.server.server_address[1]}" for h in ("127.0.0.1", "localhost")}
        origin = self.headers.get("Origin")
        return self.headers.get("Host") in hosts and (origin is None or origin.removeprefix("http://") in hosts)

    def send(self, data: bytes, content_type: str, status: int = 200, cache: str = "no-store") -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", cache)
        self.send_header("X-Content-Type-Options", "nosniff")
        self.end_headers()
        self.wfile.write(data)

    def send_json(self, value, status: int = 200) -> None:
        self.send(json.dumps(value, ensure_ascii=False).encode("utf-8"), "application/json; charset=utf-8", status)

    def handle_api(self, action) -> None:
        try:
            self.send_json(action())
        except (UserError, ValueError) as e:
            self.send_json({"error": str(e)}, 400)
        except ConnectionError:
            pass  # the page was closed or reloaded
        except Exception as e:  # noqa: BLE001
            traceback.print_exc()
            self.send_json({"error": f"{type(e).__name__}: {e}"}, 500)

    def quit(self) -> dict:
        """Asked by a newer copy of this program, which takes over the port."""
        if self.app.job["state"] == "running":
            raise UserError("O adăugare e în curs.")
        threading.Timer(0.2, self.server.shutdown).start()  # after the answer is sent
        return {}

    def do_GET(self) -> None:
        if not self.local():
            return self.send_json({"error": "forbidden"}, HTTPStatus.FORBIDDEN)
        path = urllib.parse.urlsplit(self.path).path
        if path == "/":
            return self.send(PAGE.read_bytes(), "text/html; charset=utf-8")
        if path == "/api/packs":
            return self.handle_api(self.app.packs)
        if path == "/api/job":
            return self.handle_api(lambda: self.app.job)
        parts = [urllib.parse.unquote(p) for p in path.split("/")]
        if len(parts) == 4 and parts[1] == "sticker":
            file = self.app.asset(parts[2], parts[3])
            if file:
                # The page adds ?v=<modification time>, so a changed file gets a new address.
                kind = "image/webp" if file.suffix == ".webp" else mimetypes.guess_type(file.name)[0] or "image/png"
                try:
                    return self.send(file.read_bytes(), kind, cache="private, max-age=86400")
                except ConnectionError:
                    return None
        return self.send_json({"error": "not found"}, HTTPStatus.NOT_FOUND)

    def do_POST(self) -> None:
        # Another site can't send JSON here without asking first (CORS), and that is never allowed.
        if not self.local() or self.headers.get_content_type() != "application/json":
            self.close_connection = True
            return self.send_json({"error": "forbidden"}, HTTPStatus.FORBIDDEN)
        length = int(self.headers.get("Content-Length") or 0)
        if length > MAX_BODY:
            self.close_connection = True
            return self.send_json({"error": "prea mult text"}, HTTPStatus.REQUEST_ENTITY_TOO_LARGE)
        raw = self.rfile.read(length)
        actions = {"/api/check": lambda b: self.app.check(b),
                   "/api/plan": lambda b: {"items": self.app.plan(b["items"])},
                   "/api/add": lambda b: self.app.add(b["items"]),
                   "/api/remove": lambda b: self.app.remove(b["pack"], b["files"]),
                   "/api/undo": lambda b: self.app.undo(b["undo"]),
                   "/api/quit": lambda b: self.quit()}
        action = actions.get(self.path)
        if not action:
            return self.send_json({"error": "not found"}, HTTPStatus.NOT_FOUND)
        return self.handle_api(lambda: action(json.loads(raw)))


class Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = False  # on Windows this would let two servers share one port


def running_page(port: int, assets: Path) -> dict | None:
    """What /api/packs says, if this page is already served on the port for the same assets folder."""
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/api/packs", timeout=3) as resp:
            state = json.load(resp)
            ours = (resp.headers.get("Server") or "").startswith(SERVER_NAME) and state["assets"] == str(assets)
            return state if ours else None
    except (OSError, ValueError, KeyError):
        return None


def replace_server(port: int) -> Server | None:
    """Asks the old server on the port to stop, and takes its place. None if it doesn't stop."""
    request = urllib.request.Request(f"http://127.0.0.1:{port}/api/quit", b"{}", {"Content-Type": "application/json"})
    try:
        urllib.request.urlopen(request, timeout=3).close()
    except OSError:  # it is adding stickers now, or it is too old to know the request
        return None
    for _ in range(50):
        try:
            return Server(("127.0.0.1", port), Handler)
        except OSError:
            time.sleep(0.1)
    return None


def main() -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description="Interfață web locală pentru pachetele de stickere")
    parser.add_argument("--assets", default=str(tv.DEFAULT_ASSETS), help="folderul assets al aplicației Android")
    parser.add_argument("--port", type=int, help=f"portul local (implicit {PORTS[0]} sau următorul liber)")
    parser.add_argument("--jobs", type=int, default=os.cpu_count() or 4, help="procese de conversie în paralel")
    parser.add_argument("--no-browser", action="store_true", help="nu deschide browserul")
    args = parser.parse_args()

    assets = Path(args.assets).resolve()
    if not (assets / "contents.json").is_file():
        tv.log(f"EROARE: nu găsesc contents.json în {assets}")
        return 2
    Handler.app = App(assets, args.jobs)

    server = None
    for port in [args.port] if args.port else PORTS:
        try:
            server = Server(("127.0.0.1", port), Handler)
            break
        except OSError:
            state = running_page(port, assets)
            if state and state.get("outdated", True):
                server = replace_server(port)
                if server:
                    tv.log("Am înlocuit interfața veche, care era încă pornită.")
                    break
                tv.log("EROARE: e încă pornită o versiune mai veche a interfeței. Închide cealaltă fereastră neagră "
                       "(după ce termină, dacă tocmai adaugă stickere), apoi pornește din nou start_ui.bat.")
                return 2
            if state:
                tv.log(f"Interfața e deja pornită: http://127.0.0.1:{port}")
                if not args.no_browser:
                    webbrowser.open(f"http://127.0.0.1:{port}")
                return 0
    if server is None:
        tv.log("EROARE: portul e ocupat. Alege altul cu --port.")
        return 2

    url = f"http://127.0.0.1:{server.server_address[1]}"
    tv.log(f"Pachete: {assets}\nInterfața: {url}\nO oprești cu Ctrl+C sau închizând fereastra asta.")
    if not args.no_browser:
        threading.Thread(target=lambda: (time.sleep(0.3), webbrowser.open(url)), daemon=True).start()
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
