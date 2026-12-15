import { AbsoluteFill, Easing, interpolate, useCurrentFrame, useVideoConfig } from "remotion";
import type { Medidas } from "./medidas";

export type ContadorProps = Medidas & { desde: number; hasta: number; antes: string; despues: string; nota: string; color: string };

/** Un número que sube hasta su valor, con una nota debajo. Fondo transparente. */
export const Contador: React.FC<ContadorProps> = ({ desde, hasta, antes, despues, nota, color }) => {
  const frame = useCurrentFrame();
  const { width, height, durationInFrames } = useVideoConfig();
  const lado = Math.min(width, height);
  const valor = interpolate(frame, [0, durationInFrames * 0.7], [desde, hasta], {
    extrapolateRight: "clamp",
    easing: Easing.out(Easing.cubic),
  });
  return (
    <AbsoluteFill style={{ justifyContent: "center", alignItems: "center", color, fontFamily: "Inter, sans-serif", textAlign: "center" }}>
      <div style={{ fontSize: lado * 0.2, fontWeight: 800, fontVariantNumeric: "tabular-nums" }}>
        {antes}
        {Math.round(valor).toLocaleString("es-GT")}
        {despues}
      </div>
      <div style={{ fontSize: lado * 0.055, fontWeight: 600, opacity: interpolate(frame, [5, 20], [0, 1], { extrapolateLeft: "clamp", extrapolateRight: "clamp" }) }}>
        {nota}
      </div>
    </AbsoluteFill>
  );
};
