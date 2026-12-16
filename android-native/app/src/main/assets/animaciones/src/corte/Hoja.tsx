import { AbsoluteFill, Img } from "remotion";

export type HojaProps = { cuadros: { imagen: string; segundo: string }[]; columnas: number; ancho: number; alto: number };

/** Varios cuadros de una animación juntos, para verla entera en una imagen. La usa `corte-anima --hoja`. */
export const Hoja: React.FC<HojaProps> = ({ cuadros, columnas, ancho, alto }) => (
  <AbsoluteFill style={{ background: "#777", flexDirection: "row", flexWrap: "wrap", alignContent: "flex-start" }}>
    {cuadros.map(({ imagen, segundo }) => (
      <div key={segundo} style={{ width: `${100 / columnas}%`, padding: 4, boxSizing: "border-box", position: "relative" }}>
        <Img src={imagen} style={{ width: "100%", aspectRatio: `${ancho} / ${alto}`, display: "block" }} />
        <div style={{ position: "absolute", left: 8, top: 8, background: "#000", color: "#fff", font: "700 18px Inter, sans-serif", padding: "2px 6px" }}>{segundo} s</div>
      </div>
    ))}
  </AbsoluteFill>
);
