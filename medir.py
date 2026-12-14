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


import unicodedata, torch, torchaudio, soundfile
B = torchaudio.pipelines.MMS_FA; modelo_fa = B.get_model(); tk = B.get_tokenizer(); al = B.get_aligner()
res = []; malos = 0
for f in filas:
    r = f["row"]; open("a", "wb").write(pedir(r["audio"][0]["src"]))
    subprocess.run("ffmpeg -v error -y -i a -ar 16000 -ac 1 a.wav", shell=True, check=True)
    w = torch.from_numpy(soundfile.read("a.wav", dtype="float32")[0])[None]
    t = unicodedata.normalize("NFD", r[campo].lower()).encode("ascii", "ignore").decode()
    pal = [p for p in (re.sub(r"[^a-z']", "", x) for x in t.replace("-", " ").split()) if p.strip("'")]
    try:
        with torch.inference_mode(): em, _ = modelo_fa(w)
        sp = al(em[0], tk(pal)); k = w.size(1) / em.size(1) / 16000
        res.append([(p, round(s[0].start * k, 3), round(s[-1].end * k, 3), round(sum(x.score * (x.end - x.start) for x in s) / sum(x.end - x.start for x in s), 2)) for p, s in zip(pal, sp)])
    except Exception as e: malos += 1; res.append(None); print("INFO", e)
json.dump(res, open("res.json", "w"))
print("RESULTADO", idioma, len(res), "alineados; fallidos", malos)
