import type { CalculateMetadataFunction } from "remotion";

/** Lo que toda animación recibe: las medidas del proyecto de Corte y cuánto dura. */
export type Medidas = { ancho: number; alto: number; fps: number; segundos: number };

export const medidas: Medidas = { ancho: 1080, alto: 1920, fps: 30, segundos: 3 };

/** Da a la composición las medidas que llegan en --props. */
export const conMedidas: CalculateMetadataFunction<any> = ({ props }) => ({
  width: Math.round(props.ancho),
  height: Math.round(props.alto),
  fps: props.fps,
  durationInFrames: Math.max(1, Math.round(props.segundos * props.fps)),
});
