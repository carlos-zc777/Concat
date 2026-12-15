import { AbsoluteFill, interpolate, spring, useCurrentFrame, useVideoConfig } from "remotion";
import type { Medidas } from "./medidas";

export type TituloProps = Medidas & { texto: string; color: string; acento: string };

/** Palabras que saltan una por una sobre fondo transparente, y se van al final. */
export const Titulo: React.FC<TituloProps> = ({ texto, color, acento }) => {
  const frame = useCurrentFrame();
  const { fps, width, height, durationInFrames } = useVideoConfig();
  const salida = interpolate(frame, [durationInFrames - fps * 0.3, durationInFrames - 1], [1, 0], {
    extrapolateLeft: "clamp",
    extrapolateRight: "clamp",
  });
  const lado = Math.min(width, height);
  return (
    <AbsoluteFill style={{ justifyContent: "center", alignItems: "center", opacity: salida }}>
      <div
        style={{
          display: "flex", flexWrap: "wrap", justifyContent: "center", gap: lado * 0.025, padding: lado * 0.08,
          fontFamily: "Inter, sans-serif", fontWeight: 800, fontSize: lado * 0.12, lineHeight: 1.05, color,
        }}
      >
        {texto.split(/\s+/).map((palabra, i) => {
          const entra = spring({ frame: frame - i * 4, fps, config: { damping: 13, stiffness: 160 } });
          return (
            <span key={i} style={{ display: "inline-block", opacity: Math.min(1, entra), transform: `translateY(${(1 - entra) * lado * 0.12}px) scale(${0.7 + entra * 0.3})` }}>
              {palabra}
            </span>
          );
        })}
      </div>
      <div
        style={{
          height: lado * 0.014, borderRadius: lado, background: acento,
          width: lado * 0.5 * spring({ frame: frame - 10, fps, config: { damping: 200 } }),
        }}
      />
    </AbsoluteFill>
  );
};
