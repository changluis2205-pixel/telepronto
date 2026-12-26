# Telepronto: teleprompter gratis para Android

Grabación en calidad completa gratis, sin marca de agua y sin cuentas. Los guiones se quedan en el teléfono. Internet solo se usa una vez, para descargar la voz en español.

## Qué hace
- Texto pegado arriba, cerca del lente, con una línea de lectura (franja verde) para que tus ojos parezcan mirar a cámara.
- Graba en Full HD (o la mejor calidad que tenga el teléfono) con cámara frontal o trasera, con audio.
- El video se guarda en la galería, en Movies/Telepronto. Sin marca de agua.
- Cuenta regresiva de 3 s; el texto arranca solo al empezar a grabar.
- Sigue tu voz palabra por palabra en guiones en español, sin internet (motor Vosk). En otros idiomas avanza según el volumen.
- Subtítulos con el texto del guion: tres estilos y tres posiciones. Guarda el original y una copia con subtítulos.
- Tocar el texto lo pausa o lo reanuda; arrastrarlo con el dedo sirve para retroceder o adelantar.
- Velocidad y tamaño de letra se ajustan en vivo, también mientras grabas.
- Control remoto: un botón Bluetooth de selfie (de los baratos) o los botones de volumen.
  Volumen + pausa o sigue el texto; Volumen − inicia o detiene la grabación.
- Modo Ensayar: el texto corre sin cámara.
- Modo espejo para usar con vidrio de teleprompter.
- Varios guiones guardados, importación de .txt y opción de compartir texto desde otra app (WhatsApp, Notas, Docs) directo a Telepronto.
- Muestra cuántas palabras tiene el guion y cuánto dura aproximadamente.
- La pantalla no se apaga mientras lo usas.

Requiere Android 10 o superior. Por ahora funciona solo en vertical (9:16, el formato de TikTok y Reels).

## Cómo obtener la APK (elige una)

### A) Con Claude Code en tu PC (lo más fácil para ti)
1. Descomprime esta carpeta en `C:\Proyectos\Telepronto`.
2. Abre Claude Code en esa carpeta y pídele: "Instala lo necesario y compila la APK debug de este proyecto".
3. La APK queda en `app\build\outputs\apk\debug\app-debug.apk`. Pásala al teléfono e instálala (Android te pedirá permitir "instalar apps desconocidas").

### B) Con Android Studio (gratis)
1. Instala Android Studio y abre esta carpeta (File > Open).
2. Espera a que termine de sincronizar y luego ve a Build > Build App Bundle(s) / APK(s) > Build APK(s).

### C) Con GitHub, sin instalar nada
1. Sube el contenido de esta carpeta (incluida la carpeta oculta `.github`) a un repositorio nuevo.
2. En la pestaña Actions corre "Construir APK".
3. Cuando termine, descarga "Telepronto-APK" desde la misma ejecución.

## Para publicarla en Google Play más adelante
- Cuenta de desarrollador de Google Play: pago único de US$25.
- Generar una versión firmada (Build > Generate Signed App Bundle) y una política de privacidad simple (la app no recopila datos).
- Si quieres otro nombre o ícono, se cambia en `AndroidManifest.xml` (android:label) y en `res/drawable/ic_fg.xml`.

## Próximas mejoras posibles
- Seguimiento palabra por palabra en otros idiomas (hoy, solo español).
- Modo horizontal (16:9) para YouTube.
- Marcas en el guion para pausas o énfasis.
