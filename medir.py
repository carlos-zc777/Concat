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

import array, io, math, zipfile, difflib
def energia(w):
    import wave
    a = array.array("h", wave.open(w).readframes(10**9))
    return [round(10 * math.log10(sum(x * x for x in a[k:k+160]) / 160 / 32768**2 + 1e-10), 1) for k in range(0, len(a) - 159, 160)]
def intervalos(tg):
    t = tg.split('name = "phones"')[0]
    return [(float(a), float(b), w.lower()) for a, b, w in re.findall(r'xmin = ([\d.]+)\s*\n\s*xmax = ([\d.]+)\s*\n\s*text = "([^"]*)"', t) if w.strip()]
norm = lambda t: re.sub(r"[^a-z' ]", "", t.lower().replace("-", " ")).split()
ref = {}
if idioma == "en":
    z = zipfile.ZipFile(io.BytesIO(urllib.request.urlopen("https://huggingface.co/datasets/amaai-lab/DisfluencySpeech/resolve/main/MFA.zip", timeout=600).read()))
    tgs = [n for n in z.namelist() if n.lower().endswith(".textgrid")]
    print("INFO", len(z.namelist()), len(tgs), z.namelist()[:3])
    if tgs: print("INFO", z.read(tgs[0]).decode("utf-8", "replace")[:500])
    for n in tgs:
        iv = intervalos(z.read(n).decode("utf-8", "replace")); ref["".join(norm(" ".join(w for _, _, w in iv)))] = iv
claves = list(ref); res = []; sin = 0
for f in filas:
    r = f["row"]; open("a", "wb").write(pedir(r["audio"][0]["src"]))
    subprocess.run("ffmpeg -v error -y -i a -ar 16000 -ac 1 a.wav", shell=True, check=True)
    subprocess.run(["w/b/bin/whisper-cli", "-m", "m.bin", "-l", idioma, "-bs", "1", "-bo", "5", "-t", "4", "-np", "-nfa", "-dtw", modelo, "-ojf", "-of", "s", "--prompt", FRASE, "a.wav"], check=True, capture_output=True)
    j = json.loads(open("s.json", "rb").read().decode("utf-8", "replace"))
    tok = [(x["text"], x["offsets"]["from"], x["offsets"]["to"], x["t_dtw"], round(x["p"], 2)) for s in j["transcription"] for x in s["tokens"] if not x["text"].startswith("[_")]
    iv = None
    if ref:
        c = "".join(norm(r[campo])); iv = ref.get(c)
        if iv is None:
            m = difflib.get_close_matches(c, claves, 1, 0.9); iv = ref[m[0]] if m else None
        sin += iv is None
    res.append(dict(verdad=r[campo], tok=tok, ref=iv, db=energia("a.wav")))
json.dump(res, open("res.json", "w"), ensure_ascii=False)
print("RESULTADO", idioma, modelo, len(res), "clips; sin referencia", sin)
