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
    filas = buscar(*ds, "este", 90)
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



import array, math, wave, unicodedata
from corte import corte, corte_palabra
ESTE = re.compile("este")
nm = lambda t: re.sub(r"[^a-z']", "", unicodedata.normalize("NFD", t.lower()).encode("ascii", "ignore").decode())
def leer(p): return array.array("h", wave.open(p).readframes(10**9))
def grabar(p, a):
    w = wave.open(p, "wb"); w.setparams((1, 2, 16000, 0, "NONE", "")); w.writeframes(a.tobytes()); w.close()
def oir(p):
    subprocess.run(["w/b/bin/whisper-cli", "-m", "m.bin", "-l", idioma, "-bs", "1", "-bo", "5", "-t", "4", "-np", "-nfa", "-dtw", modelo, "-ojf", "-of", "s", "--prompt", FRASE, p], check=True, capture_output=True)
    j = json.loads(open("s.json", "rb").read().decode("utf-8", "replace")); W = []
    for s in j["transcription"]:
        for x in s["tokens"]:
            t = x["text"]
            if t.startswith("[_"): continue
            if t.startswith(" ") or not W: W.append(dict(t="", d0=x["t_dtw"] / 100, d1=x["t_dtw"] / 100))
            W[-1]["t"] += t
            if nm(t): W[-1]["d1"] = x["t_dtw"] / 100
    return [w for w in W if nm(w["t"])]
def txt(W): return " ".join(w["t"].strip() for w in W)
def mu(W): return sum(bool(ESTE.fullmatch(nm(w["t"]))) for w in W)
T = collections.defaultdict(collections.Counter); res = []
for f in filas:
    r = f["row"]; open("a", "wb").write(pedir(r["audio"][0]["src"]))
    subprocess.run("ffmpeg -v error -y -i a -ar 16000 -ac 1 a.wav", shell=True, check=True)
    a = leer("a.wav"); db = [10 * math.log10(sum(x * x for x in a[k:k+160]) / 160 / 32768**2 + 1e-10) for k in range(0, len(a) - 159, 160)]
    W = oir("a.wav"); voz = sorted(db)[int(len(db) * .7)]; o = dict(verdad=r[campo], antes=txt(W))
    grabar("b.wav", array.array("h", [0] * 1600) + a); V = oir("b.wav")
    e, n = wer(txt(W), txt(V)); T["control"]["cambia"] += e; T["control"]["pal"] += n
    for b in (6, 10):
        C = []
        for i, w in enumerate(W):
            if ESTE.fullmatch(nm(w["t"])):
                T[b]["hay"] += 1
                c = corte_palabra(db, w["d0"], W[i-1]["d1"] if i else None, W[i+1]["d0"] if i + 1 < len(W) else None, 10.0, b)
                if c and (not C or c[0] >= C[-1][1]): C.append(c)
        if not C: continue
        out = array.array("h"); p = 0
        for x, y in C: out += a[p:int(x * 16000)]; p = int(y * 16000)
        out += a[p:]; grabar("c.wav", out); V = oir("c.wav"); t = T[b]
        t["cortes"] += len(C); t["antes"] += mu(W); t["quedan"] += mu(V)
        e, n = wer(txt(W), txt(V)); t["cambia"] += e; t["pal"] += n
        e, n = wer(r[campo], txt(W)); t["err_antes"] += e; e, _ = wer(r[campo], txt(V)); t["err_despues"] += e
        o[str(b)] = dict(cortes=C, texto=txt(V))
    res.append(o)
json.dump(res, open("res.json", "w"), ensure_ascii=False)
c = T["control"]; print("RESULTADO", idioma, f"control: cambia {c['cambia']/c['pal']:.1%} de las palabras sin cortar nada")
for b in (6, 10):
    t = T[b]; print("RESULTADO", idioma, "este pausa", b, dict(t), f"cortadas {t['cortes']/t['hay']:.0%}; quitadas {(t['antes']-t['quedan'])} de {t['cortes']} cortes; cambia {t['cambia']/t['pal']:.1%}; error {t['err_antes']/t['pal']:.1%} -> {t['err_despues']/t['pal']:.1%}")
for o in [o for o in res if "10" in o][:14]: print("EJ", o["antes"], "\n   N:", o["10"]["texto"], o["10"]["cortes"])
