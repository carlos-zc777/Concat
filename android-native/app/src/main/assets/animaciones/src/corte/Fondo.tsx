import { random } from "remotion";

export type TipoFondo = "noche" | "dia" | "atardecer" | "ciudad" | "ciudad-noche" | "interior" | "liso" | "nada";

/** Qué tan claro es cada fondo: decide el borde del monigote y el color de las letras. */
export const esOscuro = (fondo: TipoFondo) => fondo === "noche" || fondo === "ciudad-noche" || fondo === "atardecer";

const CIELOS: Record<string, [string, string]> = {
  noche: ["#0b1437", "#2c3f7c"],
  "ciudad-noche": ["#0d1533", "#3a3f78"],
  dia: ["#6ec3f4", "#d8f1ff"],
  ciudad: ["#8fd0f5", "#e8f6ff"],
  atardecer: ["#4b2a6b", "#ff9a5a"],
};
const SUELOS: Record<string, [string, string]> = {
  noche: ["#1d3a34", "#142a27"],
  "ciudad-noche": ["#343a52", "#272c40"],
  dia: ["#7cc267", "#5da84c"],
  ciudad: ["#9aa3ad", "#858e99"],
  atardecer: ["#6b3f52", "#4f2d40"],
  interior: ["#b98a5e", "#a0754c"],
};

type Props = { tipo: TipoFondo; color?: string; width: number; height: number; suelo: number; segundos: number };

/** Los fondos, dibujados de orilla a orilla y con sitio de sobra para que la cámara se mueva. */
export const Fondo: React.FC<Props> = ({ tipo, color, width, height, suelo, segundos }) => {
  if (tipo === "nada") return null;
  if (tipo === "liso") return <rect x={-width} y={-height} width={width * 3} height={height * 3} fill={color ?? "#f4c542"} />;
  const lado = Math.min(width, height);
  const azar = (semilla: string) => random(`corte-${semilla}`);
  const [tierra, sombra] = SUELOS[tipo];
  const piso = (
    <>
      <rect x={-width} y={suelo - lado * 0.035} width={width * 3} height={height * 2} fill={tierra} />
      <rect x={-width} y={suelo + lado * 0.1} width={width * 3} height={height * 2} fill={sombra} />
    </>
  );
  if (tipo === "interior") {
    return (
      <>
        <rect x={-width} y={-height} width={width * 3} height={height * 3} fill={color ?? "#f3dfc1"} />
        <rect x={width * 0.58} y={suelo - lado * 0.95} width={lado * 0.36} height={lado * 0.42} rx={lado * 0.015} fill="#a9dcf7" stroke="#8a6a48" strokeWidth={lado * 0.022} />
        <path d={`M${width * 0.58 + lado * 0.18} ${suelo - lado * 0.95} v${lado * 0.42} M${width * 0.58} ${suelo - lado * 0.74} h${lado * 0.36}`} stroke="#8a6a48" strokeWidth={lado * 0.013} />
        <rect x={width * 0.08} y={suelo - lado * 0.85} width={lado * 0.2} height={lado * 0.26} fill="#e88f6b" stroke="#8a6a48" strokeWidth={lado * 0.014} />
        {piso}
        <rect x={-width} y={suelo - lado * 0.055} width={width * 3} height={lado * 0.022} fill="#8a6a48" />
      </>
    );
  }
  const [arriba, abajo] = CIELOS[tipo];
  const noche = tipo === "noche" || tipo === "ciudad-noche";
  const ciudad = tipo === "ciudad" || tipo === "ciudad-noche";
  const astroX = width * 0.74;
  const astroY = tipo === "atardecer" ? suelo - lado * 0.16 : suelo * 0.25;
  const nube = (n: number) => {
    const ancho = lado * (0.22 + azar(`nube${n}`) * 0.12);
    const recorrido = width + ancho * 3;
    const x = ((azar(`nubex${n}`) * recorrido + segundos * lado * 0.012 * (1 + n * 0.3)) % recorrido) - ancho * 1.5;
    const y = suelo * (0.1 + n * 0.14);
    return (
      <g key={n} transform={`translate(${x} ${y})`} fill={tipo === "atardecer" ? "#ffc9a3" : "#ffffff"} opacity={0.9}>
        <ellipse rx={ancho * 0.5} ry={ancho * 0.13} />
        <circle cx={-ancho * 0.15} cy={-ancho * 0.1} r={ancho * 0.15} />
        <circle cx={ancho * 0.1} cy={-ancho * 0.14} r={ancho * 0.2} />
      </g>
    );
  };
  return (
    <>
      <defs>
        <linearGradient id="cielo" x1="0" y1="0" x2="0" y2={suelo} gradientUnits="userSpaceOnUse">
          <stop offset="0" stopColor={arriba} />
          <stop offset="1" stopColor={abajo} />
        </linearGradient>
      </defs>
      <rect x={-width} y={-height} width={width * 3} height={height * 3} fill="url(#cielo)" />
      {noche
        ? Array.from({ length: 70 }, (_, n) => {
            const brillo = 0.55 + 0.45 * Math.sin(segundos * (1.5 + azar(`v${n}`) * 2.5) + azar(`f${n}`) * 7);
            return <circle key={n} cx={azar(`x${n}`) * width} cy={azar(`y${n}`) * suelo * 0.85} r={lado * (0.0016 + azar(`r${n}`) * 0.0032)} fill="#fff8d6" opacity={0.25 + brillo * 0.75} />;
          })
        : null}
      {noche ? (
        <g transform={`translate(${astroX} ${astroY})`}>
          <circle r={lado * 0.21} fill="#ffefb0" opacity={0.1} />
          <circle r={lado * 0.17} fill="#ffefb0" opacity={0.13} />
          <circle r={lado * 0.135} fill="#ffe9a0" />
          <circle cx={-lado * 0.045} cy={-lado * 0.04} r={lado * 0.026} fill="#ebcf7c" />
          <circle cx={lado * 0.05} cy={lado * 0.02} r={lado * 0.034} fill="#ebcf7c" />
          <circle cx={-lado * 0.03} cy={lado * 0.065} r={lado * 0.018} fill="#ebcf7c" />
        </g>
      ) : (
        <g transform={`translate(${astroX} ${astroY})`}>
          <circle r={lado * 0.16} fill="#fff3b8" opacity={0.35} />
          <circle r={lado * 0.115} fill={tipo === "atardecer" ? "#ffd27a" : "#ffdf57"} />
        </g>
      )}
      {noche ? null : [0, 1, 2].map(nube)}
      {ciudad
        ? Array.from({ length: 9 }, (_, n) => {
            const ancho = width / 7;
            const alto = lado * (0.3 + azar(`e${n}`) * 0.45);
            const x = (n - 1) * ancho;
            return (
              <g key={n} transform={`translate(${x} ${suelo - alto})`}>
                <rect width={ancho * 0.94} height={alto} fill={tipo === "ciudad" ? ["#7f9bb8", "#93aec8", "#6f8aa8"][n % 3] : ["#1e2747", "#283258", "#19213d"][n % 3]} />
                {Array.from({ length: Math.floor(alto / (lado * 0.085)) * 3 }, (_, v) => (
                  <rect
                    key={v} x={ancho * (0.14 + (v % 3) * 0.26)} y={lado * 0.03 + Math.floor(v / 3) * lado * 0.08} width={ancho * 0.15} height={lado * 0.038}
                    fill={tipo === "ciudad" ? "#d6ebfa" : azar(`l${n}-${v}`) > 0.45 ? "#ffd873" : "#36406a"}
                  />
                ))}
              </g>
            );
          })
        : (
          <g fill={sombra} opacity={0.75}>
            {[-0.1, 0.45, 1.05].map((x, n) => (
              <ellipse key={n} cx={x * width} cy={suelo} rx={width * (0.42 + n * 0.05)} ry={lado * (0.13 + (n % 2) * 0.07)} />
            ))}
          </g>
        )}
      {piso}
    </>
  );
};
