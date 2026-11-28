# ProMagnifier – Android-Lupe mit Linsen- und Sensorauswahl

Native Android-Lupe (Kotlin, Jetpack Compose, Camera2) für Smartphones mit mehreren Rückkameras,
zum Beispiel das Samsung Galaxy S22 Ultra. Statt nur zwischen „hinten“ und „vorne“ zu wechseln,
liest die App alle Kameras aus und lässt dich gezielt die passende Linse wählen: Ultra-Weitwinkel
für Makro-Nahaufnahmen, Hauptkamera, Tele 3x oder Periskop 10x.

## Funktionen

- **Kamera-Analyse** (`CameraEnumerator`): Brennweite, KB-Äquivalent, Sensorgröße,
  Naheinstellgrenze, Zoom-Ratio-Bereich, logische Multi-Kamera und physische Sub-Kamera-IDs.
  Die Linsen bekommen verständliche Namen („Ultra-Weitwinkel / Makro (0.6x)“, „Tele 1 (3x)“).
- **Fallback für Samsung & Co.**: Linsen, die nur innerhalb der logischen Kamera `0` existieren,
  erscheinen als „über Zoom“-Pills und werden per `CONTROL_ZOOM_RATIO` angesteuert.
  Optional (Diagnose-Ansicht) lassen sich physische Sub-Kameras per
  `OutputConfiguration.setPhysicalCameraId()` direkt binden. Lehnt das Gerät das ab, fällt die App
  automatisch auf den Zoom zurück.
- **Zoom**: Presets 0.6x/1x/2x/3x/5x/10x/20x (je nach Kamera gefiltert), logarithmischer Slider,
  Pinch-to-Zoom, Doppeltipp = 1x.
- **Einfrieren**: Hält das Bild sofort an und lädt danach das Vollbild über den JPEG-Stream nach.
  Im eingefrorenen Bild kannst du zoomen (bis 20x) und verschieben.
- **Taschenlampe**, nur aktiv, wenn die gewählte Kamera einen Blitz hat.
- **Lesefilter** live auf der GPU: Normal, Kontrast S/W, Invertiert, Gelb/Schwarz, Weiß/Blau,
  Grün/Schwarz, Rot-/Grün-/Blaukanal sowie (ab Android 13, per AGSL-Shader) Falschfarben und
  Kanten (für Kratzer, Gravuren, Leiterplatten).
- **Bildregler**: Kontrast, Helligkeit und (ab Android 13) Schärfe. Sie wirken live, im
  eingefrorenen Bild und beim Speichern.
- **Stabilisierung**: OIS und, wo vorhanden, Vorschau-EIS (`PREVIEW_STABILIZATION`), umschaltbar.
- **Fokus & Belichtung**: Tap-to-Focus mit Fokusring, manueller Fokus-Slider (Dioptrien → cm),
  Belichtungskorrektur.
- **Speichern** in `Bilder/ProMagnifier` über MediaStore, mit dem aktiven Filter.
- **Diagnose-Ansicht** (ⓘ oben rechts): alle IDs und Metadaten als Tabelle, dazu der Live-Status
  mit `LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID`. Damit siehst du, auf welche physische Linse
  Samsung beim Zoomen tatsächlich umschaltet. Über „Report kopieren“ landet alles in der
  Zwischenablage.

## Bauen

Voraussetzungen: Android Studio (Ladybug oder neuer) bzw. JDK 17+ und das Android SDK 35.

```bash
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

Kamera-Log ansehen:

```bash
adb logcat -s CameraEnumerator MagnifierCamera
```

## Struktur

```
app/src/main/java/com/example/promagnifier/
├── MainActivity.kt                 # Berechtigung, Lifecycle-Anbindung
├── MagnifierViewModel.kt           # Scan, Controller, Freeze/Speichern, Filter
├── camera/
│   ├── CameraLensInfo.kt           # Datenmodelle
│   ├── CameraEnumerator.kt         # Scan, Klassifizierung, Fallback-Optionen, Report
│   ├── MagnifierCameraController.kt# Camera2: Open/Close-Zustandsmaschine, Session, Zoom, Fokus, Torch
│   └── CameraCapabilitiesExt.kt    # Brennweite/FOV/Größen-Helper
├── ui/
│   ├── MagnifierScreen.kt          # Haupt-UI
│   ├── MagnifierTextureView.kt     # TextureView mit Center-Crop und Tap-Koordinaten
│   ├── FrozenImageViewer.kt        # Pan & Zoom auf eingefrorenem Bild
│   ├── CameraDebugSheet.kt         # Hardware-Diagnose
│   └── components/                 # Linsen-Leiste, Filter, Zoom/Fokus/Belichtung
└── util/
    ├── ContrastFilter.kt           # Farbmatrizen der Lesefilter
    └── ImageSaver.kt               # MediaStore-Export
```

## Technische Hinweise

- `minSdk 29`, `targetSdk 35`. Unter API 29 wird statt `CONTROL_ZOOM_RATIO` die
  `SCALER_CROP_REGION` genutzt.
- Alle Kamera-Aufrufe laufen auf einem eigenen Thread. Eine neue Kamera-ID wird erst geöffnet,
  wenn `onClosed` der alten Kamera gemeldet wurde. Veraltete Callbacks werden über
  Generationszähler verworfen.
- Kamera und Taschenlampe werden bei `ON_PAUSE` freigegeben (App-Wechsel, Drehen).
- Zoomwerte werden immer per `coerceIn(min, max)` begrenzt.
