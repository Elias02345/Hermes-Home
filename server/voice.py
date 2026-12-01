"""Speech models and the WebSocket sessions of the displays.

Stateless by design: no audio, text or fingerprint is stored. Who a voice belongs to is decided on the display.
"""

from __future__ import annotations

import asyncio
import hashlib
import json
import logging
import os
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
log = logging.getLogger("voice")


def catalog() -> list[dict]:
    return json.loads(Path(__file__).with_name("models.json").read_text())


def fetch(data: Path, groups: set[str], progress) -> Path:
    """Downloads missing model files, resumes partial ones and checks SHA-256."""
    root = data / "models"
    todo = [i for i in catalog() if i["group"] in groups]
    total, done = sum(i["size"] for i in todo), 0
    for item in todo:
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


class Models:
    def __init__(self, data: Path, steps: int, progress):
        import numpy as np
        import sherpa_onnx as so
        self.np, self.so = np, so
        threads = int(os.environ.get("THREADS") or 4)
        root = fetch(data, {"parakeet", "supertonic", "speaker"}, progress)
        base = {i["group"]: root / Path(i["path"]).parent for i in catalog()}
        d = base["parakeet"]
        self.stt = so.OfflineRecognizer.from_transducer(
            str(d / "encoder.int8.onnx"), str(d / "decoder.int8.onnx"), str(d / "joiner.int8.onnx"), str(d / "tokens.txt"),
            num_threads=threads, model_type="nemo_transducer")
        d = base["supertonic"]
        parts = {k: str(d / f"{k}.int8.onnx") for k in ("duration_predictor", "text_encoder", "vector_estimator", "vocoder")}
        self.tts = so.OfflineTts(so.OfflineTtsConfig(model=so.OfflineTtsModelConfig(
            supertonic=so.OfflineTtsSupertonicModelConfig(
                **parts, tts_json=str(d / "tts.json"), unicode_indexer=str(d / "unicode_indexer.bin"), voice_style=str(d / "voice.bin")),
            num_threads=threads)))
        speaker = next(i["path"] for i in catalog() if i["group"] == "speaker")
        self.ex = so.SpeakerEmbeddingExtractor(so.SpeakerEmbeddingExtractorConfig(str(root / speaker), 2))
        self.rate, self.voices = self.tts.sample_rate, self.tts.num_speakers
        # Warm up, so the first person does not wait.
        self.speak("Hallo.", 0, 1.0, 2, "de")
        self.auto = 8
        self.speed = self.measure(8)
        if self.speed > 0.4:  # the answer must start quickly and never stall
            self.auto = 5 if self.speed < 0.65 else 3
            self.speed = self.measure(self.auto)
        self.steps = steps or self.auto
        t = time.monotonic()
        self.transcribe(bytes(RATE * 6))
        log.info("ready: speech %.2f s per second of audio (%d steps), recognition %.2f s for 3 s", self.speed, self.auto, time.monotonic() - t)

    def set_steps(self, steps: int) -> None:
        self.steps = steps or self.auto

    def measure(self, steps: int) -> float:
        t = time.monotonic()
        pcm = self.speak("Schön, dass du da bist. Ich bin gleich bereit.", 0, 1.0, steps, "de")
        return (time.monotonic() - t) / (len(pcm) / 2 / self.tts.sample_rate)

    def floats(self, pcm: bytes):
        return self.np.frombuffer(pcm[:len(pcm) // 2 * 2], dtype="<i2").astype("float32") / 32768

    def transcribe(self, pcm: bytes) -> str:
        s = self.stt.create_stream()
        s.accept_waveform(RATE, self.floats(pcm))
        self.stt.decode_stream(s)
        return s.result.text.strip()

    def embed(self, pcm: bytes) -> list[float]:
        s = self.ex.create_stream()
        s.accept_waveform(RATE, self.floats(pcm))
        s.input_finished()
        v = self.np.array(self.ex.compute(s))
        return [round(float(x), 6) for x in v / max(float(self.np.linalg.norm(v)), 1e-6)]

    def speak(self, text: str, voice: int, speed: float, steps: int, lang: str) -> bytes:
        c = self.so.GenerationConfig()
        c.sid = min(max(voice, 0), self.tts.num_speakers - 1)
        c.speed = speed
        c.num_steps = steps
        c.extra = {"lang": lang}
        a = self.tts.generate(text, c)
        return (self.np.clip(self.np.array(a.samples), -1, 1) * 32767).astype("<i2").tobytes()


class Engine:
    """Loads the models in the background and limits how much runs at once."""

    def __init__(self, data: Path, enabled: bool, steps: int):
        self.data, self.enabled, self.steps = data, enabled, steps
        self.workers = int(os.environ.get("WORKERS") or 2)
        self.pool = ThreadPoolExecutor(self.workers)
        self.models: Models | None = None
        self.error, self.progress, self.running = "", 0.0, 0
        self.clients: dict[str, int] = {}

    async def load(self) -> None:
        def progress(x):
            self.progress = x
        try:
            self.models = await asyncio.get_running_loop().run_in_executor(self.pool, Models, self.data, self.steps, progress)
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

    def state(self) -> dict:
        m = self.models
        return {"enabled": self.enabled, "ready": m is not None, "error": self.error, "progress": round(self.progress, 3),
                "running": self.running, "clients": sum(self.clients.values()),
                **({"speed": round(m.speed, 2), "steps": m.steps, "auto": m.auto, "manual": self.steps, "voices": m.voices} if m else {})}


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
        while (clip := self.clips.get(rid)) is not None:
            await asyncio.sleep(0.35)
            # Longer speech takes longer to read, so look less often.
            if len(clip) - done < RATE + len(clip) // 4 or self.engine.busy():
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
