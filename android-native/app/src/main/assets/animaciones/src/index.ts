import { createElement, Fragment } from "react";
import { registerRoot } from "remotion";
import { DeCorte } from "./corte";
import { Root } from "./Root";

// `corte-anima --cuadro` pone un gris detrás: unas letras blancas sobre nada no se ven.
if (process.env.REMOTION_FONDO) {
  const estilo = document.createElement("style");
  estilo.textContent = `html { background: ${process.env.REMOTION_FONDO} !important; }`;
  document.head.appendChild(estilo);
}

// Las de la persona, en Root.tsx, y las que trae Corte.
registerRoot(() => createElement(Fragment, null, createElement(Root), createElement(DeCorte)));
