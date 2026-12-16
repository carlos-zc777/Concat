import { spring } from "remotion";

export type Objeto = {
  /** Qué es. `signo` lleva en `texto` un ? o un !; `emoji` y `texto`, lo que se ve. */
  tipo: "globo" | "pensamiento" | "signo" | "flecha" | "texto" | "emoji";
  texto?: string;
  /** De 0 a 1: a lo ancho y a lo alto del cuadro, el centro del objeto. */
  x: number;
  y: number;
  /** Segundos en que aparece y se va; sin `hasta` se queda. */
  desde?: number;
  hasta?: number;
  /** 1 es el tamaño normal. */
  tamano?: number;
  color?: string;
  /** En una flecha, los grados hacia donde apunta: 0 derecha, 90 abajo. En un globo, hacia dónde va el pico: "izquierda", "derecha" o "centro". */
  angulo?: number;
  pico?: "izquierda" | "derecha" | "centro";
};

const LETRA = "Inter, 'Noto Color Emoji', sans-serif";

/** Las palabras en renglones de no más de `cabe` letras. */
export const renglones = (texto: string, cabe: number) => {
  const salida: string[] = [];
  for (const palabra of texto.split(/\s+/)) {
    const ultimo = salida[salida.length - 1];
    if (ultimo !== undefined && (ultimo + " " + palabra).length <= cabe) salida[salida.length - 1] = ultimo + " " + palabra;
    else salida.push(palabra);
  }
  return salida;
};

type Props = { objeto: Objeto; segundos: number; fps: number; width: number; height: number; oscuro: boolean };

/** Un objeto de la escena: entra con un rebote y se va encogiéndose. */
export const Cosa: React.FC<Props> = ({ objeto, segundos, fps, width, height, oscuro }) => {
  const { tipo, texto = "", desde = 0, hasta, tamano = 1, angulo = 0, pico = "centro" } = objeto;
  const s = segundos - desde;
  if (s < 0 || (hasta !== undefined && segundos >= hasta)) return null;
  const entra = desde === 0 ? 1 : spring({ frame: s * fps, fps, config: { damping: 11, stiffness: 170 } });
  const sale = hasta === undefined ? 1 : Math.min(1, (hasta - segundos) / 0.18);
  const lado = Math.min(width, height) * tamano;
  const flota = Math.sin(s * 2.4) * lado * 0.006;
  const color = objeto.color ?? (oscuro ? "#ffd400" : "#e5322d");
  const contorno = oscuro ? "#10162e" : "#ffffff";
  const letra = { fontFamily: LETRA, fontWeight: 800, textAnchor: "middle", dominantBaseline: "central" } as const;
  const grande = lado * 0.06;
  const dentro = () => {
    switch (tipo) {
      case "globo":
      case "pensamiento": {
        const lineas = renglones(texto, 16);
        const ancho = Math.max(...lineas.map((linea) => linea.length)) * grande * 0.58 + lado * 0.1;
        const alto = lineas.length * grande * 1.2 + lado * 0.075;
        const hacia = { izquierda: -1, centro: 0, derecha: 1 }[pico];
        const pie = hacia * ancho * 0.28;
        const borde = { fill: "#ffffff", stroke: "#111111", strokeWidth: lado * 0.009, strokeLinejoin: "round" } as const;
        return (
          <>
            {tipo === "globo" ? (
              <path d={`M${pie - lado * 0.035} ${alto * 0.42} L${pie + hacia * lado * 0.05} ${alto / 2 + lado * 0.075} L${pie + lado * 0.035} ${alto * 0.42} Z`} {...borde} />
            ) : (
              <>
                <circle cx={pie + hacia * lado * 0.02} cy={alto / 2 + lado * 0.035} r={lado * 0.021} {...borde} />
                <circle cx={pie + hacia * lado * 0.05} cy={alto / 2 + lado * 0.08} r={lado * 0.012} {...borde} />
              </>
            )}
            <rect x={-ancho / 2} y={-alto / 2} width={ancho} height={alto} rx={tipo === "globo" ? lado * 0.045 : alto / 2} {...borde} />
            {tipo === "globo" ? <path d={`M${pie - lado * 0.028} ${alto / 2 - lado * 0.007} h${lado * 0.056}`} stroke="#ffffff" strokeWidth={lado * 0.02} /> : null}
            {lineas.map((linea, n) => (
              <text key={n} y={(n - (lineas.length - 1) / 2) * grande * 1.2} fontSize={grande} fill="#111111" {...letra}>{linea}</text>
            ))}
          </>
        );
      }
      case "flecha":
        return (
          <path
            transform={`rotate(${angulo}) translate(${Math.sin(s * 5) * lado * 0.012} 0)`}
            d={`M${-lado * 0.15} 0 H${lado * 0.11} M${lado * 0.035} ${-lado * 0.08} L${lado * 0.12} 0 L${lado * 0.035} ${lado * 0.08}`}
            fill="none" stroke={color} strokeWidth={lado * 0.038} strokeLinecap="round" strokeLinejoin="round"
          />
        );
      case "emoji":
        return <text fontSize={lado * 0.18} {...letra}>{texto}</text>;
      case "signo":
        return <text fontSize={lado * 0.26} fill={color} stroke={contorno} strokeWidth={lado * 0.022} paintOrder="stroke" strokeLinejoin="round" {...letra} fontWeight={900}>{texto || "?"}</text>;
      default: {
        const lineas = renglones(texto, 20);
        return lineas.map((linea, n) => (
          <text key={n} y={(n - (lineas.length - 1) / 2) * lado * 0.095} fontSize={lado * 0.083} fill={objeto.color ?? (oscuro ? "#ffffff" : "#111111")} stroke={contorno} strokeWidth={lado * 0.016} paintOrder="stroke" strokeLinejoin="round" {...letra}>{linea}</text>
        ));
      }
    }
  };
  return <g transform={`translate(${objeto.x * width} ${objeto.y * height + flota}) scale(${Math.max(0.001, entra * sale)})`}>{dentro()}</g>;
};
