import { interpolate } from "remotion";

export type Cara = "normal" | "feliz" | "triste" | "sorprendido" | "enojado" | "pensativo";
export type Pose = "quieto" | "saluda" | "señala" | "piensa" | "celebra" | "duda" | "explica" | "brazos";
export type Mirada = "frente" | "arriba" | "abajo" | "izquierda" | "derecha";

export type MonigoteProps = {
  /** Dónde pisa, en píxeles: el centro entre los pies, sobre el suelo. */
  x: number;
  suelo: number;
  alto: number;
  color?: string;
  /** Borde que lo separa del fondo. */
  borde?: string;
  piel?: string;
  /** Hacia dónde va el cuerpo: 1 derecha, -1 izquierda. */
  lado?: 1 | -1;
  /** Píxeles andados: los pies quedan clavados donde pisan. */
  andado?: number;
  /** 0 de pie, 1 andando; entre los dos se pasa de uno a otro. */
  marcha?: number;
  pose?: Pose;
  /** 0 a 1: cuánto ha entrado en la pose. */
  entrada?: number;
  /** -1 a 1 en cada eje. */
  mira?: { x: number; y: number };
  cara?: Cara;
  habla?: boolean;
  segundos: number;
};

type Punto = [number, number];
const mezcla = (a: number, b: number, t: number) => a + (b - a) * t;
const entre = (a: Punto, b: Punto, t: number): Punto => [mezcla(a[0], b[0], t), mezcla(a[1], b[1], t)];

/** El codo o la rodilla entre `a` y `b`, con dos huesos iguales de `hueso`; `hacia` (-1 a 1) dice a qué lado dobla y cuánto. */
const doblez = (a: Punto, b: Punto, hueso: number, hacia: number): Punto => {
  const [dx, dy] = [b[0] - a[0], b[1] - a[1]];
  const largo = Math.max(1e-6, Math.hypot(dx, dy));
  const alto = Math.sqrt(Math.max(0, hueso * hueso - (largo / 2) ** 2));
  return [(a[0] + b[0]) / 2 + (dy / largo) * alto * hacia, (a[1] + b[1]) / 2 - (dx / largo) * alto * hacia];
};

/** Las manos en cada pose, desde el hombro, en partes del alto; la primera es la de delante. */
const manos = (pose: Pose, s: number): [Punto, Punto, 1 | -1, 1 | -1] => {
  const vaiven = Math.sin(s * 9) * 0.035;
  const calma = Math.sin(s * 2.2) * 0.006;
  const caida: Punto = [-0.085, 0.265 + calma];
  switch (pose) {
    case "saluda": return [[0.17 + vaiven, -0.2], caida, -1, -1];
    case "señala": return [[0.285, -0.02 + calma], caida, -1, -1];
    case "piensa": return [[0.085, -0.028 + calma], [0.12, 0.13], -1, -1];
    case "celebra": return [[0.15, -0.23 + vaiven * 0.6], [-0.15, -0.23 - vaiven * 0.6], -1, 1];
    case "duda": return [[0.21, 0.03 + calma], [-0.21, 0.03 + calma], -1, 1];
    case "explica": return [[0.2, 0.05 + Math.sin(s * 5) * 0.04], [-0.12, 0.17 + Math.sin(s * 5 + 2) * 0.03], -1, 1];
    case "brazos": return [[0.05, 0.19], [-0.05, 0.19], 1, -1];
    default: return [[0.085, 0.265 + calma], caida, 1, -1];
  }
};

/** Un personaje de trazo grueso con rodillas y codos. Todo sale de los segundos y de lo andado. */
export const Monigote: React.FC<MonigoteProps> = ({
  x, suelo, alto, color = "#111111", borde = "#ffffff", piel = "#ffffff", lado = 1, andado = 0, marcha = 0,
  pose = "quieto", entrada = 1, mira = { x: 0, y: 0 }, cara = "normal", habla = false, segundos,
}) => {
  const trazo = alto * 0.042;
  const pierna = 0.245;
  const brazo = 0.15;
  // Un ciclo son dos pasos; un pie en el suelo va hacia atrás tanto como el cuerpo avanza.
  const ciclo = 0.72;
  const vuelta = andado / (ciclo * alto);
  const fase = ((vuelta % 1) + 1) % 1;
  const pie = (f: number, parado: number): Punto => {
    const u = f % 1;
    const paso = ciclo / 2;
    const andando: Punto = u < 0.5
      ? [paso / 2 - paso * (u / 0.5), 0]
      : [-paso / 2 + paso * (0.5 - Math.cos((u - 0.5) * 2 * Math.PI) / 2), -Math.sin((u - 0.5) * 2 * Math.PI) * 0.075];
    return entre([parado, 0], andando, marcha);
  };
  const respira = Math.sin(segundos * 2.2) * 0.003;
  const cadera: Punto = [0, -mezcla(0.487, 0.45 + Math.abs(Math.sin(fase * 2 * Math.PI)) * 0.03, marcha)];
  const inclina = 0.02 * marcha;
  const hombro: Punto = [inclina, cadera[1] - 0.235 - respira];
  const cuello: Punto = [inclina * 1.2, hombro[1] - 0.035];
  const radio = 0.115;
  const cabeza: Punto = [inclina * 1.6 + mira.x * lado * 0.012, cuello[1] - radio + 0.012];
  const pies = [pie(fase, 0.065), pie(fase + 0.5, -0.065)];
  const [delante, detras, codoA, codoB] = manos(pose, segundos);
  const balanceo = Math.cos(fase * 2 * Math.PI) * 0.13;
  const [quietaA, quietaB, quietoA, quietoB] = manos("quieto", segundos);
  const enPose = (reposo: Punto, meta: Punto, vaiven: number): Punto => {
    const base = entre(reposo, [vaiven, 0.25], marcha);
    return pose === "quieto" || pose === "brazos" && marcha > 0.5 ? base : entre(base, meta, entrada);
  };
  const a = enPose(quietaA, delante, -balanceo);
  const b = enPose(quietaB, detras, balanceo);
  const manoA: Punto = [hombro[0] + a[0], hombro[1] + a[1]];
  const manoB: Punto = [hombro[0] + b[0], hombro[1] + b[1]];
  const corto = (mano: Punto): Punto => {
    // Un brazo no llega más lejos que sus dos huesos.
    const largo = Math.hypot(mano[0] - hombro[0], mano[1] - hombro[1]);
    return largo > brazo * 2 ? entre(hombro, mano, (brazo * 2) / largo) : mano;
  };
  // Andando, los dos codos van hacia atrás.
  const codo = (quieto: number, hacia: number) => mezcla(mezcla(quieto, hacia, entrada), -1, marcha);
  const p = ([px, py]: Punto) => `${(px * alto).toFixed(2)} ${(py * alto).toFixed(2)}`;
  const miembro = (desde: Punto, hasta: Punto, hueso: number, hacia: number) => `M${p(desde)} L${p(doblez(desde, hasta, hueso, hacia))} L${p(hasta)}`;
  const planta = ([px, py]: Punto) => `M${p([px, py])} l${(0.045 * alto).toFixed(2)} 0`;
  const cuerpo = [
    miembro(hombro, corto(manoB), brazo, codo(quietoB, codoB)),
    miembro(cadera, pies[1], pierna, 1) + planta(pies[1]),
    `M${p(cadera)} L${p(cuello)}`,
    miembro(cadera, pies[0], pierna, 1) + planta(pies[0]),
  ].join(" ");
  // El brazo de delante va sobre la cabeza: una mano en el mentón se ve.
  const brazoA = miembro(hombro, corto(manoA), brazo, codo(quietoA, codoA));

  // La cara, del lado al que mira.
  const r = radio * alto;
  const gira = mira.y * -14 * -1 * lado;
  const ojoX = mira.x * lado * r * 0.3 + (Math.abs(mira.x) < 0.1 ? r * 0.12 * marcha : 0);
  const ojoY = -r * 0.08 + mira.y * r * 0.24;
  const parpadeo = segundos % 3.4 > 3.26 ? 0.12 : 1;
  const grande = cara === "sorprendido" ? 1.35 : 1;
  const boca = r * 0.42 + mira.y * r * 0.22;
  const abre = habla ? 0.06 + Math.abs(Math.sin(segundos * 13) * Math.sin(segundos * 5.3 + 1)) * 0.2 : 0;
  const curva = { normal: 0.08, feliz: 0.26, triste: -0.22, sorprendido: 0, enojado: -0.14, pensativo: 0 }[cara];
  const ceja = { normal: 0, feliz: 0, triste: -0.14, sorprendido: 0, enojado: 0.17, pensativo: 0 }[cara];
  const linea = { fill: "none", strokeLinecap: "round", strokeLinejoin: "round" } as const;
  const cejaY = cara === "sorprendido" ? 0.52 : 0.36;
  return (
    <g transform={`translate(${x} ${suelo - trazo / 2}) scale(${lado} 1)`}>
      <ellipse cx={0} cy={trazo * 0.6} rx={alto * 0.17} ry={alto * 0.018} fill="#000" opacity={0.22} />
      <path d={`${cuerpo} ${brazoA}`} {...linea} stroke={borde} strokeWidth={trazo * 1.75} />
      <circle cx={cabeza[0] * alto} cy={cabeza[1] * alto} r={r + trazo * 0.85} fill={borde} />
      <path d={cuerpo} {...linea} stroke={color} strokeWidth={trazo} />
      <g transform={`translate(${cabeza[0] * alto} ${cabeza[1] * alto}) rotate(${gira * lado})`}>
        <circle r={r} fill={piel} stroke={color} strokeWidth={trazo * 0.85} />
        {[-1, 1].map((ojo) => (
          <g key={ojo} transform={`translate(${ojoX + ojo * r * 0.33} ${ojoY})`}>
            <ellipse rx={r * 0.11 * grande} ry={r * 0.15 * grande * parpadeo} fill={color} />
            {ceja !== 0 || cara === "sorprendido" ? (
              <path d={`M${-r * 0.17} ${-r * (cejaY + ojo * -ceja)} L${r * 0.17} ${-r * (cejaY + ojo * ceja)}`} {...linea} stroke={color} strokeWidth={trazo * 0.5} />
            ) : null}
          </g>
        ))}
        {abre > 0 || cara === "sorprendido" ? (
          <ellipse cx={ojoX} cy={boca} rx={r * 0.17} ry={r * Math.max(abre, cara === "sorprendido" ? 0.17 : 0.05)} fill={color} />
        ) : (
          <path d={`M${ojoX - r * 0.28} ${boca} Q${ojoX + (cara === "pensativo" ? r * 0.1 : 0)} ${boca + r * curva * 2} ${ojoX + r * 0.28} ${boca - (cara === "pensativo" ? r * 0.08 : 0)}`} {...linea} stroke={color} strokeWidth={trazo * 0.6} />
        )}
      </g>
      <path d={brazoA} {...linea} stroke={color} strokeWidth={trazo} />
    </g>
  );
};

/** De 0 a 1 entre dos segundos, suave. */
export const suave = (s: number, desde: number, hasta: number) => {
  if (!Number.isFinite(desde)) return desde > s ? 0 : 1;
  const t = interpolate(s, [desde, Math.max(hasta, desde + 1e-3)], [0, 1], { extrapolateLeft: "clamp", extrapolateRight: "clamp" });
  return t * t * (3 - 2 * t);
};
