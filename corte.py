"""Donde cortar una muletilla: de bajon a bajon de volumen alrededor del instante que da DTW."""
def corte(db, A, L, R, baja=10.0, voz=None):
    """db: nivel cada 10 ms. A: instante de la muletilla; L, R: los de la palabra anterior y la siguiente (o None). -> (ini, fin) s, o None si va pegada."""
    n = len(db); f = lambda s: max(0, min(n - 1, int(s * 100)))
    izq = f(L) if L is not None else 0
    der = f(R) if R is not None else n - 1
    a = f(A); lo = max(izq + 2 if L is not None else 0, a - 25); hi = min(a + 6, n - 1)
    if lo > hi: return None
    p = max(range(lo, hi + 1), key=lambda k: db[k]); tope = db[p] - baja
    if voz is not None and db[p] < voz - 15: return None
    i = p
    while i > 0 and db[i] > tope and i > izq: i -= 1
    if db[i] > tope and i > 0: return None
    j = p
    while j < n - 1 and db[j] > tope and j < der: j += 1
    if db[j] > tope and j < n - 1: return None
    return (i / 100, j / 100) if 8 <= j - i <= 120 else None

def corte_palabra(db, A, L, R, baja=10.0, pausa=8):
    """Para "este": su t es un silencio corto dentro de la palabra. Solo vale de pausa a pausa, cada una mas larga que esa t."""
    n = len(db); f = lambda s: max(0, min(n - 1, int(s * 100)))
    izq = max(f(L) if L is not None else 0, f(A) - 90)
    der = f(R) if R is not None else n - 1
    a = f(A); lo = max(izq, a - 12); hi = min(a + 6, n - 1)
    p = max(range(lo, hi + 1), key=lambda k: db[k]); tope = db[p] - baja
    callado = lambda k: k < 0 or k >= n or db[k] <= tope
    j = p
    while j < min(der, n) and not all(callado(j + q) for q in range(pausa)): j += 1
    if not all(callado(j + q) for q in range(pausa)): return None
    i = p
    while i >= izq and not all(callado(i - q) for q in range(pausa)): i -= 1
    if not all(callado(i - q) for q in range(pausa)): return None
    i = max(i, 0)
    return (i / 100, j / 100) if 18 <= j - i <= 120 else None
