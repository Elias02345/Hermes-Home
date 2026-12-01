"""Speech models on CPU or GPU, and the WebSocket sessions of the displays.

Stateless by design: no audio, text or fingerprint is stored. Who a voice belongs to is decided on the display.

Placement: a child process first tries the GPU models (a missing kernel or too little memory may kill a process,
but never this server). What is faster then runs there; everything else stays on the CPU.
"""

from __future__ import annotations

import asyncio
import hashlib
import json
import logging
import os
import subprocess
import sys
import threading
import time
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from aiohttp import WSMsgType, web

RATE = 16000
MAX_CLIP = RATE * 2 * 40          # 40 s of 16 bit audio
MAX_TEXT = 1000
MAX_OPEN = 6                      # running requests per display
AUDIO, VOICE = 1, 2
LANGUAGES = ("de", "en", "fr", "es", "it", "pt", "nl", "pl", "cs", "da", "sv", "fi", "hu", "ro", "bg", "el", "hr", "sk", "sl", "et", "lt", "lv", "uk", "ru")
PROBE_TEXT = {"de": "Schön, dass du da bist. Ich bin gleich bereit.", "en": "Nice to have you here. I will be ready in a moment."}
log = logging.getLogger("voice")


# ---- model files ----

def catalog(name: str = "models.json") -> list[dict]:
    return json.loads(Path(__file__).with_name(name).read_text())


def fetch(data: Path, items: list[dict], progress) -> Path:
    """Downloads missing model files, resumes partial ones and checks SHA-256."""
    root = data / "models"
    total, done = sum(i["size"] for i in items) or 1, 0
    for item in items:
        target = root / item["path"]
        if not (target.exists() and target.stat().st_size == item["size"]):
            target.parent.mkdir(parents=True, exist_ok=True)
            part = target.with_name(target.name + ".part")
            for attempt in range(5):
                try:
                    have = part.stat().st_size if part.exists() else 0
                    if have < item["size"]:
                        log.info("loading %s (%d MB)", item["path"], item["size"] // 1_000_000)
                        req = urllib.request.Request(item["url"], headers={"Range": f"bytes={have}-"} if have else {})
                        with urllib.request.urlopen(req, timeout=60) as r, part.open("ab" if r.status == 206 else "wb") as out:
                            have = have if r.status == 206 else 0
                            while chunk := r.read(1 << 18):
                                out.write(chunk)
                                have += len(chunk)
                                progress((done + have) / total)
                    with part.open("rb") as h:
                        digest = hashlib.file_digest(h, "sha256").hexdigest()
                    if digest != item["sha256"]:
                        part.unlink()
                        raise OSError(f"checksum mismatch: {item['path']}")
                    part.rename(target)
                    break
                except OSError as e:
                    if attempt == 4:
                        raise
                    log.warning("%s, retrying", e)
                    time.sleep(3 * (attempt + 1))
        done += item["size"]
        progress(done / total)
    return root


# ---- engines ----

def threads() -> int:
    return int(os.environ.get("THREADS") or 4)


class Stt:
    def __init__(self, root: Path, gpu: bool):
        import numpy as np
        import sherpa_onnx as so
        self.np, self.gpu = np, gpu
        base = {i["group"]: root / Path(i["path"]).parent for i in catalog() + catalog("models-gpu.json")}
        d = base["parakeet"]
        if gpu:
            g = base["parakeet-gpu"]
            files = (g / "encoder.fp16.onnx", g / "decoder.onnx", g / "joiner.onnx")
        else:
            files = (d / "encoder.int8.onnx", d / "decoder.int8.onnx", d / "joiner.int8.onnx")
        self.rec = so.OfflineRecognizer.from_transducer(*map(str, files), str(d / "tokens.txt"), num_threads=1 if gpu else threads(),
                                                        model_type="nemo_transducer", provider="cuda" if gpu else "cpu")

    def run(self, pcm: bytes) -> str:
        s = self.rec.create_stream()
        s.accept_waveform(RATE, self.np.frombuffer(pcm[:len(pcm) // 2 * 2], dtype="<i2").astype("float32") / 32768)
        self.rec.decode_stream(s)
        return s.result.text.strip()

    def measure(self) -> float:
        """Seconds for three seconds of audio; the first run of a GPU compiles kernels and does not count."""
        import math
        tone = b"".join(int(3000 * math.sin(i / 9) * math.sin(i / 900)).to_bytes(2, "little", signed=True) for i in range(RATE * 3))
        self.run(tone)
        self.run(tone)
        t = time.monotonic()
        self.run(tone)
        return time.monotonic() - t


class Tts:
    def __init__(self, root: Path, gpu: bool):
        import numpy as np
        import sherpa_onnx as so
        self.np, self.so, self.gpu = np, so, gpu
        base = {i["group"]: root / Path(i["path"]).parent for i in catalog() + catalog("models-gpu.json")}
        d, g = base["supertonic"], base["supertonic-gpu"]
        parts = {k: str(g / f"{k}.onnx" if gpu else d / f"{k}.int8.onnx") for k in ("duration_predictor", "text_encoder", "vector_estimator", "vocoder")}
        self.tts = so.OfflineTts(so.OfflineTtsConfig(model=so.OfflineTtsModelConfig(
            supertonic=so.OfflineTtsSupertonicModelConfig(
                **parts, tts_json=str(d / "tts.json"), unicode_indexer=str(d / "unicode_indexer.bin"), voice_style=str(d / "voice.bin")),
            num_threads=1 if gpu else threads(), provider="cuda" if gpu else "cpu")))
        self.rate, self.voices = self.tts.sample_rate, self.tts.num_speakers

    def run(self, text: str, voice: int, speed: float, steps: int, lang: str) -> bytes:
        c = self.so.GenerationConfig()
        c.sid = min(max(voice, 0), self.voices - 1)
        c.speed = speed
        c.num_steps = steps
        c.extra = {"lang": lang}
        a = self.tts.generate(text, c)
        return (self.np.clip(self.np.array(a.samples), -1, 1) * 32767).astype("<i2").tobytes()

    def measure(self, steps: int, warm: bool = True) -> float:
        """Seconds of work per second of audio."""
        if warm:
            for _ in range(2 if self.gpu else 1):
                self.run(PROBE_TEXT["de"], 0, 1.0, steps if self.gpu else 2, "de")
        t = time.monotonic()
        pcm = self.run(PROBE_TEXT["en"], 1, 1.0, steps, "en")
        return (time.monotonic() - t) / (len(pcm) / 2 / self.rate)

    def best_steps(self) -> tuple[int, float]:
        """The answer must start quickly and never stall: the best quality that stays well under real time."""
        for steps in (12, 8, 5, 3):
            speed = self.measure(steps, warm=steps == 12)
            if speed < (0.15 if steps == 12 else 0.4) or steps == 3:
                return steps, speed
        raise AssertionError


def gpu_info() -> dict:
    """What the graphics card reports; empty without one."""
    try:
        p = subprocess.run(["nvidia-smi", "--query-gpu=name,memory.total,memory.used,temperature.gpu,utilization.gpu,driver_version", "--format=csv,noheader,nounits"],
                           capture_output=True, text=True, timeout=5)
        name, total, used, temp, load, driver = [x.strip() for x in p.stdout.splitlines()[0].split(",")]
        return {"name": name, "total": int(total), "used": int(used), "temp": int(temp), "load": int(load), "driver": driver}
    except (OSError, ValueError, IndexError, subprocess.SubprocessError):
        return {}


def gpu_build() -> bool:
    """Whether this image contains the CUDA version of the libraries."""
    import importlib.util
    spec = importlib.util.find_spec("sherpa_onnx")
    return bool(spec and spec.submodule_search_locations and any((Path(p) / "lib" / "libonnxruntime_providers_cuda.so").exists() for p in spec.submodule_search_locations))


def probe(data: Path) -> dict:
    """Runs in a child process: loads both models on the GPU together, as they will run later."""
    root = data / "models"
    before = gpu_info().get("used", 0)
    out: dict = {}
    tts = Tts(root, True)
    out["tts"] = tts.measure(8)
    try:
        stt = Stt(root, True)
        out["stt"] = stt.measure()
    except Exception as e:
        out["stt_error"] = str(e)[:200]
    out["used"] = gpu_info().get("used", 0) - before
    return out


class Models:
    """The chosen engines. A GPU failure at run time falls back to the CPU for good."""

    def __init__(self, data: Path, steps: int, progress, want_gpu: str):
        import numpy as np
        import sherpa_onnx as so
        self.np, self.so = np, so
        self.root = fetch(data, [i for i in catalog() if i["group"] in ("parakeet", "supertonic", "speaker")], progress)
        self.lock, self.gpu_lock = threading.Lock(), threading.Lock()
        self.note, self.gpu = "", gpu_info()
        stt_gpu = tts_gpu = False
        if want_gpu != "off" and self.gpu and gpu_build():
            fetch(data, catalog("models-gpu.json"), progress)
            found = self.try_gpu()
            if found:
                cpu_stt, cpu_tts = Stt(self.root, False), Tts(self.root, False)
                stt_gpu = "stt" in found and found["stt"] < cpu_stt.measure()
                tts_gpu = found["tts"] < cpu_tts.measure(8)
                del cpu_stt, cpu_tts
        elif self.gpu and not gpu_build():
            self.note = "A graphics card was found, but this image has no CUDA. Use the tag ending in -cuda."
        elif want_gpu == "on" and not self.gpu:
            self.note = "GPU=on, but no graphics card is visible in the container."
        self.tts = Tts(self.root, tts_gpu)  # first: it needs less memory and gains most
        self.stt = Stt(self.root, stt_gpu)
        speaker = next(i["path"] for i in catalog() if i["group"] == "speaker")
        self.ex = so.SpeakerEmbeddingExtractor(so.SpeakerEmbeddingExtractorConfig(str(self.root / speaker), 2))
        self.rate, self.voices = self.tts.rate, self.tts.voices
        self.stt_time = self.stt.measure()
        self.auto, self.speed = self.tts.best_steps()
        self.steps = steps or self.auto
        log.info("ready: speech on %s, %.2f s per second of audio (%d steps); recognition on %s, %.2f s for 3 s",
                 "GPU" if self.tts.gpu else "CPU", self.speed, self.auto, "GPU" if self.stt.gpu else "CPU", self.stt_time)

    def try_gpu(self) -> dict | None:
        try:
            p = subprocess.run([sys.executable, str(Path(__file__).with_name("main.py")), "probe-gpu"], capture_output=True, text=True, timeout=300)
            line = next((x for x in reversed(p.stdout.splitlines()) if x.startswith("{")), None)
            if p.returncode or not line:
                last = [x for x in p.stderr.splitlines() if x.strip()]
                raise RuntimeError(f"exit code {p.returncode}: {last[-1][:200] if last else 'no output'}")
            found = json.loads(line)
            # The library silently computes on the CPU when CUDA does not start.
            if "fallback to cpu" in p.stderr.lower():
                why = next((x for x in p.stderr.splitlines() if "Failed to enable CUDA" in x), "")
                raise RuntimeError("CUDA did not start. " + why.rpartition("]")[2].strip()[:200])
            if found["used"] < 100:
                raise RuntimeError(f"the models are not on the card ({found['used']} MB in use)")
            log.info("GPU test: speech %.2f s per second, recognition %s, %d MB in use", found["tts"],
                     f"{found['stt']:.2f} s for 3 s" if "stt" in found else found.get("stt_error"), found["used"])
            return found
        except (RuntimeError, OSError, ValueError, KeyError, subprocess.SubprocessError) as e:
            self.note = f"The graphics card could not be used: {e}"
            log.warning("%s", self.note)
            return None

    def _on(self, engine: str, f):
        """One job at a time on a small GPU; a failure moves this engine to the CPU."""
        e = getattr(self, engine)
        if not e.gpu:
            return f(e)
        with self.gpu_lock:
            try:
                return f(e)
            except RuntimeError as x:
                with self.lock:
                    if getattr(self, engine).gpu:
                        self.note = f"{engine} moved to the CPU after a GPU error: {str(x)[:160]}"
                        log.error("%s", self.note)
                        setattr(self, engine, (Stt if engine == "stt" else Tts)(self.root, False))
        return f(getattr(self, engine))

    def set_steps(self, steps: int) -> None:
        self.steps = steps or self.auto

    def transcribe(self, pcm: bytes) -> str:
        return self._on("stt", lambda e: e.run(pcm))

    def speak(self, text: str, voice: int, speed: float, steps: int, lang: str) -> bytes:
        return self._on("tts", lambda e: e.run(text, voice, speed, steps, lang if lang in LANGUAGES else "en"))

    def embed(self, pcm: bytes) -> list[float]:
        s = self.ex.create_stream()
        s.accept_waveform(RATE, self.np.frombuffer(pcm[:len(pcm) // 2 * 2], dtype="<i2").astype("float32") / 32768)
        s.input_finished()
        v = self.np.array(self.ex.compute(s))
        return [round(float(x), 6) for x in v / max(float(self.np.linalg.norm(v)), 1e-6)]


class Engine:
    """Loads the models in the background and limits how much runs at once."""

    def __init__(self, data: Path, enabled: bool, steps: int, gpu: str = "auto"):
        self.data, self.enabled, self.steps, self.gpu = data, enabled, steps, gpu
        self.workers = int(os.environ.get("WORKERS") or 2)
        self.pool = ThreadPoolExecutor(self.workers)
        self.models: Models | None = None
        self.error, self.progress, self.running = "", 0.0, 0
        self.clients: dict[str, int] = {}
        self._gpu: tuple[float, dict] = (0, {})

    async def load(self) -> None:
        def progress(x):
            self.progress = x
        try:
            self.models = await asyncio.get_running_loop().run_in_executor(self.pool, Models, self.data, self.steps, progress, self.gpu)
        except Exception as e:
            self.error = f"{type(e).__name__}: {e}"
            log.error("models: %s", self.error)

    def set_steps(self, steps: int) -> None:
        self.steps = steps
        if self.models:
            self.models.set_steps(steps)

    def busy(self) -> bool:
        return self.running >= self.workers

    async def work(self, f, *a):
        self.running += 1
        try:
            return await asyncio.get_running_loop().run_in_executor(self.pool, f, *a)
        finally:
            self.running -= 1

    async def state(self) -> dict:
        m = self.models
        if m and m.gpu and time.monotonic() - self._gpu[0] > 5:
            self._gpu = (time.monotonic(), await asyncio.get_running_loop().run_in_executor(None, gpu_info))
        return {"enabled": self.enabled, "ready": m is not None, "error": self.error, "progress": round(self.progress, 3),
                "running": self.running, "clients": sum(self.clients.values()), "languages": LANGUAGES,
                **({"speed": round(m.speed, 3), "stt_time": round(m.stt_time, 3), "steps": m.steps, "auto": m.auto, "manual": self.steps, "voices": m.voices,
                    "note": m.note, "stt_on": "gpu" if m.stt.gpu else "cpu", "tts_on": "gpu" if m.tts.gpu else "cpu", "gpu": self._gpu[1] or m.gpu} if m else {})}


class Session:
    """One display. See PROTOCOL.md."""

    def __init__(self, engine: Engine, ws: web.WebSocketResponse):
        self.engine, self.ws = engine, ws
        self.clips: dict[int, bytearray] = {}
        self.kinds: dict[int, str] = {}
        self.tasks: dict[int, asyncio.Task] = {}
        self.partials: dict[int, asyncio.Task] = {}

    async def send(self, **m):
        await self.ws.send_str(json.dumps(m, ensure_ascii=False))

    async def run(self):
        try:
            async for raw in self.ws:
                try:
                    if raw.type is WSMsgType.BINARY:
                        self.audio(raw.data)
                    elif raw.type is WSMsgType.TEXT:
                        await self.message(json.loads(raw.data))
                except (ValueError, KeyError, TypeError, AttributeError, IndexError) as e:
                    await self.send(type="error", error=f"bad message: {e}")
        finally:
            for t in [*self.tasks.values(), *self.partials.values()]:
                t.cancel()

    def audio(self, raw: bytes):
        clip = self.clips.get(int.from_bytes(raw[1:5], "big"))
        if raw[0] == AUDIO and clip is not None and len(clip) + len(raw) - 5 <= MAX_CLIP:
            clip += raw[5:]

    async def message(self, m: dict):
        kind, rid = m["type"], int(m.get("id", 0))
        if kind in ("stt", "embed"):
            if len(self.clips) >= MAX_OPEN:
                return await self.send(type="failed", id=rid, error="too many requests")
            self.clips[rid], self.kinds[rid] = bytearray(), kind
            if kind == "stt" and m.get("partials"):
                self.partials[rid] = asyncio.create_task(self.live(rid))
        elif kind == "end":
            clip = self.clips.pop(rid, None)
            if clip is None:
                return await self.send(type="failed", id=rid, error="unknown request")
            if p := self.partials.pop(rid, None):
                p.cancel()
            self.start(rid, self.finish(rid, self.kinds.pop(rid), bytes(clip)))
        elif kind == "tts":
            if len(self.tasks) >= MAX_OPEN:
                return await self.send(type="failed", id=rid, error="too many requests")
            self.start(rid, self.say(rid, str(m["text"])[:MAX_TEXT], m))
        elif kind == "cancel":
            self.clips.pop(rid, None)
            self.kinds.pop(rid, None)
            for d in (self.partials, self.tasks):
                if t := d.pop(rid, None):
                    t.cancel()

    def start(self, rid: int, job):
        async def guarded():
            try:
                await job
            except Exception as e:
                log.warning("request failed: %s", type(e).__name__)
                try:
                    await self.send(type="failed", id=rid, error=type(e).__name__)
                except Exception:
                    pass
            finally:
                if self.tasks.get(rid) is asyncio.current_task():
                    del self.tasks[rid]
        self.tasks[rid] = asyncio.create_task(guarded())

    async def live(self, rid: int):
        """Interim transcript. Skipped while the machine is busy, so it never delays a real answer."""
        done, last = 0, ""
        fast = self.engine.models.stt_time < 0.2
        while (clip := self.clips.get(rid)) is not None:
            await asyncio.sleep(0.2 if fast else 0.35)
            # Longer speech takes longer to read, so look less often.
            if len(clip) - done < RATE // (2 if fast else 1) + len(clip) // (12 if fast else 4) or self.engine.busy():
                continue
            done = len(clip)
            text = await self.engine.work(self.engine.models.transcribe, bytes(clip))
            if text != last and rid in self.clips:
                last = text
                await self.send(type="partial", id=rid, text=text)

    async def finish(self, rid: int, kind: str, clip: bytes):
        t = time.monotonic()
        if kind == "embed":
            v = await self.engine.work(self.engine.models.embed, clip) if len(clip) >= RATE else []
            return await self.send(type="embedding", id=rid, vector=v)
        text = await self.engine.work(self.engine.models.transcribe, clip) if len(clip) >= RATE // 2 else ""
        took = time.monotonic() - t
        if took > 2:
            log.warning("slow: %.1f s for %.1f s of speech", took, len(clip) / 2 / RATE)
        await self.send(type="text", id=rid, text=text, ms=int(took * 1000))

    async def say(self, rid: int, text: str, m: dict):
        models = self.engine.models
        steps = int(m.get("steps") or 0) or models.steps
        pcm = await self.engine.work(
            models.speak, text, int(m.get("voice") or 0), min(max(float(m.get("speed") or 1), 0.5), 2.0),
            min(max(steps, 2), 12), str(m.get("lang") or "de")[:5])
        head = bytes([VOICE]) + rid.to_bytes(4, "big")
        for i in range(0, len(pcm), 32768):
            await self.ws.send_bytes(head + pcm[i:i + 32768])
        await self.send(type="done", id=rid, rate=models.rate)
