# Ayudar a Corte

La mejor ayuda es usar Corte con un video de verdad y contar qué falló.

## Reportar un problema

En la app, entra a **Ajustes › Reportar un problema**. Se arma un archivo sin nombres de archivos ni carpetas. Después [abre un reporte](https://github.com/Crx140/Corte/issues/new/choose), cuenta qué estabas haciendo y adjunta ese archivo si quieres. Los reportes son públicos: revisa el archivo antes de subirlo.

## Cambiar el código

1. Para algo más grande que un arreglo, abre primero un reporte y cuéntalo.
2. La app está en `android-native/` (Kotlin) y el motor en `src/` (Rust). [`src/README.md`](src/README.md) explica cómo encajan las partes del motor.
3. Los textos de la app están en `src/crates/concat/locales/`. Si cambias alguno, corre `python3 scripts/locales.py --check`.
4. En el motor, corre `cargo fmt --check`, `cargo clippy --all-targets -- -D warnings` y `cargo test` desde `src/`.

Tu contribución queda bajo la licencia del proyecto, [AGPL-3.0 o posterior](LICENSE), y conservas tu copyright. Si traes código de otra parte, di de dónde viene y qué licencia tiene. Conserva siempre los avisos de copyright que ya están en los archivos.

Si el problema también está en [Concat](https://github.com/jub0t/Concat), el proyecto original, vale la pena proponer el arreglo allá.
