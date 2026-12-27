# Biblioteca de Noe (Android)

App nativa Android (Kotlin) para explorar y descargar libros desde [bibliotecadenoe.blogspot.com](https://bibliotecadenoe.blogspot.com/).

## Qué hace

- Lista los libros publicados en el blog (usando el feed JSON público de Blogger).
- Búsqueda por título/autor/texto.
- Filtro rápido por categorías.
- Vista de detalle con portada, descripción y botón de descarga.
- El botón de descarga abre el enlace original (Google Drive, etc.) en el navegador/app correspondiente.

## Cómo abrir y compilar

1. Abrí la carpeta `BibliotecaDeNoe` en **Android Studio** (Ladybug o superior recomendado).
2. Si Android Studio pide generar el Gradle Wrapper, aceptá.
3. Dejá que sincronice las dependencias (requiere conexión a internet).
4. Ejecutá en un emulador o en un teléfono Android (mínimo Android 7.0 / API 24).

### Compilar APK desde Android Studio
- `Build > Build Bundle(s) / APK(s) > Build APK(s)`

### Compilar por línea de comandos (si tenés Gradle/SDK configurado)
```bash
./gradlew assembleDebug
```
El APK queda en `app/build/outputs/apk/debug/`.

## Estructura

- `app/src/main/java/com/bibliotecadenoe/app/data/` — modelos y acceso al feed/scraping.
- `app/src/main/java/com/bibliotecadenoe/app/ui/` — actividades y adaptador.
- `app/src/main/res/` — layouts, strings, colores y tema.

## Notas

- La app obtiene los datos desde el feed público del blog (`/feeds/posts/default?alt=json`), lo que evita parsear HTML frágil.
- Los enlaces de descarga son los que publica el blog (normalmente Google Drive). La descarga final la gestiona el navegador/Drive.
- Proyecto generado para uso personal/educativo.
