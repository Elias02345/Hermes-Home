"""Vergleicht results.jsonl mit den Grenzwerten aus docs/PLAN.md und gibt Markdown aus."""
import json, sys

sys.stdout.reconfigure(encoding="utf-8")
rows = [json.loads(l) for l in open(sys.argv[1], encoding="utf-8") if l.strip()]
last = {r["job"]: r for r in rows}

def grade(v, good, bad, higher=False):
    if v is None: return "–"
    if higher: v, good, bad = -v, -good, -bad
    return "✅" if v <= good else ("❌" if v > bad else "🟡")

def d(job): return last.get(job, {}).get("data", {})
def ok(job): return last.get(job, {}).get("status") == "ok"

dev = d("device")
print(f"# Messbericht: {dev.get('model','?')}\n")
print(f"Android {dev.get('android','?')} · {dev.get('ramMb','?')} MB RAM · {dev.get('abi','?')} · "
      f"asimddp {dev.get('asimddp','?')} · Blur {dev.get('crossWindowBlur','?')} · Root {dev.get('su','?')}\n")
if not str(dev.get("abi", "")).startswith("arm64"):
    print("> Kein ARM-Gerät: Die Zeiten sagen nichts über das S9+ aus. Nur die Funktion ist geprüft.\n")

print("## TTS\n\n| Job | Tempo | | erstes Audio | | kurze Antwort | RAM MB |\n|---|---|---|---|---|---|---|")
for j in sorted(k for k in last if k.startswith("tts/")):
    r = d(j)
    if not ok(j): print(f"| {j} | {last[j]['status']}: {r.get('error','')} | | | | | |"); continue
    print(f"| {j} | {r['rtf']} | {grade(r['rtf'],.4,.7)} | {r['firstAudioS']} s | {grade(r['firstAudioS'],.5,1)} | {r['shortReplyS']} s | {r['pssMb']} |")

print("\n## STT\n\n| Job | Tempo | | Wartezeit am Ende | WER synthetisch | RAM MB |\n|---|---|---|---|---|---|")
for j in sorted(k for k in last if k.startswith("stt/")):
    r = d(j)
    if not ok(j): print(f"| {j} | {last[j]['status']}: {r.get('error','')} | | | | |"); continue
    print(f"| {j} | {r['rtf']} | {grade(r['rtf'],.4,.8)} | {r['tailS']} s | {r['werSynthetic']:.1%} | {r['pssMb']} |")

print("\n## Sprecher\n\n| Job | 3 s berechnen | gleich | verschieden | EER synthetisch |\n|---|---|---|---|---|")
for j in sorted(k for k in last if k.startswith("spk/")):
    r = d(j)
    if not ok(j): print(f"| {j} | {last[j]['status']}: {r.get('error','')} | | | |"); continue
    print(f"| {j} | {r['embed3sS']} s | {r['sameMean']} | {r['diffMean']} | {r['eerSynthetic']:.1%} |")

if ok("wake"):
    w = d("wake")
    print(f"\n## Wake-Word\n\nSynthetisch englisch {w['hitEn']}/{w['ofEn']}, deutsch {w['hitDe']}/{w['ofDe']}, "
          f"Fehlauslöser {w['falseNeg']}/{w['ofNeg']}, Last {w['cpuShareOneCore']:.1%} eines Kerns")
for j, r in last.items():
    if j.startswith("mem/") and ok(j):
        v = r["data"]["pssMb"]; print(f"\n{j}: {v} MB {grade(v,1800,2500)}")
for j in ("live/wake", "live/false", "live/stt", "live/speaker", "display/black", "display/panel", "charge", "overlay"):
    if j in last: print(f"\n## {j}\n\n```json\n{json.dumps(d(j), ensure_ascii=False, indent=1)}\n```")
for j in (k for k in last if k.startswith("soak/")):
    t = d(j).get("rows", [])
    if t: print(f"\n## {j}\n\nAkku {t[0]['batteryC']} → {max(x['batteryC'] for x in t)} °C, STT-Tempo {t[0]['sttRtf']} → {t[-1]['sttRtf']}, TTS {t[0]['ttsRtf']} → {t[-1]['ttsRtf']}")
