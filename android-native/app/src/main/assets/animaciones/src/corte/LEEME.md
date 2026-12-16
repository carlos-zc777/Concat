# Animaciones que trae Corte

Se usan con `corte-anima`, pasando las props en un archivo: `corte-anima --hoja 8 Corte-Escena prueba @/ruta/props.json`. Esta carpeta se renueva con cada versión de Corte: no la cambies. Lo tuyo va en `/root/animaciones/src`, registrado en `Root.tsx`; desde ahí puedes importar las piezas de aquí (`import { Monigote } from "./corte/Monigote"`, `Fondo`, `Cosa`).

Todas aceptan `ancho`, `alto`, `fps` y `segundos`: los del proyecto. Lo que no pases toma el valor de ejemplo.

| Composición | Para qué | Props propias |
|---|---|---|
| `Titulo` | palabras que saltan, transparente | `texto`, `color`, `acento` |
| `Contador` | un número que sube, transparente | `desde`, `hasta`, `antes`, `despues`, `nota`, `color` |
| `Corte-Escena` | personajes que actúan en un lugar | abajo |
| `Corte-Intro` | presentación del video | `titulo`, `subtitulo`, `color`, `acento`, `fondo` |
| `Corte-Lista` | puntos de uno en uno | `titulo`, `puntos` (lista de textos), `numeros` (true/false), colores |
| `Corte-Grafica` | barras que crecen | `titulo`, `datos` (`[{"nombre","valor"}]`), `unidad`, colores |
| `Corte-Rotulo` | nombre de alguien, transparente | `nombre`, `detalle`, `altura` (0 a 1), `color`, `acento` |
| `Corte-Cierre` | despedida con botón | `mensaje`, `boton`, colores |
| `Corte-Cortina` | transición de 1 s, transparente | `colores` (la última tapa todo), `hacia` |

`fondo` es un color, o `"nada"` para que quede transparente y vaya encima del video. Con un color, haz el video con `--solida`.
`Corte-Cortina` va en una pista encima, con su mitad justo en el corte.

## Corte-Escena

Ejemplo completo:

```json
{
  "ancho": 1080, "alto": 1920, "fps": 30, "segundos": 6,
  "fondo": "dia", "suelo": 0.8,
  "personajes": [
    { "x": -0.12, "acciones": [
      { "hace": "camina", "desde": 0, "hasta": 2, "a": 0.3 },
      { "hace": "saluda", "desde": 2.2, "hasta": 3.4 },
      { "hace": "habla", "desde": 2.3, "hasta": 4 }
    ] },
    { "x": 0.75, "lado": "izquierda", "color": "#1d4ed8", "alto": 0.32, "acciones": [
      { "hace": "celebra", "desde": 4 }, { "hace": "cara", "desde": 4, "cual": "feliz" }
    ] }
  ],
  "objetos": [ { "tipo": "globo", "texto": "¡Hola!", "x": 0.4, "y": 0.34, "desde": 2.3, "hasta": 4, "pico": "izquierda" } ],
  "camara": [ { "en": 5, "zoom": 1.4, "x": 0.7, "y": 0.6 } ]
}
```

- **fondo**: `noche`, `dia`, `atardecer`, `ciudad`, `ciudad-noche`, `interior`, `liso` (con `colorFondo`) o `nada` (transparente).
- **suelo**: a qué altura pisan, de 0 a 1. En vertical 0.8; en horizontal 0.85.
- **personajes**: `x` (0 izquierda, 1 derecha; fuera de ahí no se ve), `alto` (parte del alto del cuadro: 0.36 normal en vertical, 0.55 en horizontal), `color`, `piel`, `lado`.
- **acciones** (`hace`), con los segundos en `desde` y `hasta`:
  - `camina` hasta la x de `a`. Deja cerca de 1 s por cada cuarto de pantalla en vertical.
  - Poses, hasta `hasta` o hasta la siguiente: `quieto`, `saluda`, `señala`, `piensa`, `celebra`, `duda`, `explica`, `brazos` (en la cintura).
  - `mira` con `hacia`: `frente`, `arriba`, `abajo`, `izquierda`, `derecha`. `gira` con `hacia`: `izquierda` o `derecha`.
  - `cara` con `cual`: `normal`, `feliz`, `triste`, `sorprendido`, `enojado`, `pensativo`.
  - `habla` mueve la boca; `salta` da un salto.
- **objetos**: `tipo` es `globo`, `pensamiento`, `signo` (`?` o `!` en `texto`), `flecha` (`angulo`: 0 derecha, 90 abajo), `texto` o `emoji`. `x`, `y` son su centro, de 0 a 1; además `tamano` (1 es normal), `color`, `desde`, `hasta`.
- **camara**: en el segundo `en` la cámara ha llegado a ese `zoom`, centrada en `x`, `y`.

La cabeza de un personaje queda en `suelo - alto`: con 0.8 y 0.36, a 0.44. Un globo suyo va cerca de 0.12 más arriba, y un signo, a un lado de la cabeza.
