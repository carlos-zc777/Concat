"""Cuantas muletillas escribe Whisper, sin y con una frase de ejemplo."""
import json, re, subprocess, sys, time, urllib.parse, urllib.request, collections
idioma, modelo = sys.argv[1:]
API = "https://datasets-server.huggingface.co/search?"
def pedir(url):
    for i in range(12):
        try:
            d = urllib.request.urlopen(url, timeout=90).read()
            if b'index is loading' not in d: return d
        except Exception as e: print("reintento", e, flush=True)
        time.sleep(15)
    raise SystemExit("sin datos")
def buscar(ds, cfg, split, q, n):
    out = []
    for off in range(0, n, 50):
        d = json.loads(pedir(API + urllib.parse.urlencode(dict(dataset=ds, config=cfg, split=split, query=q, offset=off, length=min(50, n - off)))))
        out += d["rows"]
        if off + 50 >= d["num_rows_total"]: break
    return out
if idioma == "es":
    ds = ("ciempiess/tele_con_ciencia", "tele_con_ciencia", "train"); campo = "normalized_text"
    filas = buscar(*ds, "eh", 65) + buscar(*ds, "mmm", 6) + buscar(*ds, "este", 50)
    MUL = re.compile(r"\b(e+h+m*|e+m+h*|m{2,}h*|h+m{2,}|a+m+h*|a+h+m*|u+m+|u+h+)\b")
    FRASE = "Eh, bueno, este... mmm, pues, eh, yo creo que, este, ehm, sí."
else:
    ds = ("amaai-lab/DisfluencySpeech", "default", "test"); campo = "transcript_a"
    filas = buscar(*ds, "uh", 79) + buscar(*ds, "um", 16)
    MUL = re.compile(r"\b(u+h+|u+m+|h+m+|m{2,}h*|e+r+m*|a+h+)\b")
    FRASE = "Um, so, uh, I was, uh, you know, um, hmm, thinking, uh, about it."
filas = list({f["row_idx"]: f for f in filas}.values())
def limpio(t): return re.sub(r"[^\w\s']", " ", t.lower()).replace("uh huh", "uhhuh")
def wer(a, b):
    a, b = MUL.sub(" ", limpio(a)).split(), MUL.sub(" ", limpio(b)).split()
    f = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        p, f[0] = f[0], i
        for j, y in enumerate(b, 1): p, f[j] = f[j], min(f[j] + 1, f[j-1] + 1, p + (x != y))
    return f[-1], len(a)




import os, math, numpy as np, soundfile, unicodedata
from islas import islas
nm = lambda t: re.sub(r"[^a-z']", "", unicodedata.normalize("NFD", t.lower()).encode("ascii", "ignore").decode())
def oir(p, prompt=FRASE):
    subprocess.run(["w/b/bin/whisper-cli", "-m", "m.bin", "-l", idioma, "-bs", "1", "-bo", "5", "-t", "4", "-np", "-nfa", "-dtw", modelo, "-ojf", "-of", "s", "--prompt", prompt, p], check=True, capture_output=True)
    j = json.loads(open("s.json", "rb").read().decode("utf-8", "replace")); W = []
    for s in j["transcription"]:
        for x in s["tokens"]:
            t = x["text"]
            if t.startswith("[_"): continue
            if t.startswith(" ") or not W: W.append(dict(t="", d0=x["t_dtw"] / 100, d1=x["t_dtw"] / 100))
            W[-1]["t"] += t
            if nm(t): W[-1]["d1"] = x["t_dtw"] / 100
    return [w for w in W if nm(w["t"])]
def rasgos(x, a, b):
    """Duracion, y cuanto cambia el sonido: una vocal sostenida cambia poco."""
    seg = x[int(a * 16000):int(b * 16000)]
    if len(seg) < 800: return None
    fr = [seg[k:k + 400] * np.hanning(400) for k in range(0, len(seg) - 400, 160)]
    S = np.log(np.abs(np.fft.rfft(fr, axis=1))[:, 2:120] + 1e-6)
    flujo = float(np.mean(np.abs(np.diff(S, axis=0)))) if len(S) > 1 else 9.0
    cruces = float(np.mean(np.abs(np.diff(np.sign(seg))) > 0))
    return dict(dur=round(b - a, 2), flujo=round(flujo, 3), cruces=round(cruces, 3))
T = collections.Counter(); res = []
for n, f in enumerate(filas):
    r = f["row"]; open("a", "wb").write(pedir(r["audio"][0]["src"]))
    subprocess.run("ffmpeg -v error -y -i a -ar 16000 -ac 1 a.wav", shell=True, check=True)
    x = soundfile.read("a.wav", dtype="float32")[0]
    db = [10 * math.log10(float(np.mean(x[k:k + 160] ** 2)) + 1e-10) for k in range(0, len(x) - 159, 160)]
    W = oir("a.wav"); voz = sorted(db)[int(len(db) * .7)]
    falta = max(0, len(MUL.findall(limpio(r[campo]))) - sum(bool(MUL.fullmatch(nm(w["t"]))) for w in W))
    cand = []
    for a, b in islas(db, W, 10, .05, .12, 1.2, voz):
        g = rasgos(x, a, b)
        if not g: continue
        p = x[max(0, int((a - .3) * 16000)):int((b + .3) * 16000)]
        soundfile.write("c.wav", np.concatenate([p, np.zeros(16000)]), 16000)
        g["oye"] = " ".join(w["t"].strip() for w in oir("c.wav"))
        g["eh"] = any(MUL.fullmatch(nm(t)) for t in g["oye"].split())
        cand.append(dict(a=a, b=b, **g))
    T["faltan"] += falta; T["cand"] += len(cand); T["eh"] += sum(c["eh"] for c in cand)
    T["cubre"] += min(falta, sum(c["eh"] for c in cand)); T["de mas"] += max(0, sum(c["eh"] for c in cand) - falta)
    res.append(dict(verdad=r[campo], falta=falta, cand=cand))
json.dump(res, open("res.json", "w"), ensure_ascii=False)
print("RESULTADO", dict(T))
for o in res[:40]:
    if o["cand"]: print("EJ", o["falta"], o["verdad"][:90], [(c["a"], c["dur"], c["flujo"], c["cruces"], c["oye"][:20]) for c in o["cand"]])
