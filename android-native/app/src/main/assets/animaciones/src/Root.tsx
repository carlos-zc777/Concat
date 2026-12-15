import { Composition } from "remotion";
import { Contador } from "./Contador";
import { conMedidas, medidas } from "./medidas";
import { Titulo } from "./Titulo";

const base = { width: 1080, height: 1920, fps: 30, durationInFrames: 90, calculateMetadata: conMedidas };

/** Cada animación se registra aquí, con los valores que usa si no le llegan otros. */
export const Root: React.FC = () => (
  <>
    <Composition id="Titulo" component={Titulo} {...base} defaultProps={{ ...medidas, texto: "Tu título aquí", color: "#ffffff", acento: "#ffd400" }} />
    <Composition id="Contador" component={Contador} {...base} defaultProps={{ ...medidas, desde: 0, hasta: 1000, antes: "", despues: "", nota: "", color: "#ffffff" }} />
  </>
);
