# Spanish speech to English text with whisper.cpp's translate, scored against FLEURS' own English for each sentence.
import os, re, subprocess, sys, time
import sacrebleu
model = sys.argv[1]
en = {}
for line in open("en.tsv", encoding="utf-8"):
    p = line.rstrip("\n").split("\t"); en.setdefault(p[0], p[2])
rows, seen = [], set()
for line in open("test.tsv", encoding="utf-8"):
    p = line.rstrip("\n").split("\t")
    if p[0] in seen or p[0] not in en or not os.path.exists("test/" + p[1]): continue
    seen.add(p[0]); rows.append((p[1], en[p[0]]))
rows = rows[:40]
os.makedirs("w", exist_ok=True); files = []
for name, _ in rows:
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", "test/" + name, "-ar", "16000", "-ac", "1", "-c:a", "pcm_s16le", "w/" + name], check=True); files += ["-f", "w/" + name]
began = time.time()
subprocess.run(["./whisper.cpp/build/bin/whisper-cli", "-m", "m.bin", "-l", "es", "-tr", "-t", "4", "-bs", "1", "-bo", "5", "-nt", "-np", "-otxt", *files], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
spent = time.time() - began
hyp = [open("w/" + n + ".txt", encoding="utf-8").read().strip().replace("\n", " ") for n, _ in rows]
ref = [r for _, r in rows]
spanish = sum(bool(re.search(r"\b(que|los|las|una|para|pero|está)\b", h.lower())) for h in hyp)
print(f"RESULT {model}: chrF {sacrebleu.corpus_chrf(hyp, [ref]).score:.1f}, BLEU {sacrebleu.corpus_bleu(hyp, [ref]).score:.1f}, still Spanish {spanish} of {len(rows)}, {spent/len(rows):.1f}s/clip")
for h, r in list(zip(hyp, ref))[:4]: print("  ref:", r[:110], "\n  hyp:", h[:110])
