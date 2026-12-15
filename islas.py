"""Sonidos sin palabra: subidas de volumen donde Whisper no puso ninguna palabra."""
def islas(db,W,baja,margen,minimo,maximo,voz):
    n=len(db);out=[];anc=[(w['d0'],w['d1']) for w in W];k=0
    sm=[sum(db[max(0,i-1):i+2])/len(db[max(0,i-1):i+2]) for i in range(n)]
    while k<n:
        if sm[k]<=voz-baja: k+=1;continue
        j=k
        while j<n and sm[j]>voz-baja: j+=1
        a,b=k/100,j/100
        if minimo<=b-a<=maximo and max(db[k:j])>=voz-6 and not any(a-.02<=d0<=b+margen or a-.02<=d1<=b+margen for d0,d1 in anc): out.append((a,b))
        k=j
    return out
