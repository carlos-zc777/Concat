import { Composition } from "remotion";
import { conMedidas, medidas } from "../medidas";
import { Escena, type EscenaProps } from "./Escena";
import { Hoja } from "./Hoja";
import { Cierre, Cortina, Grafica, Intro, Lista, Rotulo } from "./Plantillas";

// Esta carpeta es de Corte y se renueva con cada versión: lo tuyo va en `src/`, registrado en `Root.tsx`.
const base = { width: 1080, height: 1920, fps: 30, durationInFrames: 90, calculateMetadata: conMedidas };
const colores = { color: "#ffffff", acento: "#ffd400", fondo: "#141a33" };

const escena: EscenaProps = {
  ...medidas, segundos: 6, fondo: "noche", suelo: 0.8,
  personajes: [{
    x: -0.12, acciones: [
      { hace: "camina", desde: 0, hasta: 2.4, a: 0.42 },
      { hace: "mira", desde: 2.7, hacia: "arriba" },
      { hace: "piensa", desde: 3.1 },
      { hace: "cara", desde: 3.1, cual: "pensativo" },
    ],
  }],
  objetos: [{ tipo: "signo", texto: "?", x: 0.62, y: 0.42, desde: 3.5 }],
  camara: [],
};

export const DeCorte: React.FC = () => (
  <>
    <Composition id="Corte-Escena" component={Escena} {...base} defaultProps={escena} />
    <Composition id="Corte-Intro" component={Intro} {...base} defaultProps={{ ...medidas, ...colores, titulo: "Tu título", subtitulo: "De qué va el video" }} />
    <Composition id="Corte-Lista" component={Lista} {...base} defaultProps={{ ...medidas, ...colores, segundos: 5, titulo: "Tres cosas", puntos: ["La primera", "La segunda", "La tercera"], numeros: true }} />
    <Composition id="Corte-Grafica" component={Grafica} {...base} defaultProps={{ ...medidas, ...colores, segundos: 4, titulo: "Cuánto creció", datos: [{ nombre: "Antes", valor: 40 }, { nombre: "Ahora", valor: 100 }], unidad: "%" }} />
    <Composition id="Corte-Rotulo" component={Rotulo} {...base} defaultProps={{ ...medidas, nombre: "Nombre", detalle: "Quién es", color: "#ffffff", acento: "#ffd400", altura: 0.72 }} />
    <Composition id="Corte-Cierre" component={Cierre} {...base} defaultProps={{ ...medidas, ...colores, mensaje: "Gracias por ver", boton: "Suscríbete" }} />
    <Composition id="Corte-Cortina" component={Cortina} {...base} defaultProps={{ ...medidas, segundos: 1, colores: ["#ff5a36", "#ffd400", "#141a33"], hacia: "derecha" as const }} />
    <Composition
      id="Corte-Hoja" component={Hoja} width={1200} height={1200} fps={30} durationInFrames={1} defaultProps={{ cuadros: [], columnas: 4, ancho: 9, alto: 16 }}
      calculateMetadata={({ props }) => ({ width: 1200, height: Math.ceil(((1200 / props.columnas - 8) * props.alto / props.ancho + 8) * Math.max(1, Math.ceil(props.cuadros.length / props.columnas))) })}
    />
  </>
);
