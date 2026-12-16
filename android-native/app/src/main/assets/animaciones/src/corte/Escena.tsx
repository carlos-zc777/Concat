import { AbsoluteFill, useCurrentFrame, useVideoConfig } from "remotion";
import type { Medidas } from "../medidas";
import { esOscuro, Fondo, type TipoFondo } from "./Fondo";
import { type Cara, type Mirada, Monigote, type Pose, suave } from "./Monigote";
import { Cosa, type Objeto } from "./Objetos";

/** Algo que hace un personaje desde un segundo. `hasta` hace falta en `camina`; en lo demás dura hasta lo siguiente. */
export type Accion = {
  hace: "camina" | "mira" | "cara" | "habla" | "salta" | "gira" | Pose;
  desde: number;
  hasta?: number;
  /** camina: a qué x llega, de 0 (izquierda) a 1 (derecha); puede salirse. */
  a?: number;
  /** mira: hacia dónde. gira: "izquierda" o "derecha". */
  hacia?: Mirada;
  /** cara: cuál. */
  cual?: Cara;
};

export type Personaje = { x: number; alto?: number; color?: string; piel?: string; lado?: "izquierda" | "derecha"; acciones?: Accion[] };

export type EscenaProps = Medidas & {
  fondo: TipoFondo;
  colorFondo?: string;
  /** Dónde está el suelo, de 0 (arriba) a 1 (abajo). */
  suelo: number;
  personajes: Personaje[];
  objetos: Objeto[];
  /** Acercamientos: en ese segundo la cámara llega a ese zoom, centrada en x, y. */
  camara: { en: number; zoom: number; x?: number; y?: number }[];
};

const POSES: string[] = ["quieto", "saluda", "señala", "piensa", "celebra", "duda", "explica", "brazos"];
const MIRADAS: Record<Mirada, [number, number]> = { frente: [0, 0], arriba: [0.25, -1], abajo: [0.25, 1], izquierda: [-1, 0], derecha: [1, 0] };

/** Dónde está y qué hace un personaje en un segundo: solo depende de ese segundo, nunca del cuadro anterior. */
const estado = (quien: Personaje, s: number) => {
  const acciones = [...(quien.acciones ?? [])].sort((a, b) => a.desde - b.desde);
  let x = quien.x;
  let lado: 1 | -1 = quien.lado === "izquierda" ? -1 : 1;
  let andado = 0;
  let marcha = 0;
  let salto = 0;
  let cara: Cara = "normal";
  let habla = false;
  let pose: { pose: Pose; desde: number; hasta: number } = { pose: "quieto", desde: -1, hasta: Infinity };
  let antes: [number, number] = [0, 0];
  let mira: [number, number] = [0, 0];
  let cambio = -1;
  for (const accion of acciones) {
    if (accion.desde > s) break;
    const { hace, desde } = accion;
    if (hace === "camina") {
      const hasta = accion.hasta ?? desde + 2;
      const meta = accion.a ?? x;
      // Arranca y frena en un cuarto de segundo, y en medio va parejo.
      const rampa = Math.min(0.25, (hasta - desde) / 3);
      const largo = hasta - desde - rampa;
      const t = Math.min(s, hasta) - desde;
      const queda = hasta - desde - t;
      const hecho = t < rampa ? (t * t) / (2 * rampa) / largo : queda < rampa ? 1 - (queda * queda) / (2 * rampa) / largo : (t - rampa / 2) / largo;
      lado = meta >= x ? 1 : -1;
      andado += Math.abs(meta - x) * hecho;
      marcha = Math.max(marcha, suave(s, desde, desde + 0.2) * (1 - suave(s, hasta - 0.12, hasta + 0.16)));
      if (s > hasta + 0.2) marcha = 0;
      x += (meta - x) * hecho;
    } else if (hace === "mira") {
      antes = mira;
      mira = MIRADAS[accion.hacia ?? "frente"];
      cambio = desde;
    } else if (hace === "cara") cara = accion.cual ?? "normal";
    else if (hace === "habla") habla = s < (accion.hasta ?? Infinity);
    else if (hace === "gira") lado = accion.hacia === "izquierda" ? -1 : 1;
    else if (hace === "salta") {
      const t = (s - desde) / ((accion.hasta ?? desde + 0.55) - desde);
      if (t < 1) salto = Math.sin(t * Math.PI);
    } else if (POSES.includes(hace)) pose = { pose: hace, desde, hasta: accion.hasta ?? Infinity };
  }
  const t = suave(s, cambio, cambio + 0.22);
  return {
    x, lado, andado, marcha, salto, cara, habla,
    pose: pose.pose,
    entrada: suave(s, pose.desde, pose.desde + 0.28) * (1 - suave(s, pose.hasta, pose.hasta + 0.28)),
    mira: { x: antes[0] + (mira[0] - antes[0]) * t, y: antes[1] + (mira[1] - antes[1]) * t },
  };
};

/** Una escena contada en datos: un fondo, quién está en él, qué hace y qué aparece. */
export const Escena: React.FC<EscenaProps> = ({ fondo, colorFondo, suelo, personajes = [], objetos = [], camara = [] }) => {
  const frame = useCurrentFrame();
  const { fps, width, height } = useVideoConfig();
  const s = frame / fps;
  const piso = suelo * height;
  const oscuro = esOscuro(fondo);
  let vista = { zoom: 1, x: 0.5, y: 0.5 };
  for (const punto of [...camara].sort((a, b) => a.en - b.en)) {
    const t = punto.en <= 0 ? 1 : suave(s, punto.en - 0.7, punto.en);
    const [x, y] = [punto.x ?? 0.5, punto.y ?? 0.5];
    vista = { zoom: vista.zoom + (punto.zoom - vista.zoom) * t, x: vista.x + (x - vista.x) * t, y: vista.y + (y - vista.y) * t };
  }
  const { zoom } = vista;
  // Nunca se ve más allá del borde.
  const borde = (centro: number) => Math.min(1 - 0.5 / Math.max(1, zoom), Math.max(0.5 / Math.max(1, zoom), centro));
  return (
    <AbsoluteFill>
      <svg width={width} height={height} viewBox={`0 0 ${width} ${height}`}>
        <g transform={`translate(${width / 2} ${height / 2}) scale(${zoom}) translate(${-borde(vista.x) * width} ${-borde(vista.y) * height})`}>
          <Fondo tipo={fondo} color={colorFondo} width={width} height={height} suelo={piso} segundos={s} />
          {personajes.map((quien, n) => {
            const { salto, x, andado, ...hace } = estado(quien, s);
            const alto = (quien.alto ?? 0.36) * height;
            return (
              <Monigote
                key={n} {...hace} x={x * width} andado={andado * width} suelo={piso + alto * 0.04 - salto * alto * 0.22} alto={alto}
                color={quien.color ?? "#111111"} piel={quien.piel ?? "#ffffff"} segundos={s + n * 1.3}
              />
            );
          })}
          {objetos.map((objeto, n) => <Cosa key={n} objeto={objeto} segundos={s} fps={fps} width={width} height={height} oscuro={oscuro} />)}
        </g>
      </svg>
    </AbsoluteFill>
  );
};
