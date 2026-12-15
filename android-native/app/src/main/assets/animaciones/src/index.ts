import { registerRoot } from "remotion";
import { Root } from "./Root";

// `corte-anima --cuadro` pone un gris detrás: unas letras blancas sobre nada no se ven.
if (process.env.REMOTION_FONDO) {
  const estilo = document.createElement("style");
  estilo.textContent = `html { background: ${process.env.REMOTION_FONDO} !important; }`;
  document.head.appendChild(estilo);
}

registerRoot(Root);
