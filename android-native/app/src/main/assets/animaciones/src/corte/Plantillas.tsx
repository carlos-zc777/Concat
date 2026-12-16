import { AbsoluteFill, Easing, interpolate, spring, useCurrentFrame, useVideoConfig } from "remotion";
import type { Medidas } from "../medidas";

type Colores = { color: string; acento: string; fondo: string };
const LETRA = "Inter, 'Noto Color Emoji', sans-serif";
const tope = { extrapolateLeft: "clamp", extrapolateRight: "clamp" } as const;

const useCuadro = () => {
  const frame = useCurrentFrame();
  const { fps, width, height, durationInFrames } = useVideoConfig();
  const lado = Math.min(width, height);
  const entra = (desde: number, config = { damping: 14, stiffness: 150 }) => spring({ frame: frame - desde * fps, fps, config });
  /** De 1 a 0 en el último tercio de segundo, para lo que va encima de un video. */
  const salida = interpolate(frame, [durationInFrames - fps * 0.35, durationInFrames - 1], [1, 0], tope);
  return { frame, fps, width, height, lado, entra, salida, final: durationInFrames / fps };
};

/** Con `fondo: "nada"` queda transparente, y las letras llevan sombra para leerse sobre un video. */
const sombra = (fondo: string, lado: number) => (fondo === "nada" ? `0 ${lado * 0.004}px ${lado * 0.02}px rgba(0,0,0,.75)` : "none");
const detras = (fondo: string) => (fondo === "nada" ? undefined : fondo);

export type IntroProps = Medidas & Colores & { titulo: string; subtitulo: string };

/** El nombre de un video o canal: una franja lo descubre y se abre al final. */
export const Intro: React.FC<IntroProps> = ({ titulo, subtitulo, color, acento, fondo }) => {
  const { lado, entra, salida, width } = useCuadro();
  const abre = entra(0.1, { damping: 200, stiffness: 120 });
  return (
    <AbsoluteFill style={{ background: detras(fondo), fontFamily: LETRA, color, justifyContent: "center", alignItems: "center", textAlign: "center", opacity: fondo === "nada" ? salida : 1 }}>
      <div style={{ position: "absolute", width: width * 2, height: lado * 0.9, background: acento, opacity: fondo === "nada" ? 0 : 0.16, transform: `rotate(-12deg) scaleX(${abre})` }} />
      <div style={{ overflow: "hidden", padding: `0 ${lado * 0.07}px` }}>
        <div style={{ fontWeight: 900, fontSize: lado * (titulo.length > 18 ? 0.115 : 0.15), lineHeight: 1.08, textShadow: sombra(fondo, lado), transform: `translateY(${(1 - entra(0.25)) * 110}%)` }}>{titulo}</div>
      </div>
      <div style={{ height: lado * 0.016, width: lado * 0.42 * entra(0.55, { damping: 200, stiffness: 120 }), background: acento, borderRadius: lado, margin: `${lado * 0.035}px 0` }} />
      <div style={{ fontWeight: 600, fontSize: lado * 0.056, padding: `0 ${lado * 0.08}px`, textShadow: sombra(fondo, lado), opacity: entra(0.75), transform: `translateY(${(1 - entra(0.75)) * lado * 0.04}px)` }}>{subtitulo}</div>
    </AbsoluteFill>
  );
};

export type ListaProps = Medidas & Colores & { titulo: string; puntos: string[]; numeros: boolean };

/** Puntos que entran de uno en uno, repartidos en lo que dura. */
export const Lista: React.FC<ListaProps> = ({ titulo, puntos, numeros, color, acento, fondo }) => {
  const { lado, entra, salida, final } = useCuadro();
  const paso = Math.min(1.2, (final * 0.6) / Math.max(1, puntos.length));
  return (
    <AbsoluteFill style={{ background: detras(fondo), fontFamily: LETRA, color, justifyContent: "center", padding: lado * 0.08, opacity: fondo === "nada" ? salida : 1 }}>
      <div style={{ fontWeight: 900, fontSize: lado * 0.09, lineHeight: 1.1, marginBottom: lado * 0.05, textShadow: sombra(fondo, lado), opacity: entra(0), transform: `translateX(${(entra(0) - 1) * lado * 0.2}px)` }}>{titulo}</div>
      {puntos.map((punto, n) => {
        const t = entra(0.4 + n * paso);
        return (
          <div key={n} style={{ display: "flex", alignItems: "center", gap: lado * 0.035, marginBottom: lado * 0.032, opacity: Math.min(1, t), transform: `translateX(${(1 - t) * -lado * 0.15}px)` }}>
            <div style={{ flex: "none", width: lado * 0.095, height: lado * 0.095, borderRadius: lado * 0.028, background: acento, color: "#111", display: "flex", alignItems: "center", justifyContent: "center", fontWeight: 900, fontSize: lado * 0.055, transform: `scale(${t})` }}>{numeros ? n + 1 : "✓"}</div>
            <div style={{ fontWeight: 700, fontSize: lado * 0.06, lineHeight: 1.15, textShadow: sombra(fondo, lado) }}>{punto}</div>
          </div>
        );
      })}
    </AbsoluteFill>
  );
};

export type GraficaProps = Medidas & Colores & { titulo: string; datos: { nombre: string; valor: number }[]; unidad: string };

/** Barras que crecen hasta su valor; la mayor va en el color de acento. */
export const Grafica: React.FC<GraficaProps> = ({ titulo, datos, unidad, color, acento, fondo }) => {
  const { lado, entra, salida, frame, fps } = useCuadro();
  const mayor = Math.max(...datos.map((dato) => dato.valor), 1e-9);
  const decimales = datos.some((dato) => !Number.isInteger(dato.valor)) ? 1 : 0;
  return (
    <AbsoluteFill style={{ background: detras(fondo), fontFamily: LETRA, color, justifyContent: "center", padding: lado * 0.08, opacity: fondo === "nada" ? salida : 1 }}>
      <div style={{ fontWeight: 900, fontSize: lado * 0.08, lineHeight: 1.1, marginBottom: lado * 0.05, textShadow: sombra(fondo, lado), opacity: entra(0) }}>{titulo}</div>
      {datos.map((dato, n) => {
        const t = interpolate(frame / fps, [0.3 + n * 0.15, 1.3 + n * 0.15], [0, 1], { ...tope, easing: Easing.out(Easing.cubic) });
        return (
          <div key={n} style={{ marginBottom: lado * 0.035, textShadow: sombra(fondo, lado) }}>
            <div style={{ display: "flex", justifyContent: "space-between", fontWeight: 700, fontSize: lado * 0.048, marginBottom: lado * 0.01 }}>
              <span>{dato.nombre}</span>
              <span style={{ fontVariantNumeric: "tabular-nums" }}>{(dato.valor * t).toLocaleString("es", { minimumFractionDigits: decimales, maximumFractionDigits: decimales })}{unidad}</span>
            </div>
            <div style={{ height: lado * 0.06, borderRadius: lado, background: "rgba(128,128,128,.35)" }}>
              <div style={{ height: "100%", width: `${Math.max(0, (dato.valor / mayor) * t) * 100}%`, borderRadius: lado, background: dato.valor === mayor ? acento : color, opacity: dato.valor === mayor ? 1 : 0.75 }} />
            </div>
          </div>
        );
      })}
    </AbsoluteFill>
  );
};

export type RotuloProps = Medidas & { nombre: string; detalle: string; color: string; acento: string; altura: number };

/** Un rótulo con el nombre de alguien o de un lugar, para ir encima del video. `altura` va de 0 (arriba) a 1 (abajo). */
export const Rotulo: React.FC<RotuloProps> = ({ nombre, detalle, color, acento, altura }) => {
  const { lado, entra, salida, height } = useCuadro();
  const t = entra(0.05, { damping: 200, stiffness: 130 }) * salida;
  const d = entra(0.3, { damping: 200, stiffness: 130 }) * salida;
  return (
    <AbsoluteFill style={{ fontFamily: LETRA }}>
      <div style={{ position: "absolute", left: lado * 0.06, top: altura * height, display: "flex" }}>
        <div style={{ width: lado * 0.018, background: acento, transform: `scaleY(${t})`, borderRadius: lado }} />
        <div style={{ marginLeft: lado * 0.015 }}>
          <div style={{ background: "rgba(15,17,26,.92)", color, fontWeight: 800, fontSize: lado * 0.062, padding: `${lado * 0.016}px ${lado * 0.035}px`, clipPath: `inset(0 ${(1 - t) * 100}% 0 0)` }}>{nombre}</div>
          {detalle ? <div style={{ display: "inline-block", background: acento, color: "#111", fontWeight: 700, fontSize: lado * 0.04, padding: `${lado * 0.01}px ${lado * 0.035}px`, clipPath: `inset(0 ${(1 - d) * 100}% 0 0)` }}>{detalle}</div> : null}
        </div>
      </div>
    </AbsoluteFill>
  );
};

export type CierreProps = Medidas & Colores & { mensaje: string; boton: string };

/** La despedida: un mensaje y un botón que late. */
export const Cierre: React.FC<CierreProps> = ({ mensaje, boton, color, acento, fondo }) => {
  const { lado, entra, frame, fps } = useCuadro();
  const late = 1 + Math.max(0, Math.sin((frame / fps) * 5)) * 0.04;
  return (
    <AbsoluteFill style={{ background: detras(fondo), fontFamily: LETRA, color, justifyContent: "center", alignItems: "center", textAlign: "center", padding: lado * 0.08 }}>
      <div style={{ fontWeight: 900, fontSize: lado * 0.105, lineHeight: 1.12, textShadow: sombra(fondo, lado), transform: `scale(${entra(0)})` }}>{mensaje}</div>
      <div style={{ marginTop: lado * 0.07, background: acento, color: "#111", fontWeight: 800, fontSize: lado * 0.062, padding: `${lado * 0.028}px ${lado * 0.075}px`, borderRadius: lado, transform: `scale(${entra(0.5) * late})` }}>{boton}</div>
    </AbsoluteFill>
  );
};

export type CortinaProps = Medidas & { colores: string[]; hacia: "derecha" | "izquierda" };

/** Una transición para poner encima de un corte: franjas que tapan el cuadro a la mitad y lo destapan. */
export const Cortina: React.FC<CortinaProps> = ({ colores, hacia }) => {
  const { frame, fps, width, final } = useCuadro();
  const t = frame / fps / final;
  const signo = hacia === "izquierda" ? -1 : 1;
  return (
    <AbsoluteFill style={{ overflow: "hidden" }}>
      {colores.map((color, n) => {
        // Entran una tras otra, la última tapa a la mitad justa, y se van al revés.
        const orden = n / Math.max(1, colores.length - 1);
        const [llega, sale] = [orden * 0.12, 0.56 + (1 - orden) * 0.12];
        const p = interpolate(t, [llega, llega + 0.3, sale, sale + 0.3], [-1.35, 0, 0, 1.35], { ...tope, easing: Easing.inOut(Easing.quad) });
        return <div key={n} style={{ position: "absolute", inset: 0, left: -width * 0.15, right: -width * 0.15, background: color, transform: `translateX(${p * 100 * signo}%) skewX(${-8 * signo}deg)` }} />;
      })}
    </AbsoluteFill>
  );
};
