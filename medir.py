# Fillers and words whisper.cpp writes over real Spanish talk with "eh" (Tele con Ciencia, CC BY-SA 4.0).
import collections, json, re, subprocess, sys, time, urllib.parse, urllib.request
model, dtw = sys.argv[1], sys.argv[2]
API = "https://datasets-server.huggingface.co/search?"
def get(url):
    for _ in range(12):
        try:
            d = urllib.request.urlopen(url, timeout=90).read()
            if b"index is loading" not in d: return d
        except Exception as e: print("again", e, flush=True)
        time.sleep(15)
    raise SystemExit("no data")
rows = []
for q, n in (("eh", 40), ("este", 20)):
    d = json.loads(get(API + urllib.parse.urlencode(dict(dataset="ciempiess/tele_con_ciencia", config="tele_con_ciencia", split="train", query=q, offset=0, length=n))))
    rows += d["rows"]
rows = list({r["row_idx"]: r for r in rows}.values())[:48]
FILL = re.compile(r"^(e+h+m*|e+m+h*|m{2,}h*|h+m{2,}|a+m+h*|a+h+m*|u+m+|u+h+)$")
PROMPT = "Eh, bueno, este... mmm, pues, eh, yo creo que, este, ehm, sí."
def words(t): return re.sub(r"[^\w\s]", " ", t.lower()).split()
T = collections.Counter(); spent = 0.0; shown = []
for r in rows:
    open("a", "wb").write(get(r["row"]["audio"][0]["src"]))
    subprocess.run("ffmpeg -v error -y -i a -ar 16000 -ac 1 -c:a pcm_s16le a.wav", shell=True, check=True)
    began = time.time()
    subprocess.run(["w/b/bin/whisper-cli", "-m", "m.bin", "-l", "es", "-bs", "1", "-bo", "5", "-t", "4", "-np", "-nt", "-dtw", dtw, "-otxt", "-of", "s", "--prompt", PROMPT, "a.wav"], check=True, capture_output=True)
    spent += time.time() - began
    ref, hyp = words(r["row"]["normalized_text"]), words(open("s.txt", encoding="utf-8").read())
    rf, hf = sum(bool(FILL.match(w)) for w in ref), sum(bool(FILL.match(w)) for w in hyp)
    T["fillers said"] += rf; T["fillers written"] += min(rf, hf); T["extra"] += max(0, hf - rf)
    a, b = [w for w in ref if not FILL.match(w)], [w for w in hyp if not FILL.match(w)]
    f = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        p, f[0] = f[0], i
        for j, y in enumerate(b, 1): p, f[j] = f[j], min(f[j] + 1, f[j - 1] + 1, p + (x != y))
    T["word errors"] += f[-1]; T["words"] += len(a)
    if hf < rf and len(shown) < 3: shown.append((" ".join(ref)[:100], " ".join(hyp)[:100]))
print(f"RESULT {model}: fillers found {100*T['fillers written']/max(1,T['fillers said']):.0f}% of {T['fillers said']}, {T['extra']} extra; other words wrong {100*T['word errors']/T['words']:.1f}% of {T['words']}; {spent/len(rows):.1f}s/clip over {len(rows)} clips")
for a, b in shown: print("  said:", a, "\n  heard:", b)
