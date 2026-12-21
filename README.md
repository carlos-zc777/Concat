<p align="center">
  <img src="assets/corte/icono.png" alt="Corte" width="110" />
</p>

<h1 align="center">Corte</h1>
<h3 align="center">El editor de video para Android que hace el trabajo pesado por ti.</h3>

<p align="center">
  Quita silencios y muletillas, pone subtítulos, saca Shorts y deja todo listo para publicar.<br />
  Sin marca de agua, sin anuncios y sin cuenta.
</p>

<p align="center">
  <a href="https://github.com/Crx140/Corte/releases"><b>Descargar</b></a> ·
  <a href="#qué-hace">Qué hace</a> ·
  <a href="#privacidad">Privacidad</a> ·
  <a href="docs/NOVEDADES.md">Novedades</a> ·
  <a href="https://github.com/Crx140/Corte/issues">Reportar un problema</a>
</p>

<p align="center">
  <img src="assets/corte/pantallas.png" alt="Corte: inicio, Limpieza, Historial y Publicar" width="100%" />
</p>

## Por qué existe

Corte nació para editar videos completos desde el teléfono, sin computadora. Está pensado para quien graba, habla a la cámara y publica: menos tiempo cortando pausas y más tiempo creando.

## Qué hace

**Limpia el video**
- **Limpieza:** un toque quita silencios, muletillas y ruido, y empareja el volumen. Cada paso se puede deshacer por separado.
- **Recetas:** guarda tu combinación de pasos y repítela en el siguiente video.
- **Repeticiones y Por texto:** encuentra las tomas repetidas y corta el video borrando palabras.
- Las fotos, los textos y la música que van encima siguen los cortes.

**Subtítulos y texto**
- Subtítulos automáticos hechos en el teléfono, con estilos y palabras clave resaltadas.
- Título gancho, emojis automáticos y censura de palabras.

**Para Shorts, Reels y TikTok**
- **Sacar Short:** convierte un tramo en un video vertical que sigue a la persona.
- Zoom automático, barra de progreso y cortes al ritmo de la música.
- Exporta en vertical y en horizontal de una vez.

**Voz**
- Lee textos en voz alta, también con tu propia voz a partir de una grabación corta.
- **Video desde un guion:** pega el texto y Corte lo narra y le pone subtítulos.

**Antes de publicar**
- Revisa si falta sonido, si faltan subtítulos o si los botones de la app van a tapar un texto.
- Prepara portada, título, descripción, etiquetas y capítulos.

**Para trabajar tranquilo**
- Historial con el nombre de cada cambio, y "mantén presionado para ver el antes".
- Copias automáticas de cada proyecto.
- Modo sencillo, con solo lo principal a la vista.
- En español, inglés y portugués, además de otros idiomas.

**Con agentes de IA (opcional)**
- Escríbele a un agente, como Claude Code, qué quieres cambiar y mira cómo edita la línea de tiempo. Cada quien usa su propia cuenta.

## Instalar

1. Entra a [Releases](https://github.com/Crx140/Corte/releases) desde tu teléfono y descarga el archivo `.apk` más reciente.
2. Ábrelo. Android te pedirá permiso para instalar apps desde el navegador.
3. Si ya tenías Corte, se instala encima y tus proyectos se conservan.

Necesitas Android 8 o más nuevo y un teléfono de 64 bits. Si en Releases todavía no hay nada, la primera versión pública está en camino.

## Privacidad

- La edición, los subtítulos y las voces se hacen **en tu teléfono**. Tus videos no se suben a ningún servidor de Corte: no existe ninguno.
- Corte usa internet cuando tú lo pides: para descargar un modelo, buscar fotos en Pexels con tu propia clave o instalar un agente. También pregunta a GitHub una vez al día si hay versión nueva; eso se apaga en Ajustes.
- Si usas un agente de IA, lo que le escribes y lo que consulta del proyecto pasan por la empresa de ese agente, con tu cuenta.
- "Reportar un problema" arma un archivo sin nombres de archivos ni carpetas, y tú decides a quién mandarlo.

## Compilar

La app está en [`android-native/`](android-native/) (Kotlin y Jetpack Compose) y el motor en [`src/`](src/) (Rust). Los pasos están en [`android-native/README.md`](android-native/README.md). En GitHub se compila con el flujo `mobile.yml`.

Varios nombres internos siguen siendo `concat-*`: son los del motor original, y se conservan para poder traer sus mejoras.

## Basado en Concat

Corte es una versión modificada de [**Concat**](https://github.com/jub0t/Concat), el editor libre de Jareer Abdullah y sus colaboradores. De ahí vienen el motor de video y la base de la app; quién hizo cada parte se puede ver en [su historial](https://github.com/jub0t/Concat/commits/main). Corte es un proyecto independiente: Concat no lo hace, no lo respalda ni le da soporte.

## Licencia

[AGPL-3.0 o posterior](LICENSE), la misma de Concat. Puedes usarlo, estudiarlo, cambiarlo y compartirlo; si distribuyes una versión modificada, tienes que ofrecer también su código. Más detalles en [LICENSING.md](LICENSING.md) y en los [avisos de terceros](THIRD_PARTY_NOTICES.md).
