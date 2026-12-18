#!/usr/bin/env python3
"""
7TV -> WhatsApp sticker packs for the Emote Stickers Android app.

Reads 7TV links (one per line, grouped under [Pack] headers), downloads the
emotes in parallel, converts them to WhatsApp sticker format, writes them to
Android/app/src/main/assets/<Static_|Animated_><Pack>/ and updates contents.json.

    python tools/7tv_pack.py add tools/emotes.txt
    python tools/7tv_pack.py add --pack Cats https://7tv.app/emotes/01F6MQ33FG000FFJ97ZB8MWV52
    python tools/7tv_pack.py validate
    python tools/7tv_pack.py optimize

Only dependency: Pillow (pip install -r tools/requirements.txt).
See tools/README.md for the links file format.
"""
from __future__ import annotations

import argparse
import concurrent.futures as cf
import io
import json
import math
import os
import re
import statistics
import struct
import sys
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path

from PIL import Image, ImageChops, ImageStat

# WhatsApp limits: https://github.com/WhatsApp/stickers/tree/main/Android
STICKER_PX = 512
STATIC_MAX_BYTES = 100 * 1024
ANIMATED_MAX_BYTES = 500 * 1024
TRAY_PX = 96
TRAY_MAX_BYTES = 50 * 1024
MIN_FRAME_MS = 8
MAX_ANIMATION_MS = 10_000
PACK_MIN, PACK_MAX = 3, 30
MAX_EMOJIS = 3
A11Y_MAX_STATIC, A11Y_MAX_ANIMATED = 125, 255
NAME_MAX = 128
MAX_PACKS_PER_APP = 10
# Same rule as StickerPackValidator.checkStringValidity in the app.
IDENTIFIER_RE = re.compile(r"[A-Za-z0-9_\-.,'\s]+", re.ASCII)

ROOT = Path(__file__).resolve().parent
DEFAULT_ASSETS = ROOT.parent / "Android" / "app" / "src" / "main" / "assets"
CACHE_DIR = ROOT / ".cache"
OUTPUT_DIR = ROOT / "output"
API = "https://7tv.io/v3"
USER_AGENT = "7tv-whatsapp-sticker-tool/1.0"

STATIC_PREFIX, ANIMATED_PREFIX = "Static_", "Animated_"
TRAY_FILE = "tray_image.png"
FALLBACK_EMOJI = "😀"

# 7TV ids: 26-char ULIDs (current) or 24-char hex ObjectIds (old emotes).
ID_PATTERN = r"(?:[0-9A-HJKMNP-TV-Z]{26}|[0-9a-f]{24})"
LINK_RE = re.compile(r"7tv\.(?:app|io)/(?:v3/)?(emotes?|emote-sets)/(" + ID_PATTERN + r")", re.I)

# Emoji guesses from the emote name. Keywords shorter than 3 chars, or starting
# with "=", must match a whole camelCase word; the rest match anywhere in the name.
EMOJI_RULES: list[tuple[str, tuple[str, ...]]] = [
    ("😂", ("lol", "lul", "laugh", "kek", "lmao", "haha", "xd", "xdd", "icant", "funny")),
    ("😢", ("cry", "sad", "tear", "bibble", "depress", "=pain")),
    ("❤", ("love", "heart", "kiss", "hug", "cute", "uwu", "=ily")),
    ("😡", ("angry", "mad", "rage", "reee", "=grr")),
    ("😮", ("=pog", "pogg", "wow", "omg", "woah", "whoa", "shock", "=what", "wut", "wtf", "surprise")),
    ("🤔", ("think", "hmm", "consider", "sus")),
    ("👋", ("hi", "hello", "wave", "=hey", "bye", "=cya")),
    ("😴", ("sleep", "bedge", "tired", "zzz", "yawn")),
    ("😎", ("cool", "ez", "chad", "sunglass")),
    ("👏", ("clap", "cheer", "gg", "yay", "congrat")),
    ("🤓", ("nerd",)),
    ("😨", ("scared", "fear", "panic", "monka", "ptsd", "sweat")),
    ("👍", ("ok", "okay", "=yes", "=yep", "nod", "agree", "thumb", "=good")),
    ("👎", ("no", "nope", "=nah", "disagree")),
    ("💃", ("danc", "jam", "vibe", "rave", "pls")),
    ("🎉", ("party", "celebrat")),
    ("🐱", ("cat", "kitty", "kitten", "meow", "floppa")),
    ("🐶", ("dog", "pupp", "=pup")),
    ("🐸", ("pepe", "peepo", "frog", "=feels")),
    ("🔥", ("fire", "burn", "flame", "=lit")),
    ("💀", ("dead", "=rip", "dies", "=died", "skull")),
    ("💰", ("money", "gamba", "gamble", "cash")),
    ("🍔", ("=eat", "eating", "hungry", "cook", "salami", "pizza", "burger", "=yum")),
    ("🤡", ("clown",)),
    ("🎵", ("music", "sing", "song")),
    ("🙏", ("pray", "please")),
    ("🤢", ("cringe", "gross", "vomit")),
    ("😈", ("evil", "devil")),
    ("👀", ("look", "stare", "peek", "sniff", "=eyes")),
]


def log(msg: str = "") -> None:
    print(msg, flush=True)


# --------------------------------------------------------------------------- input


@dataclass
class Request:
    """One line of the links file."""
    pack: str
    kind: str  # "emote" or "set"
    id: str
    emojis: list[str]
    name: str | None
    where: str


def parse_ref(token: str) -> tuple[str, str] | None:
    """Returns ("emote"|"set", id) for a 7TV link or bare id, else None."""
    token = token.strip().strip("<>")
    if re.fullmatch(ID_PATTERN, token):
        return "emote", token
    m = LINK_RE.search(token)
    if m:
        return ("set" if m.group(1).lower() == "emote-sets" else "emote"), m.group(2)
    return None


def pack_base(name: str) -> str:
    name = name.strip()
    for prefix in (STATIC_PREFIX, ANIMATED_PREFIX):
        if name.startswith(prefix):
            name = name[len(prefix):]
    return name


def parse_line(line: str, pack: str | None, where: str) -> Request:
    parts = line.split()
    ref = parse_ref(parts[0])
    if not ref:
        raise ValueError(f"{where}: nu recunosc link-ul/ID-ul 7TV: {parts[0]}")
    if not pack:
        raise ValueError(f"{where}: lipsește pachetul; pune [NumePachet] deasupra sau folosește --pack")
    name, emojis = None, []
    for extra in parts[1:]:
        if extra.startswith("name="):
            name = extra[5:]
        else:
            emojis.append(extra)
    if len(emojis) > MAX_EMOJIS:
        raise ValueError(f"{where}: maxim {MAX_EMOJIS} emoji pe sticker")
    return Request(pack, ref[0], ref[1], emojis, name, where)


def read_sources(sources: list[str], default_pack: str | None) -> list[Request]:
    requests: list[Request] = []
    for src in sources:
        path = Path(src)
        if path.is_file():
            pack = default_pack
            for no, raw in enumerate(path.read_text(encoding="utf-8-sig").splitlines(), 1):
                line = raw.split("#", 1)[0].strip() if not raw.lstrip().startswith("#") else ""
                if not line:
                    continue
                header = re.fullmatch(r"\[(.+)\]", line)
                if header:
                    pack = pack_base(header.group(1))
                    continue
                requests.append(parse_line(line, pack, f"{path.name}:{no}"))
        else:
            requests.append(parse_line(src, default_pack and pack_base(default_pack), src))
    for r in requests:
        if not IDENTIFIER_RE.fullmatch(r.pack) or ".." in r.pack:
            raise ValueError(f"{r.where}: numele pachetului '{r.pack}' poate conține doar a-z, A-Z, 0-9, _ - . , ' și spațiu")
    return requests


# --------------------------------------------------------------------------- 7TV


def http_get(url: str, retries: int = 4) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    for attempt in range(retries):
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                return resp.read()
        except urllib.error.HTTPError as e:
            if e.code == 404:
                raise LookupError(f"nu există pe 7TV ({url})") from None
            if e.code != 429 and e.code < 500 or attempt == retries - 1:
                raise
        except (urllib.error.URLError, TimeoutError):
            if attempt == retries - 1:
                raise
        time.sleep(2 ** attempt)
    raise RuntimeError("unreachable")


@dataclass
class Emote:
    id: str
    name: str
    host_url: str
    files: list[dict]
    pack: str
    emojis: list[str]
    custom_name: bool
    data: bytes = b""
    source_file: str = ""


def pick_file(files: list[dict]) -> dict:
    """Largest WebP (Pillow reads it natively), then GIF, then PNG. Never AVIF."""
    for ext in ("webp", "gif", "png"):
        for scale in ("4x", "3x", "2x", "1x"):
            for f in files:
                if f.get("name") == f"{scale}.{ext}":
                    return f
    raise LookupError("7TV nu oferă WebP/GIF/PNG pentru acest emote")


def resolve(req: Request) -> list[Emote]:
    if req.kind == "set":
        data = json.loads(http_get(f"{API}/emote-sets/{req.id}"))
        out = []
        for e in data.get("emotes") or []:
            host = (e.get("data") or {}).get("host")
            if not host or not host.get("files"):
                log(f"  sărit {e.get('name')}: emote șters sau indisponibil")
                continue
            out.append(Emote(e["id"], e["name"], host["url"], host["files"], req.pack, list(req.emojis), False))
        log(f"  set {data.get('name', req.id)}: {len(out)} emote-uri")
        return out
    data = json.loads(http_get(f"{API}/emotes/{req.id}"))
    host = data["host"]
    return [Emote(data["id"], req.name or data["name"], host["url"], host["files"], req.pack, list(req.emojis), bool(req.name))]


def download(emote: Emote) -> Emote:
    f = pick_file(emote.files)
    emote.source_file = f["name"]
    cached = CACHE_DIR / f"{emote.id}_{f['name']}"
    if cached.is_file() and cached.stat().st_size > 0:
        emote.data = cached.read_bytes()
        return emote
    base = emote.host_url if emote.host_url.startswith("http") else "https:" + emote.host_url
    emote.data = http_get(f"{base}/{f['name']}")
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    tmp = cached.with_suffix(cached.suffix + ".part")
    tmp.write_bytes(emote.data)
    tmp.replace(cached)
    return emote


# --------------------------------------------------------------------------- conversion
# Everything in this section runs inside worker processes.


def webp_frame_durations(data: bytes) -> list[int]:
    """Frame durations read straight from the ANMF chunks (Pillow does not always expose them)."""
    if data[:4] != b"RIFF" or data[8:12] != b"WEBP":
        return []
    out, i = [], 12
    while i + 8 <= len(data):
        tag = data[i:i + 4]
        size = struct.unpack_from("<I", data, i + 4)[0]
        if tag == b"ANMF" and size >= 16:
            out.append(int.from_bytes(data[i + 20:i + 23], "little"))
        i += 8 + size + (size & 1)
    return out


def decode(data: bytes) -> tuple[list[Image.Image], list[int]]:
    im = Image.open(io.BytesIO(data))
    fmt = im.format
    frames, durations = [], []
    for i in range(getattr(im, "n_frames", 1)):
        im.seek(i)
        im.load()
        frames.append(im.convert("RGBA"))
        durations.append(im.info.get("duration"))
    if fmt == "WEBP" and len(frames) > 1 and not all(durations):
        raw = webp_frame_durations(data)
        if len(raw) == len(frames):
            durations = raw
    fixed = []
    for d in durations:
        d = int(d or 0)
        if fmt == "GIF" and d <= 10:
            d = 100  # browsers play 0-10 ms GIF frames at 100 ms
        fixed.append(max(d if d > 0 else 100, MIN_FRAME_MS))
    return frames, fixed


def trim_duration(frames, durations):
    total, keep = 0, 0
    for d in durations:
        if total + d > MAX_ANIMATION_MS:
            break
        total += d
        keep += 1
    keep = max(keep, 1)
    return frames[:keep], durations[:keep]


def fit(frames: list[Image.Image], margin: int, crop: bool) -> list[Image.Image]:
    """Crop the shared transparent border, scale to fit inside the margin, center on 512x512."""
    box = None
    if crop:
        for f in frames:
            b = f.getchannel("A").getbbox()
            if b:
                box = b if box is None else (min(box[0], b[0]), min(box[1], b[1]), max(box[2], b[2]), max(box[3], b[3]))
    inner = STICKER_PX - 2 * margin
    out = []
    for f in frames:
        if box:
            f = f.crop(box)
        scale = min(inner / f.width, inner / f.height)
        size = (max(1, round(f.width * scale)), max(1, round(f.height * scale)))
        f = f.resize(size, Image.Resampling.LANCZOS)
        canvas = Image.new("RGBA", (STICKER_PX, STICKER_PX), (0, 0, 0, 0))
        canvas.paste(f, ((STICKER_PX - size[0]) // 2, (STICKER_PX - size[1]) // 2))
        out.append(canvas)
    return out


# WhatsApp allows 100 KB per static and 500 KB per animated sticker, but stickers are shown
# small and look the same well below that, while every byte ends up in the app download.
# So quality starts at "looks the same" instead of "the most that fits".
STATIC_QUALITIES = (75, 65, 50, 35, 20)


def save_static(img: Image.Image, quality: int, method: int = 4) -> bytes:
    buf = io.BytesIO()
    img.save(buf, "WEBP", quality=quality, method=method,
             alpha_quality=min(100, max(50, quality + 15)))
    return buf.getvalue()


def encode_static(img: Image.Image) -> tuple[bytes, int]:
    # method=4 gives the same size as method=6 here, about 40x faster.
    for q in STATIC_QUALITIES:
        data = save_static(img, q)
        if len(data) <= STATIC_MAX_BYTES:
            return data, q
    raise ValueError("nu încape în 100 KB nici la calitate 20")


# Quality search uses a faster encoder setting; the final file uses a slower one,
# which is a few percent smaller, so whatever fit during the search still fits.
SEARCH_METHOD, FINAL_METHOD = 2, 4
QUALITY_MIN, QUALITY_FLOOR, QUALITY_MAX = 35, 5, 50
MAX_STEP = 8
# Animations faster than ~33 fps keep every second frame; they still play at 16 fps or more.
FAST_FRAME_MS = 30


def is_fast(durations: list[int]) -> bool:
    return len(durations) >= 4 and statistics.median(durations) <= FAST_FRAME_MS


def save_animation(frames, durations, quality: int, method: int = FINAL_METHOD) -> bytes:
    buf = io.BytesIO()
    frames[0].save(buf, "WEBP", save_all=True, append_images=frames[1:], duration=durations, loop=0,
                   quality=quality,
                   # Transparency is lossless by default and is often most of the file.
                   alpha_quality=min(100, max(50, quality + 15)),
                   method=method,
                   kmin=0, kmax=0,  # no extra key frames: ~35% faster and slightly smaller
                   background=(0, 0, 0, 0))
    return buf.getvalue()


def fits(frames, durations, quality: int) -> bool:
    return len(save_animation(frames, durations, quality, SEARCH_METHOD)) <= ANIMATED_MAX_BYTES


def search_quality(frames, durations, lo: int, hi: int) -> int:
    """Highest quality in [lo, hi] that fits 500 KB; lo is already known to fit."""
    if fits(frames, durations, hi):
        return hi
    ok, too_big = lo, hi
    while too_big - ok > 6:
        mid = (ok + too_big) // 2
        if fits(frames, durations, mid):
            ok = mid
        else:
            too_big = mid
    return ok


def decimate(frames, durations, step: int):
    """Keeps every step-th frame; dropped frames' time goes to the kept one, so speed is unchanged."""
    if step == 1:
        return frames, durations
    return frames[::step], [sum(durations[i:i + step]) for i in range(0, len(durations), step)]


def encode_animated(frames, durations) -> tuple[bytes, int, int, int]:
    """Returns (webp, quality, step, frame count). Prefers dropping frames over very low quality."""
    step = 2 if is_fast(durations) else 1
    while step <= MAX_STEP:
        f, d = decimate(frames, durations, step)
        if len(f) < 2:
            break
        lo = QUALITY_MIN
        size = len(save_animation(f, d, lo, SEARCH_METHOD))
        if size > ANIMATED_MAX_BYTES and step == MAX_STEP:
            lo = QUALITY_FLOOR
            size = len(save_animation(f, d, lo, SEARCH_METHOD))
        if size > ANIMATED_MAX_BYTES:
            # File size grows roughly with the frame count: jump straight to the step that should fit.
            step = max(step + 1, min(MAX_STEP, math.ceil(step * size / ANIMATED_MAX_BYTES)))
            continue
        q = search_quality(f, d, lo, QUALITY_MAX)
        data = save_animation(f, d, q, FINAL_METHOD)
        while len(data) > ANIMATED_MAX_BYTES and q > lo:
            q = max(lo, q - 6)
            data = save_animation(f, d, q, FINAL_METHOD)
        if len(data) <= ANIMATED_MAX_BYTES:
            return data, q, step, len(f)
        step += 1
    raise ValueError(f"nu încape în 500 KB nici cu 1 din {MAX_STEP} cadre")


def make_tray(img: Image.Image) -> bytes:
    tray = img.resize((TRAY_PX, TRAY_PX), Image.Resampling.LANCZOS)
    buf = io.BytesIO()
    tray.save(buf, "PNG", optimize=True)
    if buf.tell() > TRAY_MAX_BYTES:
        buf = io.BytesIO()
        tray.quantize(colors=128, method=Image.Quantize.FASTOCTREE).save(buf, "PNG", optimize=True)
    return buf.getvalue()


def convert_job(data: bytes, margin: int, crop: bool) -> dict:
    t0 = time.perf_counter()
    frames, durations = decode(data)
    animated = len(frames) > 1
    if animated:
        frames, durations = trim_duration(frames, durations)
        animated = len(frames) > 1
    frames = fit(frames, margin, crop)
    if animated:
        webp, quality, step, count = encode_animated(frames, durations)
        info = f"animat  {count:>3} cadre  {sum(durations) / 1000:.1f}s  q={quality}" + (f"  (1 din {step} cadre)" if step > 1 else "")
    else:
        webp, quality = encode_static(frames[0])
        info = f"static  q={quality}"
    return {"webp": webp, "tray": make_tray(frames[0]), "animated": animated, "info": info,
            "seconds": time.perf_counter() - t0}


# Re-encoding a sticker that is already lossy adds a little more loss, so every candidate is
# compared with the current file and the smallest one that still looks the same wins.
OPTIMIZE_STATIC_QUALITIES = (50, 60, 70, 80)
# The high ones matter for fast animations: with half the frames they still come out smaller.
OPTIMIZE_ANIMATED_QUALITIES = (40, 50, 60, 75, 90)
OPTIMIZE_MIN_PSNR = 39.0   # dB, worst checked frame; above ~40 dB the difference is not visible
OPTIMIZE_MIN_GAIN = 0.10   # keep the current file unless the new one is at least 10% smaller
OPTIMIZE_CHECK_FRAMES = 8


def psnr(a: Image.Image, b: Image.Image) -> float:
    """PSNR of two RGBA frames as they look on a grey background, so transparency counts too.
    Only pixels visible in either frame count: the empty margin would otherwise hide the loss."""
    a, b = a.convert("RGBA"), b.convert("RGBA")
    mask = ImageChops.lighter(a.getchannel("A"), b.getchannel("A")).point(lambda v: 255 if v else 0)
    if not mask.getbbox():
        return 99.0
    bg = Image.new("RGBA", a.size, (128, 128, 128, 255))
    a = Image.alpha_composite(bg, a).convert("RGB")
    b = Image.alpha_composite(bg, b).convert("RGB")
    mse = sum(r * r for r in ImageStat.Stat(ImageChops.difference(a, b), mask).rms) / 3
    return 99.0 if mse == 0 else 10 * math.log10(255 * 255 / mse)


def frame_at(starts: list[int], t: int) -> int:
    """Index of the frame showing at time t, given each frame's start time."""
    i = 0
    while i + 1 < len(starts) and starts[i + 1] <= t:
        i += 1
    return i


def worst_psnr(ref, ref_durations, data: bytes) -> float:
    """Lowest PSNR over a few frames spread across the animation, matched by time.
    The encoder may merge identical frames, so frames are matched by timestamp, not index."""
    new, new_durations = decode(data)
    ref_starts = [sum(ref_durations[:i]) for i in range(len(ref))]
    new_starts = [sum(new_durations[:i]) for i in range(len(new))]
    n = min(OPTIMIZE_CHECK_FRAMES, len(ref))
    picks = sorted({round(k * (len(ref) - 1) / max(1, n - 1)) for k in range(n)})
    return min(psnr(ref[i], new[frame_at(new_starts, ref_starts[i])]) for i in picks)


def optimize_job(data: bytes, animated: bool) -> dict:
    """Re-encodes one bundled sticker. "webp" is None when the current file should stay."""
    t0 = time.perf_counter()
    frames, durations = decode(data)
    step = 2 if animated and is_fast(durations) else 1
    frames, durations = decimate(frames, durations, step)
    result = {"webp": None, "old": len(data), "new": len(data), "quality": None, "step": step,
              "psnr": None, "seconds": 0.0}
    limit = len(data) * (1 - OPTIMIZE_MIN_GAIN)
    for q in OPTIMIZE_ANIMATED_QUALITIES if animated else OPTIMIZE_STATIC_QUALITIES:
        new = save_animation(frames, durations, q) if animated else save_static(frames[0], q, method=6)
        if len(new) > limit:
            break  # higher quality only gets bigger
        score = worst_psnr(frames, durations, new)
        if score >= OPTIMIZE_MIN_PSNR:
            if not animated or len(webp_frame_durations(new)) >= 2:
                result.update(webp=new, new=len(new), quality=q, psnr=score)
            break
    result["seconds"] = time.perf_counter() - t0
    return result


# --------------------------------------------------------------------------- packs


def guess_emojis(name: str) -> list[str]:
    lower = name.lower()
    words = {w.lower() for w in re.findall(r"[A-Z]+(?![a-z])|[A-Z]?[a-z]+|\d+", name)}
    found = []
    for emoji, keywords in EMOJI_RULES:
        for kw in keywords:
            exact = kw.startswith("=") or len(kw) < 3
            kw = kw.lstrip("=")
            if (kw in words) if exact else (kw in lower):
                found.append(emoji)
                break
        if len(found) == MAX_EMOJIS:
            break
    return found or [FALLBACK_EMOJI]


def file_stem(name: str, fallback: str) -> str:
    return re.sub(r"[^A-Za-z0-9_-]+", "_", name).strip("_") or fallback


def load_contents(assets: Path) -> tuple[dict, str]:
    raw = (assets / "contents.json").read_bytes()
    newline = "\r\n" if b"\r\n" in raw else "\n"
    return json.loads(raw.decode("utf-8-sig")), newline


def save_contents(assets: Path, contents: dict, newline: str) -> None:
    text = json.dumps(contents, indent=2, ensure_ascii=False) + "\n"
    path = assets / "contents.json"
    tmp = path.with_suffix(".json.tmp")
    tmp.write_bytes(text.replace("\n", newline).encode("utf-8"))
    tmp.replace(path)


def bump_version(version: str) -> str:
    return str(int(version) + 1) if str(version).isdigit() else f"{version}.1"


# Display names that a plain "underscores to spaces" rule would get wrong.
NAME_OVERRIDES = {
    "7tv": "7TV",
    "FFZ_Emotes_Christmas": "FFZ Christmas",
    "LeagueOfLegends": "League of Legends",
    "LoL": "League of Legends",
    "Ishowspeed": "IShowSpeed",
    "Xqc": "xQc",
    "Xdd": "xdd",
    "Nymn": "NymN",
    "Kpop": "K-pop",
    "Yellowguy": "Yellow Guy",
}


def friendly_name(identifier: str) -> str:
    """Static_Cats_2 -> "Cats 2", Animated_LoL -> "Animated League of Legends".
    Only the shown name changes; the identifier stays, so packs already in WhatsApp are kept."""
    if identifier == ANIMATED_PREFIX.rstrip("_"):  # the old mixed pack called just "Animated"
        return "Animated Mix"
    animated = identifier.startswith(ANIMATED_PREFIX)
    base = identifier
    for prefix in (STATIC_PREFIX, ANIMATED_PREFIX):
        if base.startswith(prefix):
            base = base[len(prefix):]
            break
    match = re.fullmatch(r"(.+?)_(\d+)", base)
    base, number = (match.group(1), match.group(2)) if match else (base, None)
    name = NAME_OVERRIDES.get(base, base.replace("_", " "))
    if number:
        name += f" {number}"
    return f"Animated {name}" if animated else name


def new_pack(template: dict | None, identifier: str, animated: bool) -> dict:
    pack = {k: v for k, v in (template or {}).items() if k != "stickers"}
    pack.update(identifier=identifier, name=friendly_name(identifier), tray_image_file=TRAY_FILE,
                image_data_version="1", animated_sticker_pack=animated, stickers=[])
    pack.setdefault("publisher", "Emote Stickers")
    return pack


@dataclass
class Placement:
    pack: dict
    is_new: bool
    added: list[tuple[str, dict, Emote]] = field(default_factory=list)  # (file name, result, emote)


def plan(converted: list[tuple[Emote, dict]], contents: dict) -> tuple[list[Placement], list[str]]:
    """Assigns every converted emote to a pack: <prefix><base>, then <prefix><base>_2, _3, ..."""
    packs = {p["identifier"]: p for p in contents["sticker_packs"]}
    template = contents["sticker_packs"][0] if contents["sticker_packs"] else None
    placements: dict[str, Placement] = {}
    notes: list[str] = []

    for emote, result in converted:
        prefix = ANIMATED_PREFIX if result["animated"] else STATIC_PREFIX
        family = [f"{prefix}{emote.pack}"] + [f"{prefix}{emote.pack}_{i}" for i in range(2, 100)]
        stem = file_stem(emote.name, emote.id)

        def names_in(identifier: str) -> set[str]:
            existing = packs[identifier]["stickers"] if identifier in packs else []
            pending = placements[identifier].added if identifier in placements else []
            return {s["image_file"].lower() for s in existing} | {f.lower() for f, _, _ in pending}

        taken = set().union(*(names_in(i) for i in family if i in packs or i in placements))
        if f"{stem}.webp".lower() in taken and not emote.custom_name:
            notes.append(f"sărit {emote.name}: există deja un {stem}.webp în {prefix}{emote.pack}* (folosește name=AltNume ca să-l adaugi totuși)")
            continue
        n = 2
        while f"{stem}.webp".lower() in taken:
            stem, n = f"{file_stem(emote.name, emote.id)}_{n}", n + 1

        for identifier in family:
            count = len(packs[identifier]["stickers"]) if identifier in packs else 0
            if identifier in placements:
                count += len(placements[identifier].added)
            if count < PACK_MAX:
                break
        if identifier not in placements:
            existing = packs.get(identifier)
            placements[identifier] = Placement(existing or new_pack(template, identifier, result["animated"]), existing is None)
        placements[identifier].added.append((f"{stem}.webp", result, emote))

    final = []
    for identifier, pl in placements.items():
        if pl.is_new and len(pl.added) < PACK_MIN:
            names = ", ".join(e.name for _, _, e in pl.added)
            notes.append(f"NU am creat {identifier}: doar {len(pl.added)} sticker(e) ({names}); WhatsApp cere minim {PACK_MIN}")
            continue
        final.append(pl)
    return final, notes


def write(placements: list[Placement], contents: dict, newline: str, assets: Path) -> None:
    for pl in placements:
        folder = assets / pl.pack["identifier"]
        folder.mkdir(parents=True, exist_ok=True)
        for file_name, result, emote in pl.added:
            (folder / file_name).write_bytes(result["webp"])
            limit = A11Y_MAX_ANIMATED if result["animated"] else A11Y_MAX_STATIC
            pl.pack["stickers"].append({
                "image_file": file_name,
                "emojis": emote.emojis or guess_emojis(emote.name),
                "accessibility_text": emote.name[:limit],
            })
        if pl.is_new:
            (folder / TRAY_FILE).write_bytes(pl.added[0][1]["tray"])
            contents["sticker_packs"].append(pl.pack)
        else:
            pl.pack["image_data_version"] = bump_version(pl.pack.get("image_data_version", "1"))
    contents["sticker_packs"].sort(key=lambda p: p["identifier"].lower())
    save_contents(assets, contents, newline)


def write_preview(placements: list[Placement]) -> Path:
    for pl in placements:
        folder = OUTPUT_DIR / pl.pack["identifier"]
        folder.mkdir(parents=True, exist_ok=True)
        for file_name, result, _ in pl.added:
            (folder / file_name).write_bytes(result["webp"])
        if pl.is_new:
            (folder / TRAY_FILE).write_bytes(pl.added[0][1]["tray"])
    return OUTPUT_DIR


# --------------------------------------------------------------------------- validation


def validate(assets: Path, only: set[str] | None = None) -> tuple[list[str], list[str]]:
    contents, _ = load_contents(assets)
    errors, warnings = [], []
    packs = contents.get("sticker_packs") or []
    if len(packs) > MAX_PACKS_PER_APP:
        warnings.append(f"{len(packs)} pachete; README-ul WhatsApp recomandă maxim {MAX_PACKS_PER_APP} pe aplicație")
    seen = set()
    for p in packs:
        pid = p.get("identifier", "")
        if pid in seen:
            errors.append(f"{pid}: identifier duplicat")
        seen.add(pid)
        if only is not None and pid not in only:
            continue
        err = lambda m: errors.append(f"{pid}: {m}")
        if not pid or len(pid) > NAME_MAX or not IDENTIFIER_RE.fullmatch(pid) or ".." in pid:
            err("identifier invalid")
        for key in ("name", "publisher", "image_data_version", "tray_image_file"):
            if not p.get(key):
                err(f"{key} lipsește")
        for key in ("name", "publisher"):
            if len(p.get(key) or "") > NAME_MAX:
                err(f"{key} are peste {NAME_MAX} caractere")
        folder = assets / pid
        animated = bool(p.get("animated_sticker_pack"))
        tray = folder / (p.get("tray_image_file") or TRAY_FILE)
        if not tray.is_file():
            err(f"lipsește {tray.name}")
        else:
            if tray.stat().st_size > TRAY_MAX_BYTES:
                err(f"{tray.name} are peste 50 KB")
            with Image.open(tray) as im:
                if not (24 <= im.width <= 512 and 24 <= im.height <= 512):
                    err(f"{tray.name} are {im.width}x{im.height}")
                elif im.size != (TRAY_PX, TRAY_PX):
                    warnings.append(f"{pid}: {tray.name} are {im.width}x{im.height}, recomandat {TRAY_PX}x{TRAY_PX}")
        stickers = p.get("stickers") or []
        if not PACK_MIN <= len(stickers) <= PACK_MAX:
            err(f"{len(stickers)} stickere (trebuie {PACK_MIN}-{PACK_MAX})")
        listed = set()
        for s in stickers:
            name = s.get("image_file", "")
            listed.add(name.lower())
            if not 1 <= len(s.get("emojis") or []) <= MAX_EMOJIS:
                err(f"{name}: trebuie 1-{MAX_EMOJIS} emoji")
            limit = A11Y_MAX_ANIMATED if animated else A11Y_MAX_STATIC
            if len(s.get("accessibility_text") or "") > limit:
                err(f"{name}: accessibility_text peste {limit} caractere")
            path = folder / name
            if not path.is_file():
                err(f"{name}: fișierul lipsește")
                continue
            data = path.read_bytes()
            try:
                with Image.open(io.BytesIO(data)) as im:
                    size, fmt, n_frames = im.size, im.format, getattr(im, "n_frames", 1)
            except Exception as e:  # noqa: BLE001 - report any decode failure
                err(f"{name}: nu se poate citi ({e})")
                continue
            if fmt != "WEBP":
                err(f"{name}: nu e WebP ({fmt})")
            if size != (STICKER_PX, STICKER_PX):
                err(f"{name}: {size[0]}x{size[1]}, trebuie 512x512")
            limit_bytes = ANIMATED_MAX_BYTES if animated else STATIC_MAX_BYTES
            if len(data) > limit_bytes:
                err(f"{name}: {len(data) // 1024} KB, maxim {limit_bytes // 1024} KB")
            if animated:
                durations = webp_frame_durations(data)
                if n_frames <= 1:
                    err(f"{name}: nu e animat, dar pachetul e animat")
                elif durations and min(durations) < MIN_FRAME_MS:
                    err(f"{name}: cadru de {min(durations)} ms (minim {MIN_FRAME_MS})")
                elif sum(durations) > MAX_ANIMATION_MS:
                    err(f"{name}: animația durează {sum(durations)} ms (maxim {MAX_ANIMATION_MS})")
            elif n_frames > 1:
                err(f"{name}: e animat, dar pachetul e static")
        if folder.is_dir():
            extra = [f.name for f in folder.glob("*.webp") if f.name.lower() not in listed]
            if extra:
                warnings.append(f"{pid}: {len(extra)} fișiere .webp nelistate în contents.json ({', '.join(extra[:3])}...)")
    return errors, warnings


# --------------------------------------------------------------------------- commands


def cmd_add(args) -> int:
    t0 = time.perf_counter()
    assets = Path(args.assets)
    requests = read_sources(args.sources, args.pack)
    log(f"{len(requests)} link-uri citite. Caut emote-urile pe 7TV...")

    emotes: list[Emote] = []
    with cf.ThreadPoolExecutor(8) as pool:
        for req, fut in [(r, pool.submit(resolve, r)) for r in requests]:
            try:
                emotes.extend(fut.result())
            except Exception as e:  # noqa: BLE001 - keep going with the other links
                log(f"  EROARE {req.where}: {e}")

    # Skip emotes already in the pack before spending time on them (re-running the same file is cheap).
    contents, _ = load_contents(assets)
    existing: dict[str, set[str]] = {}
    for p in contents["sticker_packs"]:
        base = re.sub(r"_\d+$", "", pack_base(p["identifier"]))
        existing.setdefault(base, set()).update(s["image_file"].lower() for s in p["stickers"])
    unique, seen, already = [], set(), []
    for e in emotes:
        if e.id in seen:
            continue
        seen.add(e.id)
        if not e.custom_name and f"{file_stem(e.name, e.id)}.webp".lower() in existing.get(e.pack, set()):
            already.append(e.name)
            continue
        unique.append(e)
    if already:
        log(f"  sărite {len(already)} deja existente: {', '.join(already[:10])}{' ...' if len(already) > 10 else ''}")
    if not unique:
        log("Nimic nou de adăugat.")
        return 0
    log(f"Descarc {len(unique)} emote-uri...")
    downloaded = []
    with cf.ThreadPoolExecutor(8) as pool:
        for e, fut in [(e, pool.submit(download, e)) for e in unique]:
            try:
                downloaded.append(fut.result())
            except Exception as ex:  # noqa: BLE001
                log(f"  EROARE {e.name}: {ex}")

    jobs = max(1, min(args.jobs, len(downloaded)))
    log(f"Convertesc pe {jobs} procese...")
    converted: list[tuple[Emote, dict]] = []
    with cf.ProcessPoolExecutor(jobs) as pool:
        # Biggest first, so the slow animations don't end up alone at the end.
        by_size = sorted(downloaded, key=lambda e: len(e.data), reverse=True)
        futures = {pool.submit(convert_job, e.data, args.margin, not args.no_crop): e for e in by_size}
        for i, fut in enumerate(cf.as_completed(futures), 1):
            e = futures[fut]
            try:
                result = fut.result()
            except Exception as ex:  # noqa: BLE001
                log(f"  [{i}/{len(futures)}] EROARE {e.name}: {ex}")
                continue
            converted.append((e, result))
            log(f"  [{i}/{len(futures)}] {e.name:<24} {result['info']:<44} {len(result['webp']) // 1024:>4} KB  {result['seconds']:.1f}s")
    order = {e.id: i for i, e in enumerate(unique)}
    converted.sort(key=lambda item: order[item[0].id])

    contents, newline = load_contents(assets)
    placements, notes = plan(converted, contents)
    for note in notes:
        log(f"  ! {note}")
    if not placements:
        log("Nimic de scris.")
        return 1

    log("")
    for pl in placements:
        state = "pachet NOU" if pl.is_new else f"existent, {len(pl.pack['stickers'])} -> {len(pl.pack['stickers']) + len(pl.added)}"
        log(f"{pl.pack['identifier']} ({state}): +{len(pl.added)}")
        for file_name, _, emote in pl.added:
            log(f"    {file_name:<30} {' '.join(emote.emojis or guess_emojis(emote.name))}")

    if args.dry_run:
        out = write_preview(placements)
        log(f"\n--dry-run: nu am modificat assets. Previzualizare în {out}")
    else:
        write(placements, contents, newline, assets)
        touched = {pl.pack["identifier"] for pl in placements}
        errors, warnings = validate(assets, only=touched)
        for w in warnings:
            log(f"  avertisment: {w}")
        for err in errors:
            log(f"  EROARE validare: {err}")
        log(f"\nScris în {assets}. Validare: {len(errors)} erori.")
        log("Nu uita: crește versionCode/versionName în Android/app/build.gradle înainte de un release nou.")
    log(f"Gata în {time.perf_counter() - t0:.1f}s.")
    return 0


def cmd_validate(args) -> int:
    errors, warnings = validate(Path(args.assets))
    for w in warnings:
        log(f"avertisment: {w}")
    for e in errors:
        log(f"EROARE: {e}")
    contents, _ = load_contents(Path(args.assets))
    total = sum(len(p.get("stickers") or []) for p in contents["sticker_packs"])
    log(f"{len(contents['sticker_packs'])} pachete, {total} stickere: {len(errors)} erori, {len(warnings)} avertismente.")
    return 1 if errors else 0


def cmd_optimize(args) -> int:
    t0 = time.perf_counter()
    assets = Path(args.assets)
    contents, _ = load_contents(assets)
    known = {p["identifier"] for p in contents["sticker_packs"]}
    unknown = [p for p in args.packs if p not in known]
    if unknown:
        raise ValueError(f"pachete inexistente: {', '.join(unknown)}")
    todo = []
    for p in contents["sticker_packs"]:
        if args.packs and p["identifier"] not in args.packs:
            continue
        animated = bool(p.get("animated_sticker_pack"))
        todo += [(p["identifier"], assets / p["identifier"] / s["image_file"], animated) for s in p["stickers"]]
    # Biggest first, so the slow animations don't end up alone at the end.
    todo.sort(key=lambda item: item[1].stat().st_size, reverse=True)

    jobs = max(1, min(args.jobs, len(todo)))
    log(f"Recomprim {len(todo)} stickere pe {jobs} procese...")
    totals = {False: [0, 0, 0], True: [0, 0, 0]}  # animated -> [before, after, changed]
    with cf.ProcessPoolExecutor(jobs) as pool:
        futures = {pool.submit(optimize_job, path.read_bytes(), animated): (pid, path, animated)
                   for pid, path, animated in todo}
        for i, fut in enumerate(cf.as_completed(futures), 1):
            pid, path, animated = futures[fut]
            name = f"{pid}/{path.name}"
            try:
                r = fut.result()
            except Exception as ex:  # noqa: BLE001 - keep the file, go on with the others
                log(f"  [{i}/{len(futures)}] EROARE {name}: {ex}")
                r = {"webp": None, "old": path.stat().st_size, "new": path.stat().st_size}
            t = totals[animated]
            t[0] += r["old"]
            t[1] += r["new"]
            if r["webp"] is None:
                log(f"  [{i}/{len(futures)}] {name:<44} {r['old'] // 1024:>4} KB  păstrat")
                continue
            t[2] += 1
            if not args.dry_run:
                path.write_bytes(r["webp"])
            frames = "  (1 din 2 cadre)" if r["step"] > 1 else ""
            log(f"  [{i}/{len(futures)}] {name:<44} {r['old'] // 1024:>4} -> {r['new'] // 1024:>4} KB"
                f"  q={r['quality']}  {r['psnr']:.1f} dB{frames}  {r['seconds']:.1f}s")

    log("")
    for animated, label in ((False, "statice"), (True, "animate")):
        before, after, changed = totals[animated]
        if before:
            log(f"{label:<8} {before / 1e6:6.2f} MB -> {after / 1e6:6.2f} MB "
                f"({100 * (1 - after / before):.0f}% mai mic, {changed} fișiere recomprimate)")
    before = sum(t[0] for t in totals.values())
    after = sum(t[1] for t in totals.values())
    log(f"total    {before / 1e6:6.2f} MB -> {after / 1e6:6.2f} MB")
    if args.dry_run:
        log("--dry-run: nu am modificat nimic.")
    else:
        errors, _ = validate(assets, only=set(args.packs) or None)
        for err in errors:
            log(f"  EROARE validare: {err}")
        log(f"Validare: {len(errors)} erori.")
    log(f"Gata în {time.perf_counter() - t0:.1f}s.")
    return 0


def main() -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description="7TV -> pachete de stickere WhatsApp")
    parser.add_argument("--assets", default=str(DEFAULT_ASSETS), help="folderul assets al aplicației Android")
    sub = parser.add_subparsers(dest="command", required=True)

    add = sub.add_parser("add", help="descarcă, convertește și adaugă emote-uri în pachete")
    add.add_argument("sources", nargs="+", help="fișier .txt cu link-uri și/sau link-uri/ID-uri 7TV")
    add.add_argument("--pack", help="pachetul pentru link-urile fără [Pachet] (ex. Cats)")
    add.add_argument("--dry-run", action="store_true", help="doar previzualizare în tools/output, fără să modifici assets")
    add.add_argument("--jobs", type=int, default=os.cpu_count() or 4, help="procese de conversie în paralel")
    add.add_argument("--margin", type=int, default=16, help="margine transparentă în pixeli (implicit 16)")
    add.add_argument("--no-crop", action="store_true", help="nu tăia marginile transparente ale emote-ului")
    add.set_defaults(func=cmd_add)

    val = sub.add_parser("validate", help="verifică toate pachetele după regulile WhatsApp")
    val.set_defaults(func=cmd_validate)

    opt = sub.add_parser("optimize", help="recomprimă stickerele existente, ca aplicația să fie mai mică")
    opt.add_argument("packs", nargs="*", help="doar aceste pachete (implicit toate)")
    opt.add_argument("--dry-run", action="store_true", help="doar arată cât s-ar câștiga, fără să modifici assets")
    opt.add_argument("--jobs", type=int, default=os.cpu_count() or 4, help="procese în paralel")
    opt.set_defaults(func=cmd_optimize)

    args = parser.parse_args()
    try:
        return args.func(args)
    except (ValueError, FileNotFoundError) as e:
        log(f"EROARE: {e}")
        return 2


if __name__ == "__main__":
    sys.exit(main())
