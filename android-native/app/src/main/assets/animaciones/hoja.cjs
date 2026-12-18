// `corte-anima --hoja`: varios cuadros de una animación en una sola imagen,
// con un solo empaquetado y un solo navegador, que es lo que más tarda.
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { bundle } = require("@remotion/bundler");
const { openBrowser, renderStill, selectComposition } = require("@remotion/renderer");

const [, , id, propsEn, cuantosTexto, salida] = process.argv;
const chromiumOptions = { gl: "angle" };
const timeoutInMilliseconds = 120000;

(async () => {
  const inputProps = JSON.parse(fs.readFileSync(propsEn, "utf8"));
  const serveUrl = await bundle({ entryPoint: path.resolve("src/index.ts") });
  const puppeteerInstance = await openBrowser("chrome", { chromiumOptions, browserExecutable: process.env.REMOTION_BROWSER || null });
  const trabajo = fs.mkdtempSync(path.join(os.tmpdir(), "hoja-"));
  try {
    const comun = { serveUrl, puppeteerInstance, chromiumOptions, timeoutInMilliseconds };
    const composition = await selectComposition({ ...comun, id, inputProps });
    const cuantos = Math.min(Math.max(2, Number(cuantosTexto) || 8), composition.durationInFrames, 16);
    const cuadros = [];
    for (let n = 0; n < cuantos; n++) {
      const frame = Math.round((n * (composition.durationInFrames - 1)) / Math.max(1, cuantos - 1));
      const output = path.join(trabajo, `${n}.png`);
      await renderStill({ ...comun, composition, inputProps, frame, output, imageFormat: "png", scale: Math.min(1, 400 / composition.width) });
      cuadros.push({ imagen: `data:image/png;base64,${fs.readFileSync(output).toString("base64")}`, segundo: (frame / composition.fps).toFixed(1) });
      console.log(`cuadro ${n + 1} de ${cuantos}`);
    }
    const props = { cuadros, columnas: composition.width > composition.height ? 3 : 4, ancho: composition.width, alto: composition.height };
    const hoja = await selectComposition({ ...comun, id: "Corte-Hoja", inputProps: props });
    await renderStill({ ...comun, composition: hoja, inputProps: props, output: salida, imageFormat: "png" });
  } finally {
    await puppeteerInstance.close({ silent: true });
    fs.rmSync(trabajo, { recursive: true, force: true });
    if (serveUrl.startsWith(os.tmpdir())) fs.rmSync(serveUrl, { recursive: true, force: true });
  }
})().catch((error) => {
  console.error(error);
  process.exit(1);
});
