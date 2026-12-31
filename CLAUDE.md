# iPhone Utilities (Android)

Lo común a todas las apps está en `..\CLAUDE.md`. Aquí solo lo propio de esta.

## Qué hace y en qué estado está

Ver y controlar un iPhone desde un teléfono Android por Wi-Fi, sin root ni instalar nada en el iPhone. Hermana de
`..\iPhone-Utilities-WinUI`, con el diseño de `..\AndroidUtilities-Android`. Primera versión (2026-12-30), sin publicar.
Probada con un iPhone 14 Pro (iOS 27.2): el motor en el Fold 7, y la app entera en un emulador.

- Pantalla en vivo con toque, teclado y portapapeles; captura y grabación.
- Fotos y descargas (solo traer), documentos de las apps (traer, enviar, borrar), apps, registro en vivo y fallos.

## Comandos

```powershell
.\gradlew.bat :shared:test
.\gradlew.bat :app:assembleDebug       # la primera vez baja las bibliotecas de Python; necesita Python 3.12 (uv python install 3.12)
.\tools\Sync-Bridge.ps1                # trae el puente de la app de Windows; con -Check solo dice si difiere
& "$env:APPDATA\uv\tools\pymobiledevice3\Scripts\python.exe" tools\check_requirements.py   # qué falta en requirements.txt
```

## Cómo está hecho

- **El motor es el puente de Python de la app de Windows**, dentro de esta con Chaquopy. `iphone_bridge.py`, `real_phone.py`,
  `live_video.py`, `phone_*.py` y `pacing.py` se editan y se prueban allí, y llegan con `Sync-Bridge.ps1`. Aquí no se tocan.
- `android_engine.py`: lo propio de Android. Corre el puente en su hilo, y sustituye la búsqueda del iPhone por las
  direcciones que le da la app.
- `absent.py`: cinco bibliotecas nativas que no existen para Android (`lzfse`, `lzss`, `qh3`, `sslpsk_pmd3`, `pytun_pmd3`).
  Son de firmware y de túneles que esta app no usa. Y `symbolicator_server`, que no declara licencia. También evita `/proc/version`, que Android no deja leer.
- `app\requirements.txt` va con `--no-deps`: lleva todo lo que se usa. Python se queda en 3.12, la última con `cryptography`,
  `cffi` y `pycryptodome` para Android.
- `engine\Engine.kt`: peticiones y respuestas en JSON, y los fotogramas en bytes. `engine\IPhone.kt`: lo que se le pide.
  `engine\Network.kt`: busca `_apple-mobdev2._tcp`.
- `mirror\`: `Decoder.kt` (HEVC con MediaCodec), `MirrorSession.kt` (el orden de lo que se hace) y `MirrorView.kt`. El
  vídeo trae un margen, y se dibuja más grande para que quede fuera.
- `:shared`: teclas, bordes, texto y nombres de archivo, con pruebas.

## Límites que no se quitan

- Los del puente: ningún botón físico, y la fototeca solo se lee.
- La grabación se para al salir de la app: Android puede congelarla, y nadie la terminaría en el iPhone.
- El archivo de emparejamiento abre el iPhone. Vive en la carpeta privada, fuera de las copias de seguridad, y nunca en el
  repo, en un registro ni en una captura.
- Con el mismo archivo de emparejamiento, esta app y la de Windows se cortan entre sí si las dos van por Wi-Fi.

## Lo que no cambia

`applicationId` `com.gabrieli2806.iphoneutilities`, las claves de DataStore y la carpeta `files\.pymobiledevice3`.

## Licencia

GPL-3.0 toda la app: lleva dentro pymobiledevice3.

## Falta

- Emparejar por cable desde el propio teléfono, sin el archivo del PC. Pendiente de que el dueño lo decida.
- Probar en el Fold 7 con la mano, instalar un `.ipa`, desinstalar, enviar y borrar archivos, copiar y pegar, montar la
  imagen desde el teléfono y el build de release (R8).
- Con la app en segundo plano mucho rato, una copia larga puede pararse: no hay servicio en primer plano.
- Las imágenes del README, sin el nombre ni las apps del dueño.
