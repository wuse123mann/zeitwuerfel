# Zeitwürfel

Ein selbstgebauter Würfel zur Zeiterfassung: Jede Seite ist ein Projekt. Dreh den Würfel, und
ab dann zählt die Zeit für das Projekt, das oben liegt. Die Seite leuchtet kurz in der
Projektfarbe, und die Zeiten landen per Bluetooth in der Android-App.

```
firmware/   ESP32-C3-Firmware (PlatformIO)
gehaeuse/   Gehäuse für den 3D-Drucker (OpenSCAD, STL kommen fertig aus dem Release)
app/        Android-App (Kotlin, Jetpack Compose)
buzzer/     Zeitbuzzer: Drehknopf mit Lichtring für den Schreibtisch (timeBuzzer-Nachbau)
```

Dazu gibt's den **[Zeitbuzzer](buzzer/README.md)**: Drehen wählt eines der sechs Projekte, Drücken
startet oder stoppt. Er hängt am USB und schickt seine Zeiten in dieselbe App.

Bei jedem Push auf `main` baut GitHub Actions alles und legt ein Release an mit APK,
Firmware und den STL-Dateien.

## So funktioniert's

* Ein Beschleunigungssensor erkennt, welche Seite oben liegt. Liegt eine **neue Seite 2 s ruhig**
  oben, speichert der Würfel einen Wechsel mit Uhrzeit.
* Die App holt die Wechsel ab und bestätigt sie. Erst dann löscht sie der Würfel. Ist das Handy
  nicht in der Nähe, sammelt er bis zu 300 Wechsel und schickt sie beim nächsten Verbinden.
* Die Uhrzeit bekommt der Würfel bei jeder Verbindung vom Handy.
* Eine Seite ist die **Pause-Seite**: Die Zeit dort zählt nicht. Liegt der Würfel 5 min ruhig darauf,
  geht er in den Tiefschlaf und wacht beim Hochheben wieder auf. Am Abend also einfach auf Pause legen.
* Die App rechnet die Dauer aus den Abständen zwischen den Wechseln: Tagesübersicht, Woche,
  Korrektur einzelner Einträge, CSV-Export (Excel, mit Dezimalkomma).

## Teileliste (ca. 20 €)

| Teil | Hinweis |
|---|---|
| ESP32-C3 SuperMini | Bluetooth LE + WLAN, USB-C |
| MPU6050-Modul (GY-521) | Beschleunigungssensor; **Power-LED auslöten** (spart Akku) |
| 6× WS2812B, einzeln auf kleiner Platine | z. B. vom Streifen abgeschnitten, eine pro Seite |
| LiPo-Akku 3,7 V, max. 50 × 34 × 6 mm | z. B. 503450 (1000 mAh) |
| TP4056-Lademodul mit USB-C und Schutzschaltung | die Variante mit 6 Pads (OUT+/OUT−) |
| P-MOSFET AO3401 (SOT-23) | schaltet die LEDs im Schlaf ganz ab |
| Widerstände: 2× 100 kΩ, 1× 10 kΩ, 1× 330 Ω | Akkumessung, Gate, LED-Datenleitung |
| 4× Senkkopfschraube M3 × 8 (Blechschraube) | Deckel |

Die rote Power-LED am ESP32-C3 SuperMini am besten auch entfernen: Sie braucht im Schlaf mehr Strom
als alles andere.

## Verdrahtung

![Schaltplan](docs/schaltplan.png)

| Von | Nach |
|---|---|
| Akku + / − | TP4056 B+ / B− |
| TP4056 OUT+ | ESP32 **5V** (über den Spannungsregler des ESP) |
| TP4056 OUT− | ESP32 GND |
| TP4056 OUT+ → 100 kΩ → **GPIO1** → 100 kΩ → GND | Akkuspannung messen |
| MPU6050 VCC / GND | ESP32 3V3 / GND |
| MPU6050 SDA / SCL / INT | **GPIO6 / GPIO7 / GPIO5** |
| AO3401 Source | ESP32 3V3 |
| AO3401 Gate | **GPIO4**, plus 10 kΩ nach 3V3 |
| AO3401 Drain | 5V-Pin aller sechs LEDs (sie laufen mit 3,3 V, das reicht für eine LED) |
| GPIO10 → 330 Ω | DIN der 1. LED, DOUT → DIN der nächsten usw. |
| GND | GND aller LEDs |

Die Reihenfolge der LEDs ist egal. Beim Kalibrieren in der App lernt der Würfel, welche LED auf
welcher Seite sitzt.

## Gehäuse drucken

Aus dem Release `zeitwuerfel-gehaeuse-stl.zip` laden (oder `gehaeuse/zeitwuerfel.scad` in OpenSCAD
öffnen und anpassen, Kantenlänge 72 mm).

* **unterteil.stl** und **deckel.stl** in **Schwarz** (muss lichtdicht sein, sonst leuchten
  die Nachbarseiten mit). 0,2 mm, 3 Wände, ohne Stützen. Das Unterteil steht mit der offenen Seite nach oben.
* **fenster_1…6.stl** in **Weiß oder Natur** (PETG streut schön). Die Zahl ist von außen eingraviert,
  `fenster_leer.stl` gibt's ohne Zahl. Einkleben, gravierte Seite nach außen.
* **einsatz.stl**: Ablage für den Akku über der Elektronik.

Jede Seite hat innen eine eigene Lichtkammer. Die LED klebt mittig auf deren Rückwand und leuchtet
Richtung Fenster, das Kabel geht durch das 5-mm-Loch. Lademodul mit der USB-C-Buchse an die
Öffnung der Vorderseite, ESP32 und Sensor daneben auf den Boden (Heißkleber). Der Sensor muss
**fest sitzen**, sonst stimmt die Kalibrierung nicht mehr.

## Firmware aufspielen

Erstes Mal per USB-C am ESP32 (vor dem Zuschrauben):

* **Ohne Installation:** In Chrome https://espressif.github.io/esptool-js/ öffnen, verbinden,
  `zeitwuerfel-firmware-komplett.bin` aus dem Release an Adresse **0x0** flashen.
* **Mit PlatformIO:** `cd firmware && pio run -t upload`

Später geht's ohne Aufschrauben: App → Würfel → *Firmware-Update per WLAN*. Der Würfel macht das
WLAN „Zeitwuerfel-Update“ auf (Passwort `zeitwuerfel`), dann im Browser http://192.168.4.1 öffnen
und `zeitwuerfel-firmware-update.bin` hochladen.

## In Betrieb nehmen

1. APK installieren, Bluetooth- und Benachrichtigungsrechte erlauben. Die App findet den Würfel von
   selbst und bleibt im Hintergrund verbunden (Benachrichtigung „Laufendes Projekt“).
2. **Würfel → Seiten kalibrieren**: Eine Seite leuchtet weiß, du legst sie nach oben und tippst
   *Weiter*. Das machst du für alle 6 Seiten.
3. **Projekte**: Namen und Farben vergeben, Pause-Seite wählen. Mit der Glühbirne leuchtet die
   jeweilige Seite am Würfel kurz auf.

## Bluetooth-Protokoll

Service `7a3e0001-2f5d-4c1b-9b0e-5a7c3e9d0001`

| Merkmal | UUID-Endung | Inhalt |
|---|---|---|
| Zustand | `…0002` read/notify | Seite (0–5, 255 = keine), Akku %, Zeit des Wechsels (u32), Uhr gültig |
| Ereignis | `…0003` notify | seq (u32), Unix-Zeit (u32), Seite (u8) |
| Steuerung | `…0004` write | `01` Zeit setzen · `02` alle senden · `03` bis seq bestätigen · `04` 6×RGB · `05` Seite kalibrieren · `06` Seite zeigen (FF = aus) · `07` Helligkeit + Modus · `08` Pause-Seite · `09` WLAN-Update · `0A` Kalibrierung zurücksetzen |
| Info | `…0005` read | Firmware-Version |

Dazu kommt der Standard-Akku-Service `180F`.
