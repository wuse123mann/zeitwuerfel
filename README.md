# Zeitbuzzer

Ein timeBuzzer-Nachbau zur Zeiterfassung: ein runder Drehknopf für den Schreibtisch mit Lichtring
und einem kleinen Display vorne. Drehen wählt eines von bis zu zwölf Projekten, Drücken startet oder stoppt.
Der Ring leuchtet in der Farbe des laufenden Projekts, das Display zeigt seinen Namen. Die Zeiten
landen per Bluetooth in der Android-App.

![Zeitbuzzer](docs/zeitbuzzer.png)

```
firmware/   ESP32-C3-Firmware (PlatformIO)
gehaeuse/   Gehäuse für den 3D-Drucker (OpenSCAD, STL kommen fertig aus dem Release)
app/        Android-App (Kotlin, Jetpack Compose)
docs/       Bild und Schaltplan
```

Bei jedem Push auf `main` baut GitHub Actions alles und legt ein Release an: APK, Firmware und die
STL-Dateien.

## Bedienung

| Was | Wirkung |
|---|---|
| **Drehen** | öffnet die Auswahl, das Display zeigt den Namen des gewählten Projekts. Der Ring leuchtet je nach Einstellung ganz in dessen Farbe oder zeigt alle Projekte als Abschnitte (bei 6 Projekten je 4 LEDs, bei 12 je 2), das gewählte hell. Weiterdrehen wechselt. Ein weißer Punkt markiert das, was gerade läuft. Nach 8 s ohne Drücken schließt die Auswahl wieder. |
| **Kurz drücken in der Auswahl** | startet das gewählte Projekt. Das Stopp-Feld stoppt. |
| **Kurz drücken ohne Auswahl** | läuft etwas, wird gestoppt; sonst geht das zuletzt gelaufene Projekt weiter. |
| **Lang drücken (1 s) in der Auswahl** | **Korrektur**: Die Zeit seit dem letzten Wechsel gehört zum gewählten Projekt, ohne neuen Startzeitpunkt. Praktisch, wenn du vergessen hast umzuschalten. Der Ring blinkt dreimal. |
| **Lang drücken auf dem Stopp-Feld oder ohne Auswahl** | **Beenden**: Die Aufzeichnung hört ganz auf (z. B. Feierabend). Anders als bei der Pause bleiben Ring und Display aus, und in der App läuft keine Pausenuhr. Drehen und Drücken startet wieder. |
| **Ring leuchtet** | in der Farbe des laufenden Projekts, ganz oder nur in dessen Abschnitt (Einstellung **Ring-Anzeige**). Gestoppt zeigt er je nach Einstellung in der App (**Ring bei Stopp**) nichts, eine **eigene Farbe** oder **zufällige Effekte** (Regenbogen, Komet, Atmen, Funkeln, Feuer, Scanner, Farbrad), mit Zeitlimit (15 min, 1 h, 4 h oder nie); Drehen weckt ihn wieder. |
| **Nach dem Einschalten** | Ist ein WLAN eingerichtet, zeigt der Buzzer einmal für 4 s den WLAN-Stand: verbunden füllt sich der Ring grün nach Signalstärke (80 % Signal = 80 % der LEDs grün, Rest weiß), das Display zeigt „WLAN verbunden 80 %“ und den WLAN-Namen. Klappt die Verbindung nicht, leuchtet der Ring kurz rot. Drehen oder Drücken beendet die Anzeige. |
| **Display** | zeigt den Namen des laufenden Projekts, beim Drehen den des gewählten. Gestoppt steht kurz „Gestoppt“ (bzw. „Beendet“) da, dann geht es aus. Die Namen kommen aus der App. |

Korrigierst du in der App etwas, schickt sie den Stand an den Buzzer, Ring und Display zeigen also
immer, was gerade zählt. Ist das Handy nicht in der Nähe, merkt sich der Buzzer bis zu 300 Wechsel
und schickt sie beim nächsten Verbinden. Die Uhrzeit bekommt er bei jeder Verbindung vom Handy und,
wenn ein WLAN eingerichtet ist, zusätzlich per NTP aus dem Internet.

### Zwei Ebenen: Gruppe → Tätigkeit

Sobald in der App Gruppen angelegt sind (unter **Projekte**, z. B. per **Vorlage übernehmen**), hat der
Buzzer zwei Ebenen. Auf Gruppen wird nie gebucht, nur auf Tätigkeiten.

| Schritt | Ring | Display |
|---|---|---|
| **Drehen** | Gruppen als Abschnitte in ihren Farben, am Ende das graue Stopp-Feld | oben „Gruppe“, groß der Gruppenname, unten ihre Tätigkeiten |
| **Drücken** auf einer Gruppe | die Tätigkeiten dieser Gruppe, am Ende „Zurück“ (grau) | oben die Gruppe, groß die Tätigkeit, unten z. B. „2 / 4“ |
| **Drehen, Drücken** | – | bucht die Tätigkeit |
| **Drücken** auf „Zurück“ | wieder die Gruppen | |
| **Lang drücken** auf einer Tätigkeit | – | Korrektur (wie oben) |
| Stopp-Feld: **kurz** / **lang** | – | Pause / Beenden |

Läuft eine Tätigkeit, zeigt das Display oben klein die Gruppe und darunter groß die Tätigkeit; der Ring leuchtet
in ihrer Farbe. Ein weißer Punkt markiert in der Auswahl, wo gerade gebucht wird. Nach 8 s ohne Eingabe geht die
Auswahl zu. Gebucht wird als „Gruppe › Tätigkeit“; Wochenbericht und CSV zeigen Summen pro Gruppe und darunter
die Tätigkeiten (CSV mit eigenen Spalten „Gruppe“ und „Tätigkeit“). Bis zu 8 Gruppen und 24 Tätigkeiten.

## Die App

* **Heute**: laufendes Projekt mit Stoppuhr, Tagessumme mit Tagesziel, Zeitleiste und Summe je Projekt.
  Projekte lassen sich hier auch direkt starten, **stoppen (Pause)** oder **beenden** – auch ohne
  Verbindung, der Buzzer übernimmt den Stand beim nächsten Verbinden. Die Tagessumme zeigt Soll, Prozent,
  was noch offen ist und wann das Soll erreicht ist (Soll-Arbeitszeit pro Tag auf die Minute
  einstellbar unter **Projekte**, gilt Mo–Fr). Die Woche zeigt Soll und Saldo, auch pro Tag
* **Verlauf**: Tag oder Woche, einzelne Einträge korrigieren. Die Woche hat einen **Wochenbericht**:
  jedes Projekt mit seiner Summe über alle Tage und darunter, an welchen Tagen wie viel
  (z. B. „Projekt A 2:00 h – Mo 1:00 · Mi 1:00“). *Bericht teilen* schickt ihn als Text (Mail, Teams …),
  *CSV teilen* als Tabelle für Excel mit allen Einträgen und Projekt × Wochentag (Dezimalkomma).
  *Per Mail an …* öffnet mit einem Klick die Mail-App mit gespeichertem Empfänger, Betreff, Bericht als
  Text und CSV im Anhang – nur noch auf Senden tippen. Die Adresse gibst du beim ersten Mal ein.
* **Projekte**: ganz unten **Wochenbericht per Mail**: Empfänger („An“) eingeben und *Speichern*, dazu die **Mail-App** (z. B. FairEmail;
  „Jedes Mal fragen“ zeigt stattdessen die Auswahl von Android)
* **Projekte**: 2 bis 12 Projekte mit Namen und Farbe (hinzufügen, löschen), Stopp-Feld, Tagesziel
* **Buzzer**: Verbindung, Helligkeit, Ring-Anzeige (ganzer Ring oder Abschnitt), Ring bei Stopp (aus, Farbe, Effekte), Ring ausrichten, WLAN einrichten, Firmware-Update

Die App bleibt im Hintergrund verbunden (Benachrichtigung „Laufendes Projekt“) und startet nach einem
Neustart des Handys von selbst.

* **Benachrichtigung bei Buchung** (unter **Projekte**, abschaltbar): bei jedem Wechsel – Projekt,
  Pause, Beendet – eine Mitteilung, auch am Sperrbildschirm; bei laufendem Projekt mit Stoppuhr.
* **WLAN-Status** (unter **Buzzer**): zeigt, was der Buzzer gerade beim WLAN macht – verbunden mit
  Signal und IP, oder warum es nicht klappt (nicht gefunden, Passwort falsch?, Signal verloren) und
  welche gespeicherten WLANs er beim letzten Scan gesehen hat. „WLAN jetzt neu verbinden“ startet
  sofort einen neuen Versuch.
* **Bluetooth verwenden** (unter **Buzzer**): Ausgeschaltet sucht die App nie mehr per Bluetooth, auch
  nicht, wenn du Bluetooth am Handy einschaltest, und gleicht nur über WLAN ab. Zum Einrichten eines
  neuen Buzzers oder WLANs wieder einschalten (das WLAN-Passwort und der Schlüssel gehen per Bluetooth).

**Farben:** wie bei WLED – kräftige, voll gesättigte Farben (Rot FF0000, Orange FFA000, Gelb FFC800,
Grün 08FF00, Türkis 00FFC8, Blau 0000FF, Violett A000FF, Lila D800FF …), am Ring nur mit der
WLED-Gammakorrektur (2,8). Ältere Projektfarben stellt die App einmalig auf die neuen um. Unter
**Projekte** lässt sich der Farbton jedes Projekts stufenlos feinjustieren; der Ring zeigt ihn beim
Schieben live.

## Teileliste (ca. 15–20 €)

| Teil | Hinweis |
|---|---|
| ESP32-C3 SuperMini | Bluetooth LE + WLAN, USB-C |
| **OLED 0,96" 128×64, SSD1306, I²C** (4 Pins: GND VCC SCL SDA) | Platine ca. 27,5 × 28 mm. Weiß oder blau, egal. **Nicht** die 1,3"-Variante (SH1106). |
| Drehgeber **EC11 mit Taster**, 20 Rasten | **Achse 20 mm, D-Form (abgeflacht)**, Gewindehals M7 mit Mutter. 15 mm geht auch (dann `achslaenge = 15` im SCAD). Längere Achse auf 20 mm kürzen. |
| LED-Ring mit **24× WS2812B** | Außen Ø 66 mm, innen Ø 52,5 mm (Adafruit-Maß). Andere Maße: `ring_aussen`/`ring_innen` im SCAD anpassen. |
| Widerstand 330 Ω | in die Datenleitung |
| Elko 470 µF, 6,3 V oder mehr | zwischen 5V und GND am Ring, schützt die LEDs beim Einstecken |
| 3× Senkkopfschraube M3 × 8 | Boden; Blech- oder Maschinenschraube, schneidet sich ins Kunststoffloch |
| 3× selbstklebende Gummifüße Ø 8 mm | rutscht nicht |
| USB-C-Kabel und Netzteil oder PC-USB | der Buzzer hat keinen Akku |

Der Ring ist in der Firmware auf etwa 400 mA begrenzt, jeder USB-Anschluss reicht.

## Verdrahtung

![Schaltplan](docs/schaltplan.svg)

| ESP32-C3 SuperMini | Nach |
|---|---|
| **5V** | LED-Ring 5V (PWR) und Elko + |
| **GND** | LED-Ring GND, Elko −, Drehgeber **C** (mittlerer der drei Pins), ein Pin vom Taster |
| **GPIO1** → 100–330 Ω | LED-Ring **DIN** (Data In, *nicht* DOUT). Bis Firmware 1.5.0 war es GPIO10. |
| **GPIO3** | Drehgeber **A** (äußerer Pin der Dreierreihe) |
| **GPIO4** | Drehgeber **B** (anderer äußerer Pin) |
| **GPIO5** | zweiter Pin vom Taster (die Zweierreihe auf der anderen Seite) |
| **3V3** | OLED VCC |
| **GND** | OLED GND |
| **GPIO6** | OLED SDA |
| **GPIO7** | OLED SCL |

Pull-ups braucht es keine: Die Firmware schaltet sie für den Drehgeber ein, das OLED hat eigene.
Am OLED die Kabel direkt anlöten, ohne Stiftleiste. Hinter dem Modul ist nur wenig Platz.

Am Drehgeber: Auf der Seite mit drei Pins ist C der mittlere, A und B die äußeren. Ob A und B
vertauscht sind, ist egal: Die Drehrichtung lässt sich in der App umdrehen. Die zwei Pins auf der
anderen Seite sind der Taster (Reihenfolge egal), die Befestigungsbeine bleiben frei.
Beim Elko kommt Plus an 5V, die Seite mit dem Streifen an GND.

Die Firmware sendet das Datensignal mit voller Treiberstärke und kurzen „0“-Bits, damit der Ring
die 3,3 V vom ESP32 sicher liest. Sind die Farben trotzdem weißlich oder flackern sie, ist das
Signal für 5 V noch zu knapp. Dann eine Diode 1N4001–1N4007 in die 5V-Leitung zum Ring setzen
(Strich zum Ring, der Elko bleibt auf der Ring-Seite): Der Ring bekommt dann rund 4,2 V und liest
3,3 V sicher.

## Gehäuse drucken

Aus dem Release `zeitbuzzer-gehaeuse-stl.zip` laden (oder `gehaeuse/zeitbuzzer.scad` in OpenSCAD
öffnen und anpassen). Alle Teile liegen schon richtig herum, ohne Stützen, 0,2 mm, 3 Wände.

* **boden.stl** und **gehaeuse.stl** in **Schwarz** (lichtdicht)
* **lichtring.stl** in **Weiß oder Natur** (PETG streut schön), Kragen nach unten
* **knopf.stl** in Schwarz oder einer Farbe nach Wahl. Die D-Bohrung soll stramm sitzen. Ist sie zu
  locker, einen Streifen Klebeband um die Achse legen.

**Mit ASA oder ABS** (schrumpft beim Abkühlen, große flache Teile biegen sich gern hoch):

* Filamentprofil passend wählen (z. B. „Bambu ASA“), bei Glasfaser-Filament (GF/CF) nur mit gehärteter Düse
* dünn Bambu Liquid Glue oder Klebestift auf die Platte
* Druckraum vorheizen: Tür und Deckel zu, Bett auf 100 °C, 10–15 Minuten warten; während des Drucks nicht öffnen
* Brim „Nur außen“ 8 mm, Füllung 15 %, jedes Teil einzeln drucken

Fertig: Ø 82 mm, 50 mm hoch, Knopf Ø 50 mm. Vorne ist das Gehäuse abgeflacht, dort sitzt das Display.
Liegt die Anzeige nicht mittig im Fenster, `fenster_versatz` im SCAD anpassen.

## Zusammenbauen

1. **Drehgeber** von unten in den Turm des Bodens schieben, bis der Gewindehals oben herausschaut,
   Mutter drauf und festziehen. Hat dein EC11 oben eine kleine Verdrehsicherungs-Nase, abknipsen.
2. **ESP32** in den Halter legen, USB-C zur Wandöffnung, mit einem Tropfen Heißkleber fixieren.
3. **LED-Ring** mit den LEDs nach oben auf die drei Stützen kleben (Heißkleber). Die Lötpunkte auf
   der Rückseite zwischen zwei Stützen drehen.
4. Verdrahten wie oben. Die Kabel vom Drehgeber gehen durch die Fenster im Turm.
5. **OLED** von innen in die Tasche hinter dem Fenster stellen, Glas nach vorne, Anschlüsse oben.
   Es steht auf dem Boden. Mit zwei Tropfen Heißkleber an den Seiten fixieren.
6. **Lichtring** von innen mit dem Kragen nach unten in die Öffnung des Gehäuses setzen und rundum mit
   ein paar Tropfen Sekundenkleber fixieren.
7. Gehäuse aufsetzen (USB-Öffnung über der Buchse), von unten mit den drei Schrauben festziehen,
   Gummifüße in die Mulden kleben.
8. **Knopf** auf die Achse drücken, bis sie innen anstößt.

## Firmware aufspielen

Erstes Mal per USB-C:

* **Ohne Installation:** In Chrome https://espressif.github.io/esptool-js/ öffnen, verbinden,
  `zeitbuzzer-firmware-komplett.bin` aus dem Release an Adresse **0x0** flashen.
* **Mit PlatformIO:** `cd firmware && pio run -t upload`

Nach dem Einschalten läuft einmal ein Farbkreis um den Ring, das Display zeigt kurz „Zeitbuzzer“.

**Update per USB, ohne Einstellungen zu verlieren** (z. B. wenn das WLAN nicht geht): im selben
esptool-js `zeitbuzzer-firmware-usb-update.bin` an Adresse **0xe000** flashen. Projekte, Farben,
WLANs und noch nicht abgeholte Zeiten bleiben erhalten. (`…-komplett.bin` an 0x0 löscht dagegen alles.)

Später geht's ohne Aufschrauben: App → Buzzer → *Firmware-Update* →
* **Neueste Firmware einspielen**: Die App lädt `zeitbuzzer-firmware-update.bin` aus dem letzten
  GitHub-Release und spielt sie mit Fortschrittsanzeige ein. Ist der Buzzer in deinem WLAN, geht es
  darüber; sonst verbindet sich die App selbst mit seinem WLAN „Zeitbuzzer-Update“ (Android fragt
  einmal nach). Der Buzzer blinkt dabei blau und startet danach neu.
* **Datei wählen**: eine `.bin` vom Handy einspielen (z. B. eine ältere Version).
* **Im Browser**: wie bisher – der Buzzer öffnet die Update-Seite (im eigenen WLAN unter seiner IP,
  sonst WLAN „Zeitbuzzer-Update“, Passwort `zeitbuzzer`, http://192.168.4.1), dort die Datei hochladen.

## In Betrieb nehmen

1. `Zeitbuzzer-….apk` aus dem Release installieren, Bluetooth- und Benachrichtigungsrechte
   erlauben. Die App findet den Buzzer von selbst (Reiter **Buzzer** zeigt „Verbunden“).
2. **Ring ausrichten**: Beim Verschieben der Startposition zeigt der Buzzer kurz die Auswahl mit
   Projekt 1 hell. Stell es so ein, dass Projekt 1 oben beginnt. Laufen die Projekte gegen den
   Uhrzeigersinn, *Ring andersherum* einschalten. Geht Rechtsdrehen in die falsche Richtung,
   *Drehrichtung umkehren*. Springt eine Raste nur jedes zweite Mal weiter, *Doppelt empfindlich*.
3. Unter **Projekte** Namen und Farben vergeben und ein Stopp-Feld wählen. Mit der Glühbirne
   leuchtet der Abschnitt am Buzzer kurz auf. Die Namen erscheinen gleich auf dem Display.

## WLAN (optional)

Unter **Buzzer → WLAN hinzufügen** gibst du Name und Passwort eines WLANs ein (nur 2,4 GHz). Die App
schickt beides per Bluetooth an den Buzzer, das Passwort wird nur dort gespeichert. Bis zu **5 WLANs**
lassen sich speichern, z. B. Büro und Home-Office: Der Buzzer sucht im Hintergrund und verbindet sich
mit dem stärksten, das gerade erreichbar ist. Bricht die Verbindung ab, sucht er neu. Die App zeigt
die Liste, welches gerade verbunden ist (mit IP-Adresse), und pro WLAN *Passwort* ändern oder löschen.

Was es bringt:

* **Uhrzeit ohne Handy**: Der Buzzer holt sich die Zeit per NTP. Ohne WLAN kennt er sie nach dem
  Abstecken erst wieder, wenn sich das Handy verbindet. Bis dahin zählt er ab dem Einschalten und
  rechnet beim Verbinden um.
* **Updates im eigenen WLAN**: *Firmware-Update* spielt direkt über dein WLAN ein (bzw. öffnet die
  Update-Seite unter der IP des Buzzers), statt über ein eigenes Update-WLAN.

* **Abgleich ohne Bluetooth**: Ist das Handy im selben WLAN, holt die App die Wechsel auch über WLAN
  ab und schickt Einstellungen hin (Anzeige „Verbunden über WLAN“). Der Buzzer ist dort als
  `zeitbuzzer.local` erreichbar, die App findet ihn von selbst. Bluetooth hat Vorrang, wenn es
  verbunden ist. Zum allerersten Einrichten (WLAN-Daten und Zugangs-Token) braucht es Bluetooth.
  In Firmen-WLANs mit „Client-Isolation“ sehen sich Handy und Buzzer nicht – dann bleibt es bei
  Bluetooth.

## WLAN-Schnittstelle

Nur mit Kopfzeile `X-Token` (die App schickt den Token einmal per Bluetooth, Befehl `14`):

| Aufruf | Antwort |
|---|---|
| `GET /api/sync` | JSON: `aktuell`, `letztes`, `uhr`, `fw`, `wlan`, `ip`, `wlanAktiv`, `wlanListe`, `wlanStatus` (Klartext), `ereignisse` (je `[seq, zeit, projekt, art]`) |
| `POST /api/befehl` | Befehl wie über Bluetooth als Hex-Text, z. B. `03` + seq zum Bestätigen |

## Bluetooth-Protokoll

Service `7a3e1001-2f5d-4c1b-9b0e-5a7c3e9d0001`, Gerätename `Zeitbuzzer`

| Merkmal | UUID-Endung | Inhalt |
|---|---|---|
| Zustand | `…1002` read/notify | laufendes Projekt (0–11, 255 = keins), letztes Projekt, Uhr gültig, WLAN (0 aus, 1 verbindet, 2 verbunden, 3 Fehler), IP (4 Byte) |
| Ereignis | `…1003` notify | seq (u32), Unix-Zeit (u32), Projekt (u8, `FE` = Stopp), Art (u8: 0 Wechsel, 1 Korrektur, 2 Beendet) |
| Steuerung | `…1004` write | `01` Zeit setzen · `02` alle senden · `03` bis seq bestätigen · `04` 6×RGB (alt, nur Projekt 1–6) · `06` Projekt zeigen (FF = aus) · `07` Helligkeit · `08` Stopp-Feld · `09` WLAN-Update · `0B` laufendes + letztes Projekt · `0D` Ausrichtung (Start-LED, Bits: 0 Ring andersrum, 1 Drehrichtung andersrum, 2 halbe Rasten) · `0E` Projektname (u8 Projekt, UTF-8, max. 32 Byte) · `11` Projekte (u8 Anzahl 2–24, je r,g,b) · `15` Farbsättigung (ab Firmware 1.7.0 ohne Wirkung) · `14` Token für WLAN (u8 Länge, Text) · `13` Ring-Anzeige (u8 laufend ganz, u8 Auswahl ganz) · `12` Ring bei Stopp (u8 Modus 0 aus/1 Farbe/2 Effekte, u16 Minuten, 0 = immer, r, g, b) · `0F` WLAN speichern (u8 Länge + SSID, u8 Länge + Passwort; gleicher Name ändert, leere SSID = alle vergessen) · `10` WLAN vergessen (u8 Länge + SSID) · `16` WLAN jetzt neu verbinden · `17` Gruppen (u8 Anzahl 0–8, je r,g,b; 0 = eine Ebene) · `18` Gruppenname (u8 Gruppe, UTF-8) · `19` Zuordnung (u8 Anzahl Projekte, je u8 Gruppe, FF = keine) |
| Info | `…1005` read | Firmware-Version |
| WLANs | `…1006` read/notify | Text, je Zeile ein WLAN: zuerst das verbundene (leer = keins), dann alle gespeicherten |
| WLAN-Status | `…1007` read/notify | Klartext (max. 180 Byte): was der Buzzer gerade tut bzw. warum es nicht klappt (z. B. „Passwort falsch?“), Signal, IP, und welche gespeicherten WLANs der letzte Scan gesehen hat |
