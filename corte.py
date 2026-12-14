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

def corte_palabra(db, A, L, R, baja=10.0):
    """Lo mismo para "este": su t es un silencio dentro de la palabra, asi que el principio se busca antes de ella."""
    n = len(db); f = lambda s: max(0, min(n - 1, int(s * 100)))
    izq = f(L) if L is not None else max(0, f(A) - 60)
    der = f(R) if R is not None else n - 1
    a = f(A); lo = max(izq, a - 12); hi = min(a + 6, n - 1)
    p = max(range(lo, hi + 1), key=lambda k: db[k]); tope = db[p] - baja
    j = p
    while j < n - 1 and db[j] > tope and j < der: j += 1
    if db[j] > tope and j < n - 1: return None
    b = max(izq, a - 60); c = a - 22
    if c <= b: return None
    i = min(range(b, c + 1), key=lambda k: (db[k], -k))
    if db[i] > tope: return None
    while i < c and db[i + 1] <= tope: i += 1
    return (i / 100, j / 100) if 18 <= j - i <= 120 else None
