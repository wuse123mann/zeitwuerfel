// Zeitbuzzer – Firmware
// ESP32-C3 SuperMini + Drehgeber EC11 mit Taster + LED-Ring mit 24x WS2812B.
// Ein timeBuzzer-Nachbau zur Zeiterfassung mit sechs Projekten und eigener Android-App.
// Vorne zeigt ein OLED (0,96", SSD1306) den Namen des laufenden Projekts.
//
// Bedienung:
//  * Drehen öffnet die Auswahl: Der Ring zeigt die Projekte (2–12, aus der App) als Abschnitte in
//    ihren Farben, das gewählte leuchtet hell, das Display zeigt den Namen.
//  * Kurz drücken in der Auswahl startet das gewählte Projekt (die Pause-Farbe stoppt).
//  * Kurz drücken ohne Auswahl: läuft etwas, wird gestoppt; sonst läuft das letzte Projekt weiter.
//  * Lang drücken (1 s) in der Auswahl korrigiert: Die Zeit seit dem letzten Wechsel gehört
//    dann zum gewählten Projekt, ohne neuen Startzeitpunkt.
//  * Lang drücken auf dem Stopp-Feld oder ohne Auswahl beendet die Aufzeichnung ganz („Beendet“):
//    keine Pause, Ring und Display bleiben aus, bis wieder ein Projekt startet.
//  * Läuft ein Projekt, leuchtet der ganze Ring in seiner Farbe und das Display zeigt den Namen.
//    Gestoppt zeigt der Ring je nach App-Einstellung nichts, eine eigene Farbe oder zufällig
//    wechselnde Effekte (mit Zeitlimit),
//    das Display zeigt kurz „Gestoppt“ und geht dann aus.
//
// Optional verbindet er sich mit einem WLAN (bis zu 5 gespeichert, z. B. Büro und Home-Office; er
// nimmt das stärkste erreichbare): Dann holt er die Uhrzeit per NTP aus dem Internet, und
// Firmware-Updates laufen über dieses WLAN. Im WLAN ist er als zeitbuzzer.local erreichbar: Die App
// gleicht dann auch ohne Bluetooth ab (HTTP mit Token, den die App einmal per Bluetooth schickt).
//
// Die Wechsel werden gespeichert, bis die App sie per Bluetooth LE abgeholt
// und bestätigt hat. Der Buzzer hängt am USB, er braucht keinen Akku und schläft nie.

#include <Arduino.h>
#include "esp_timer.h"
#include "driver/gpio.h"
#include <Preferences.h>
#include <NimBLEDevice.h>
#include <Adafruit_NeoPixel.h>
#include <U8g2lib.h>
#include <WiFi.h>
#include <WebServer.h>
#include <ESPmDNS.h>
#include <Update.h>
#include <sys/time.h>
#include "driver/rmt.h"
#include "driver/gpio.h"

#define FW_VERSION "1.8.0"

// ---------------------------------------------------------------- Pins
static const int PIN_ENC_A    = 3;
static const int PIN_ENC_B    = 4;
static const int PIN_TASTER   = 5;   // gegen GND, interner Pull-up
static const int PIN_LED_DATA = 1;   // über 100–330 Ω an DIN des Rings (bis 1.5.0: GPIO10)
static const int PIN_SDA      = 6;   // OLED
static const int PIN_SCL      = 7;

static const int NUM_LEDS  = 24;
static const int MAX_PROJ  = 24;
static int numProj = 6;           // Anzahl der Projekte, kommt aus der App
static const uint8_t KEINS = 0xFF;
static const uint8_t STOPP = 0xFE;   // im Ereignis: Zeiterfassung angehalten

// Stromgrenze für den Ring: Summe aller Farbkanäle (255 ≈ 20 mA). 5100 ≈ 400 mA.
static const uint32_t KANAL_SUMME_MAX = 5100;

// ---------------------------------------------------------------- BLE-UUIDs
#define UUID_SERVICE "7a3e1001-2f5d-4c1b-9b0e-5a7c3e9d0001"
#define UUID_STATE   "7a3e1002-2f5d-4c1b-9b0e-5a7c3e9d0001"  // read/notify: aktuell, letztes, Uhr gültig, WLAN, IP
#define UUID_EVENT   "7a3e1003-2f5d-4c1b-9b0e-5a7c3e9d0001"  // notify: seq u32, epoch u32, Projekt u8, Art u8
#define UUID_CONTROL "7a3e1004-2f5d-4c1b-9b0e-5a7c3e9d0001"  // write: Befehle
#define UUID_INFO    "7a3e1005-2f5d-4c1b-9b0e-5a7c3e9d0001"  // read: Firmware-Version
#define UUID_WLANS   "7a3e1006-2f5d-4c1b-9b0e-5a7c3e9d0001"  // read/notify: verbundenes WLAN, dann alle gespeicherten (je Zeile)
#define UUID_WLAN_ST "7a3e1007-2f5d-4c1b-9b0e-5a7c3e9d0001"  // read/notify: WLAN-Status als Text (Diagnose)

enum : uint8_t {
  CMD_SET_TIME   = 0x01,  // u32 epoch
  CMD_DUMP       = 0x02,  // alle gespeicherten Ereignisse senden
  CMD_ACK        = 0x03,  // u32 seq – alles bis inkl. seq löschen
  CMD_COLORS     = 0x04,  // 6 x (r,g,b)
  CMD_SHOW_FACE  = 0x06,  // u8 Projekt – dessen LEDs 60 s zeigen, 0xFF = Ende
  CMD_LIGHT      = 0x07,  // u8 Helligkeit
  CMD_PAUSE_FACE = 0x08,  // u8 Projekt, das als Pause gilt
  CMD_UPDATE     = 0x09,  // WLAN-Update-Modus starten
  CMD_AKTUELL    = 0x0B,  // u8 laufendes Projekt (0xFF = keins), u8 letztes Projekt, [u8 1 = beendet]
  CMD_AUSRICHT   = 0x0D,  // u8 Start-LED, u8 Bits: 0 Ring andersrum, 1 Drehrichtung andersrum, 2 halbe Rasten
  CMD_NAME       = 0x0E,  // u8 Projekt, dann der Name als UTF-8 (max. 32 Byte)
  CMD_WLAN       = 0x0F,  // u8 Länge, SSID, u8 Länge, Passwort: hinzufügen/ändern (SSID leer = alle vergessen)
  CMD_WLAN_WEG   = 0x10,  // u8 Länge, SSID: dieses WLAN vergessen
  CMD_PROJEKTE   = 0x11,  // u8 Anzahl (2–24), dann je Projekt r,g,b
  CMD_GRUPPEN    = 0x17,  // u8 Anzahl Gruppen (0 = eine Ebene), dann je Gruppe r,g,b
  CMD_GRUPPENAME = 0x18,  // u8 Gruppe, dann der Name als UTF-8 (max. 32 Byte)
  CMD_ZUORDNUNG  = 0x19,  // u8 Anzahl Projekte, dann je Projekt die Gruppe (0xFF = keine)
  CMD_TOKEN      = 0x14,  // u8 Länge, Token (max. 32) für den Zugriff über WLAN
  CMD_SAETTIGUNG = 0x15,  // (veraltet, ab 1.7.0 ohne Wirkung)
  CMD_RINGMODUS  = 0x13,  // u8 laufendes Projekt ganzer Ring (1) / nur Abschnitt (0), u8 Auswahl ganzer Ring (1) / alle Abschnitte (0)
  CMD_WLAN_NEU   = 0x16,  // WLAN jetzt neu suchen/verbinden (wenn nicht verbunden)
  CMD_EFFEKTE    = 0x12,  // u8 Modus (0 aus, 1 Farbe, 2 Effekte), u16 Minuten bis aus (0 = immer), r, g, b
};

enum : uint8_t { WLAN_AUS = 0, WLAN_VERBINDE = 1, WLAN_VERBUNDEN = 2, WLAN_FEHLER = 3 };

enum : uint8_t { ART_WECHSEL = 0, ART_KORREKTUR = 1, ART_BEENDET = 2 };

// ---------------------------------------------------------------- Ereignisse
struct __attribute__((packed)) Event {
  uint32_t seq;
  uint32_t epoch;
  uint8_t proj;
  uint8_t art;
};
static const int MAX_EVENTS = 300;
static Event events[MAX_EVENTS];
static int eventCount = 0;
static uint32_t nextSeq = 1;

// ---------------------------------------------------------------- Einstellungen
static uint8_t colors[MAX_PROJ][3] = {
  {230, 70, 70}, {60, 200, 90}, {74, 124, 240}, {240, 200, 20}, {170, 50, 220}, {140, 140, 140},
  {240, 140, 40}, {40, 200, 180}, {50, 170, 240}, {120, 80, 230}, {230, 60, 160}, {140, 210, 60}};
enum : uint8_t { PAUSE_AUS = 0, PAUSE_FARBE = 1, PAUSE_EFFEKTE = 2 };
static uint8_t pausenModus = PAUSE_EFFEKTE;
static uint8_t pausenFarbe[3] = {74, 124, 240};
static uint16_t effekteMinuten = 60;   // nach so vielen Minuten Stopp aus, 0 = immer
static uint8_t saettigung = 100;       // % Weißanteil, der von den Farben abgezogen wird
static bool laufendGanz = true;        // laufendes Projekt: ganzer Ring statt nur seines Abschnitts
static bool auswahlGanz = false;       // beim Drehen: ganzer Ring in der Farbe des gewählten Projekts
static uint8_t brightness = 120;
static uint8_t pauseProj = 5;
static bool beendet = false;      // Aufzeichnung ganz beendet (nicht nur Pause)
static uint8_t ledStart = 0;      // LED, bei der Projekt 1 beginnt
static uint8_t ausrichtBits = 0;

static uint8_t aktuell = KEINS;   // laufendes Projekt
static uint8_t letztes = KEINS;   // zuletzt gelaufenes Projekt (zum Weitermachen)

static const int MAX_NAME = 32;
static char namen[MAX_PROJ][MAX_NAME + 1];

// ---- Zwei Ebenen: Gruppe (nur zum Auswählen, darauf wird nie gebucht) → Tätigkeit
static const int MAX_GRUPPEN = 8;
static int numGruppen = 0;                      // 0 = eine Ebene wie früher
static uint8_t gruppenFarbe[MAX_GRUPPEN][3];
static char gruppenName[MAX_GRUPPEN][MAX_NAME + 1];
static uint8_t projGruppe[MAX_PROJ];            // Gruppe je Tätigkeit, 0xFF = keine (z. B. Pause)
static bool zweiEbenen() { return numGruppen > 0; }
static int gruppeVon(int p) { return (p >= 0 && p < numProj && projGruppe[p] < numGruppen) ? projGruppe[p] : -1; }

Preferences prefs;
U8G2_SSD1306_128X64_NONAME_F_HW_I2C oled(U8G2_R0, U8X8_PIN_NONE, PIN_SCL, PIN_SDA);

NimBLECharacteristic* chState = nullptr;
NimBLECharacteristic* chEvent = nullptr;
NimBLECharacteristic* chWlans = nullptr;
NimBLECharacteristic* chWlanStatus = nullptr;
static volatile bool connected = false;

struct Cmd { uint8_t len; uint8_t data[120]; };
static QueueHandle_t cmdQueue;

// ---------------------------------------------------------------- Zeit
static uint32_t nowEpoch() {
  struct timeval tv;
  gettimeofday(&tv, nullptr);
  return (uint32_t)tv.tv_sec;
}
static bool timeValid() { return nowEpoch() > 1600000000UL; }

// ---------------------------------------------------------------- WLAN
// Bis zu 5 Netze. Ohne Verbindung: im Hintergrund scannen, das stärkste bekannte nehmen,
// 20 s probieren, sonst nach 30 s neu scannen. Blockiert nie (LEDs und Knopf laufen weiter).
static const int MAX_WLANS = 5;
static char wlanSsid[MAX_WLANS][33];
static char wlanPw[MAX_WLANS][65];
static int wlanAnzahl = 0;
static uint8_t wlanZustand = WLAN_AUS;

enum WlanSchritt { W_AUS, W_SCAN_STARTEN, W_SCANNT, W_VERBINDET, W_VERBUNDEN, W_WARTEN };
static WlanSchritt wlanSchritt = W_AUS;
static uint32_t wlanSchrittSeit = 0;
static bool wlanVersucht = false;     // mindestens ein Durchlauf ohne Erfolg

static void updateStateChar(bool notify);
static void wlanListeMelden();
static void apiStarten();
static char token[33] = "";          // Zugang über WLAN (setzt die App per Bluetooth)
static WebServer api(80);            // WLAN-Schnittstelle (siehe unten)
static bool apiLaeuft = false;

static void wlanSpeichern() {
  prefs.putUChar("wn", wlanAnzahl);
  for (int i = 0; i < MAX_WLANS; i++) {
    char ks[4] = {'w', 's', (char)('0' + i), 0}, kp[4] = {'w', 'p', (char)('0' + i), 0};
    if (i < wlanAnzahl) { prefs.putString(ks, wlanSsid[i]); prefs.putString(kp, wlanPw[i]); }
    else if (prefs.isKey(ks)) { prefs.remove(ks); prefs.remove(kp); }
  }
}

static void wlanLaden() {
  wlanAnzahl = min((int)prefs.getUChar("wn", 0), MAX_WLANS);
  for (int i = 0; i < wlanAnzahl; i++) {
    char ks[4] = {'w', 's', (char)('0' + i), 0}, kp[4] = {'w', 'p', (char)('0' + i), 0};
    strlcpy(wlanSsid[i], prefs.getString(ks, "").c_str(), sizeof(wlanSsid[i]));
    strlcpy(wlanPw[i], prefs.getString(kp, "").c_str(), sizeof(wlanPw[i]));
  }
  // Firmware 1.2.0 hatte genau ein WLAN
  if (wlanAnzahl == 0 && prefs.isKey("wssid")) {
    String alt = prefs.getString("wssid", "");
    if (alt.length() > 0) {
      strlcpy(wlanSsid[0], alt.c_str(), sizeof(wlanSsid[0]));
      strlcpy(wlanPw[0], prefs.getString("wpw", "").c_str(), sizeof(wlanPw[0]));
      wlanAnzahl = 1;
    }
    prefs.remove("wssid");
    prefs.remove("wpw");
    wlanSpeichern();
  }
}

static void wlanSchrittSetzen(WlanSchritt w) { wlanSchritt = w; wlanSchrittSeit = millis(); }

// Nach dem Einschalten einmal den WLAN-Stand zeigen: Ring grün nach Signalstärke (Rest weiß),
// rot wenn keine Verbindung zustande kam. Drehen oder Drücken beendet die Anzeige.
static const uint32_t WLAN_ANZEIGE_MS = 4000;
static int8_t wlanAnzeigeProzent = -1;     // -1 keine Anzeige, -2 nicht verbunden, sonst 0–100
static uint32_t wlanAnzeigeStart = 0;
static bool wlanAnzeigeErledigt = false;
static char wlanAnzeigeName[33] = "";

static void wlanAnzeigen(bool verbunden) {
  if (wlanAnzeigeErledigt) return;          // nur beim ersten Versuch nach dem Start
  wlanAnzeigeErledigt = true;
  if (verbunden) {
    wlanAnzeigeProzent = constrain(2 * (WiFi.RSSI() + 100), 0, 100);   // −50 dBm und besser = 100 %
    strlcpy(wlanAnzeigeName, WiFi.SSID().c_str(), sizeof(wlanAnzeigeName));
  } else {
    wlanAnzeigeProzent = -2;
    wlanAnzeigeName[0] = 0;
  }
  wlanAnzeigeStart = millis();
}

static bool wlanAnzeigeAktiv(uint32_t now) {
  if (wlanAnzeigeProzent == -1) return false;
  if (now - wlanAnzeigeStart < WLAN_ANZEIGE_MS) return true;
  wlanAnzeigeProzent = -1;
  return false;
}

// ---- Diagnose für die App: was der Buzzer beim Verbinden erlebt
static volatile uint8_t wlanGrund = 0;     // letzter Trennungsgrund (ESP-IDF reason)
static int8_t wlanVersuchIndex = -1;       // welches gespeicherte WLAN gerade/zuletzt probiert wird
static bool wlanDirektVersuch = false;     // ohne Scan-Treffer probiert
static uint8_t wlanDirekt = 0;             // reihum für Direktversuche
static int wlanScanAnzahl = -1;            // Netze im letzten Scan (-1 noch keiner, -2 fehlgeschlagen)
static int16_t wlanScanRssi[MAX_WLANS];    // gespeicherte WLANs im letzten Scan (0 = nicht gefunden)
static uint8_t wlanFehlschlag = 0;         // 0 keiner, 1 nicht gefunden, 2 Verbinden fehlgeschlagen, 3 verloren
static uint32_t wlanVerbundenSeit = 0;
static bool wlanEreignisDa = false;

// Viele ESP32-C3 SuperMini haben eine schlecht angepasste Antenne: Mit voller Sendeleistung
// (19,5 dBm) verbinden sie kaum und ihr eigenes WLAN ist nicht zu sehen. 8,5 dBm ist der
// bewährte Wert dagegen (reicht im selben Raum bzw. ein, zwei Räume weiter gut).
static void sendeleistung() { WiFi.setTxPower(WIFI_POWER_8_5dBm); }

static void wlanStarten() {
  if (!wlanEreignisDa) {
    WiFi.onEvent([](WiFiEvent_t, WiFiEventInfo_t info) { wlanGrund = info.wifi_sta_disconnected.reason; },
                 ARDUINO_EVENT_WIFI_STA_DISCONNECTED);
    wlanEreignisDa = true;
  }
  WiFi.persistent(false);
  WiFi.setAutoReconnect(false);
  WiFi.disconnect(true);
  wlanVersucht = false;
  if (wlanAnzahl == 0) {
    WiFi.mode(WIFI_OFF);
    wlanZustand = WLAN_AUS;
    wlanSchrittSetzen(W_AUS);
    return;
  }
  WiFi.setHostname("zeitbuzzer");
  WiFi.mode(WIFI_STA);
  sendeleistung();
  configTime(0, 0, "pool.ntp.org", "time.google.com");  // Unix-Zeit (UTC), die App rechnet in Ortszeit um
  wlanZustand = WLAN_VERBINDE;
  wlanSchrittSetzen(W_SCAN_STARTEN);
}

static String wlanGrundText(uint8_t g) {
  switch (g) {
    case 0: return "";
    case 2: case 15: case 202: case 204: return "Passwort falsch?";
    case 201: return "nicht in Reichweite";
    case 200: return "Signal verloren";
    case 203: return "Router lehnt ab";
    case 8: return "vom Router getrennt";
    default: return String("Fehler ") + g;
  }
}

static int rssiProzent(int r) { return constrain(2 * (r + 100), 0, 100); }

// Kurzer Klartext (max. ~180 Byte, passt in eine Bluetooth-Nachricht)
static String wlanStatusBauen() {
  uint32_t now = millis();
  String t;
  String ssid = wlanVersuchIndex >= 0 && wlanVersuchIndex < wlanAnzahl ? String(wlanSsid[wlanVersuchIndex]) : String("");
  switch (wlanSchritt) {
    case W_AUS:
      return "Kein WLAN gespeichert";
    case W_SCAN_STARTEN:
    case W_SCANNT:
      t = "Suche WLANs …";
      break;
    case W_VERBINDET:
      t = "Verbinde mit " + ssid + (wlanDirektVersuch ? " (im Scan nicht gesehen)" : "") + " …";
      break;
    case W_VERBUNDEN: {
      int r = WiFi.RSSI();
      t = "Verbunden mit " + WiFi.SSID() + ", Signal " + rssiProzent(r) + " % (" + r + " dBm), IP " +
          WiFi.localIP().toString() + ", seit " + (now - wlanVerbundenSeit) / 60000 + " min";
      return t;
    }
    case W_WARTEN: {
      if (wlanFehlschlag == 1) t = ssid + " nicht gefunden";
      else if (wlanFehlschlag == 2) t = ssid + ": Verbindung fehlgeschlagen";
      else t = "Verbindung verloren";
      String g = wlanGrundText(wlanGrund);
      if (g.length() && wlanFehlschlag != 1) t += " (" + g + ")";
      int rest = max(0, (int)(30000 - (now - wlanSchrittSeit)) / 1000);
      t += ". Neuer Versuch in " + String(rest / 5 * 5 + 5) + " s";
      break;
    }
  }
  if (wlanScanAnzahl == -2) t += "\nScan fehlgeschlagen";
  else if (wlanScanAnzahl >= 0) {
    t += "\nScan: " + String(wlanScanAnzahl) + " Netze";
    for (int i = 0; i < wlanAnzahl; i++) {
      t += "\n" + String(wlanSsid[i]) + ": ";
      if (wlanScanRssi[i]) { t += rssiProzent(wlanScanRssi[i]); t += " %"; }
      else t += "nicht gesehen";
    }
  }
  if (t.length() > 180) {                    // an einer UTF-8-Grenze kürzen
    int n = 180;
    while (n > 0 && (t[n] & 0xC0) == 0x80) n--;
    t = t.substring(0, n);
  }
  return t;
}

static String wlanStatusZuletzt;
static void wlanStatusMelden() {
  static uint32_t zuletzt = 0;
  if (millis() - zuletzt < 2000) return;
  zuletzt = millis();
  String t = wlanStatusBauen();
  if (t == wlanStatusZuletzt) return;
  wlanStatusZuletzt = t;
  if (!chWlanStatus) return;
  chWlanStatus->setValue((uint8_t*)t.c_str(), t.length());
  if (connected) chWlanStatus->notify();
}

static void wlanPruefen() {
  wlanStatusMelden();
  uint32_t dauer = millis() - wlanSchrittSeit;
  switch (wlanSchritt) {
    case W_AUS:
      return;
    case W_SCAN_STARTEN:
      WiFi.scanNetworks(true);  // asynchron
      wlanSchrittSetzen(W_SCANNT);
      break;
    case W_SCANNT: {
      int n = WiFi.scanComplete();
      if (n == WIFI_SCAN_RUNNING && dauer < 15000) break;
      int beste = -1, besteRssi = -1000;
      for (int k = 0; k < n; k++) {
        String ssid = WiFi.SSID(k);
        for (int i = 0; i < wlanAnzahl; i++) {
          if (ssid == wlanSsid[i] && WiFi.RSSI(k) > besteRssi) { beste = i; besteRssi = WiFi.RSSI(k); }
        }
      }
      wlanScanAnzahl = n >= 0 ? n : -2;
      if (n < 0) WiFi.scanDelete();
      if (wlanAnzahl == 0) { wlanSchrittSetzen(W_AUS); break; }
      for (int i = 0; i < wlanAnzahl; i++) {
        wlanScanRssi[i] = 0;
        for (int k = 0; k < n; k++)
          if (WiFi.SSID(k) == wlanSsid[i] && (wlanScanRssi[i] == 0 || WiFi.RSSI(k) > wlanScanRssi[i])) wlanScanRssi[i] = WiFi.RSSI(k);
      }
      WiFi.scanDelete();
      // Nichts gefunden (versteckt, Scan gestört durch Bluetooth …): trotzdem reihum direkt probieren
      wlanDirektVersuch = beste < 0;
      if (beste < 0) beste = wlanDirekt++ % wlanAnzahl;
      wlanVersuchIndex = beste;
      wlanGrund = 0;
      WiFi.begin(wlanSsid[beste], wlanPw[beste]);
      sendeleistung();
      wlanSchrittSetzen(W_VERBINDET);
      break;
    }
    case W_VERBINDET:
      if (WiFi.status() == WL_CONNECTED) {
        wlanSchrittSetzen(W_VERBUNDEN);
        wlanVersucht = false;
        wlanFehlschlag = 0;
        wlanVerbundenSeit = millis();
        wlanAnzeigen(true);
        wlanListeMelden();
        apiStarten();
      } else if (dauer > 20000 || (dauer > 3000 && (WiFi.status() == WL_CONNECT_FAILED || WiFi.status() == WL_NO_SSID_AVAIL))) {
        wlanFehlschlag = (WiFi.status() == WL_NO_SSID_AVAIL || wlanGrund == 201) ? 1 : 2;
        WiFi.disconnect();
        wlanVersucht = true;
        wlanAnzeigen(false);
        wlanSchrittSetzen(W_WARTEN);
      }
      break;
    case W_VERBUNDEN:
      if (WiFi.status() != WL_CONNECTED) {
        wlanFehlschlag = 3;
        WiFi.disconnect();
        wlanListeMelden();
        wlanSchrittSetzen(W_SCAN_STARTEN);
      }
      break;
    case W_WARTEN:
      if (dauer > 30000) wlanSchrittSetzen(W_SCAN_STARTEN);
      break;
  }
  uint8_t neu = wlanSchritt == W_VERBUNDEN ? WLAN_VERBUNDEN : (wlanVersucht ? WLAN_FEHLER : WLAN_VERBINDE);
  if (neu != wlanZustand) {
    wlanZustand = neu;
    updateStateChar(true);
  }
}

// ---------------------------------------------------------------- Speicher
static void saveEvents() {
  prefs.putBytes("ev", events, sizeof(Event) * eventCount);
  prefs.putUInt("evn", eventCount);
  prefs.putUInt("seq", nextSeq);
}

static void saveLauf() {
  prefs.putUChar("akt", aktuell);
  prefs.putUChar("let", letztes);
  prefs.putBool("end", beendet);
}

static void loadAll() {
  prefs.begin("buzzer", false);
  eventCount = prefs.getUInt("evn", 0);
  if (eventCount > MAX_EVENTS) eventCount = 0;
  if (eventCount > 0) prefs.getBytes("ev", events, sizeof(Event) * eventCount);
  nextSeq = prefs.getUInt("seq", 1);
  if (prefs.isKey("col")) prefs.getBytes("col", colors, sizeof(colors));
  brightness = prefs.getUChar("bri", brightness);
  pauseProj = prefs.getUChar("pause", pauseProj);
  ledStart = prefs.getUChar("start", ledStart) % NUM_LEDS;
  ausrichtBits = prefs.getUChar("bits", ausrichtBits);
  wlanLaden();
  aktuell = prefs.getUChar("akt", KEINS);
  beendet = prefs.getBool("end", false);
  letztes = prefs.getUChar("let", KEINS);
  numProj = constrain(prefs.getUChar("np", 6), 2, MAX_PROJ);
  pausenModus = prefs.getUChar("pmod", prefs.getBool("eff", true) ? PAUSE_EFFEKTE : PAUSE_AUS);
  if (prefs.isKey("pfar")) prefs.getBytes("pfar", pausenFarbe, 3);
  effekteMinuten = prefs.getUShort("effmin", 60);
  laufendGanz = prefs.getBool("lganz", true);
  saettigung = min((int)prefs.getUChar("satt", 100), 100);
  strlcpy(token, prefs.getString("tok", "").c_str(), sizeof(token));
  auswahlGanz = prefs.getBool("aganz", false);
  if (aktuell >= numProj) aktuell = KEINS;
  if (letztes >= numProj) letztes = KEINS;
  for (int i = 0; i < MAX_PROJ; i++) {
    char key[4] = {'n', (char)('0' + i), 0};
    String n = prefs.getString(key, "");
    if (n.length() == 0) n = String("Projekt ") + (i + 1);
    strlcpy(namen[i], n.c_str(), sizeof(namen[i]));
  }
  numGruppen = min((int)prefs.getUChar("ng", 0), MAX_GRUPPEN);
  if (prefs.isKey("gcol")) prefs.getBytes("gcol", gruppenFarbe, sizeof(gruppenFarbe));
  memset(projGruppe, 0xFF, sizeof(projGruppe));
  if (prefs.isKey("gzu")) prefs.getBytes("gzu", projGruppe, sizeof(projGruppe));
  for (int g = 0; g < MAX_GRUPPEN; g++) {
    char key[4] = {'g', (char)('0' + g), 0};
    String n = prefs.getString(key, "");
    if (n.length() == 0) n = String("Gruppe ") + (g + 1);
    strlcpy(gruppenName[g], n.c_str(), sizeof(gruppenName[g]));
  }
}

// ---------------------------------------------------------------- Drehgeber
// Abtasten statt Interrupts: Ein Zeitgeber liest die beiden Pins 2000-mal pro Sekunde und schickt
// sie durch eine feste Zustandstabelle (Verfahren von Ben Buxton). Gezählt wird erst, wenn eine
// ganze Raste vollständig und in der richtigen Reihenfolge durchlaufen ist. Prellen springt nur
// zwischen Nachbarzuständen hin und her und zählt nie; nichts muss gelernt werden.
// Vorher (Interrupts + Nachlernen der Ruhelage) ging gelegentlich ein Klick verloren.
static const uint8_t ENC_RECHTS = 0x10, ENC_LINKS = 0x20;
// Volle Schritte: 4 Wechsel pro Raste (übliche EC11, Ruhe bei 11)
static const uint8_t ENC_VOLL[7][4] = {
  {0x0, 0x2, 0x4, 0x0},               // Start
  {0x3, 0x0, 0x1, 0x0 | ENC_RECHTS},  // rechts: Ende
  {0x3, 0x2, 0x0, 0x0},               // rechts: Anfang
  {0x3, 0x2, 0x1, 0x0},               // rechts: Mitte
  {0x6, 0x0, 0x4, 0x0},               // links: Anfang
  {0x6, 0x5, 0x0, 0x0 | ENC_LINKS},   // links: Ende
  {0x6, 0x5, 0x4, 0x0},               // links: Mitte
};
// Halbe Schritte: 2 Wechsel pro Raste (Ruhe bei 11 und bei 00)
static const uint8_t ENC_HALB[6][4] = {
  {0x3, 0x2, 0x1, 0x0},               // Ruhe 11
  {0x3 | ENC_LINKS, 0x0, 0x1, 0x0},   // links von 11
  {0x3 | ENC_RECHTS, 0x2, 0x0, 0x0},  // rechts von 11
  {0x3, 0x5, 0x4, 0x0},               // Ruhe 00
  {0x3, 0x3, 0x4, 0x0 | ENC_RECHTS},  // rechts von 00
  {0x3, 0x5, 0x3, 0x0 | ENC_LINKS},   // links von 00
};
static volatile uint8_t encZustand = 0;
static volatile int16_t encGezaehlt = 0;  // ganze Rasten, noch nicht abgeholt
static bool encHalbZuletzt = false;
static portMUX_TYPE encMux = portMUX_INITIALIZER_UNLOCKED;
static esp_timer_handle_t encTimer = nullptr;

static void encAbtasten(void*) {
  uint8_t s = (gpio_get_level((gpio_num_t)PIN_ENC_A) << 1) | gpio_get_level((gpio_num_t)PIN_ENC_B);
  bool halbe = ausrichtBits & 4;
  portENTER_CRITICAL(&encMux);
  if (halbe != encHalbZuletzt) { encZustand = 0; encHalbZuletzt = halbe; }
  uint8_t z = encZustand & 0x0F;
  if (halbe) encZustand = ENC_HALB[z < 6 ? z : 0][s];
  else encZustand = ENC_VOLL[z < 7 ? z : 0][s];
  uint8_t r = encZustand & 0x30;
  if (r == ENC_RECHTS) encGezaehlt++;
  else if (r == ENC_LINKS) encGezaehlt--;
  portEXIT_CRITICAL(&encMux);
}

static void encStarten() {
  esp_timer_create_args_t a = {};
  a.callback = encAbtasten;
  a.name = "drehgeber";
  esp_timer_create(&a, &encTimer);
  esp_timer_start_periodic(encTimer, 500);  // alle 0,5 ms
}

// Ganze Rasten seit dem letzten Aufruf
static int encRasten() {
  portENTER_CRITICAL(&encMux);
  int r = encGezaehlt;
  encGezaehlt = 0;
  portEXIT_CRITICAL(&encMux);
  return (ausrichtBits & 2) ? -r : r;
}

// ---------------------------------------------------------------- Taster
static const uint32_t LANG_MS = 1000;
static bool tasteStabil = false, tasteRoh = false;
static uint32_t tasteWechsel = 0, tasteSeit = 0;
static bool langAusgeloest = false;

enum TastenEreignis { T_NICHTS, T_KURZ, T_LANG };

static TastenEreignis tasterLesen() {
  uint32_t now = millis();
  bool roh = digitalRead(PIN_TASTER) == LOW;
  if (roh != tasteRoh) { tasteRoh = roh; tasteWechsel = now; }
  if (roh != tasteStabil && now - tasteWechsel >= 25) {
    tasteStabil = roh;
    if (roh) { tasteSeit = now; langAusgeloest = false; }
    else if (!langAusgeloest) return T_KURZ;
  }
  if (tasteStabil && !langAusgeloest && now - tasteSeit >= LANG_MS) {
    langAusgeloest = true;
    return T_LANG;
  }
  return T_NICHTS;
}

// ---------------------------------------------------------------- LED-Ring
static uint8_t px[NUM_LEDS][3];
static uint8_t pxAlt[NUM_LEDS][3];

static int ledIndex(int i) {  // logische Position 0..23 im Uhrzeigersinn → LED am Ring
  int k = (ausrichtBits & 1) ? -i : i;
  return ((ledStart + k) % NUM_LEDS + NUM_LEDS) % NUM_LEDS;
}

// Farben wie bei WLED: Die App schickt kräftige, voll gesättigte Farben (z. B. FF0000, 8000FF),
// und hier wird nur die Gammakorrektur von WLED (2,8) angewandt – keine weiteren Korrekturen.
// Ohne Gamma wirken kleine Anteile viel zu hell (Farben werden weißlich).
static uint8_t gamma28[256];
static bool gammaBereit = false;

static void setzen(int pos, const uint8_t* c, int level) {  // level 0..255
  if (!gammaBereit) {
    for (int i = 0; i < 256; i++) gamma28[i] = (uint8_t)(powf(i / 255.0f, 2.8f) * 255.0f + 0.5f);
    gammaBereit = true;
  }
  uint8_t* p = px[ledIndex(pos)];
  int l = level * brightness / 255;
  for (int k = 0; k < 3; k++) p[k] = gamma28[c[k]] * l / 255;
}

// Die 24 LEDs werden gleichmäßig auf die Projekte verteilt (bei 6: je 4, bei 12: je 2)
static int projVonLed(int i) { return i * numProj / NUM_LEDS; }
static int ersteLed(int proj) { return (proj * NUM_LEDS + numProj - 1) / numProj; }
static int mitteLed(int proj) { return (proj * NUM_LEDS * 2 + NUM_LEDS) / (2 * numProj); }

static void projektSetzen(int proj, int level) {
  for (int i = 0; i < NUM_LEDS; i++) if (projVonLed(i) == proj) setzen(i, colors[proj], level);
}

static void ringFuellen(const uint8_t* c, int level) {
  for (int i = 0; i < NUM_LEDS; i++) setzen(i, c, level);
}

// Laufendes Projekt: ganzer Ring oder nur sein Abschnitt (Einstellung in der App)
static void laufendSetzen(int proj, const uint8_t* c, int level) {
  if (laufendGanz || zweiEbenen() || proj < 0 || proj >= numProj) ringFuellen(c, level);
  else for (int i = 0; i < NUM_LEDS; i++) if (projVonLed(i) == proj) setzen(i, c, level);
}

// ---------------------------------------------------------------- Ring-Ausgabe (eigener RMT-Treiber)
// Statt der Bibliothek: Der Datenpin treibt mit voller Stärke (steilere Flanken), und die „0“-Bits
// sind mit 300 ns kürzer als üblich (400 ns). Beides hilft, wenn der Ring mit 5 V läuft und die
// 3,3 V vom ESP32 nur knapp als „an“ erkennt – sonst liest er Nullen als Einsen, und alle Farben
// werden weißlich. Takt 40 MHz = 25 ns pro Schritt; alles innerhalb der WS2812B-Toleranz.
static const rmt_channel_t LED_KANAL = RMT_CHANNEL_0;
static const uint16_t T0H = 12, T0L = 36;   //  300 ns an,  900 ns aus
static const uint16_t T1H = 32, T1L = 18;   //  800 ns an,  450 ns aus
static rmt_item32_t ledBits[NUM_LEDS * 24];

static void ledsStarten() {
  rmt_config_t cfg = RMT_DEFAULT_CONFIG_TX((gpio_num_t)PIN_LED_DATA, LED_KANAL);
  cfg.clk_div = 2;            // 80 MHz / 2 = 40 MHz
  cfg.mem_block_num = 2;
  cfg.tx_config.idle_output_en = true;
  cfg.tx_config.idle_level = RMT_IDLE_LEVEL_LOW;
  rmt_config(&cfg);
  rmt_driver_install(LED_KANAL, 0, 0);
  gpio_set_drive_capability((gpio_num_t)PIN_LED_DATA, GPIO_DRIVE_CAP_3);
}

static void ledsSenden() {
  int k = 0;
  for (int i = 0; i < NUM_LEDS; i++) {
    const uint8_t grb[3] = {px[i][1], px[i][0], px[i][2]};   // WS2812B: Grün, Rot, Blau
    for (int b = 0; b < 3; b++) {
      for (int bit = 7; bit >= 0; bit--) {
        bool eins = grb[b] & (1 << bit);
        ledBits[k].level0 = 1;
        ledBits[k].duration0 = eins ? T1H : T0H;
        ledBits[k].level1 = 0;
        ledBits[k].duration1 = eins ? T1L : T0L;
        k++;
      }
    }
  }
  rmt_write_items(LED_KANAL, ledBits, k, true);
}

static void ausgeben() {
  uint32_t summe = 0;
  for (int i = 0; i < NUM_LEDS; i++) summe += px[i][0] + px[i][1] + px[i][2];
  if (summe > KANAL_SUMME_MAX) {
    for (int i = 0; i < NUM_LEDS; i++)
      for (int k = 0; k < 3; k++) px[i][k] = px[i][k] * KANAL_SUMME_MAX / summe;
  }
  if (memcmp(px, pxAlt, sizeof(px)) == 0) return;
  memcpy(pxAlt, px, sizeof(px));
  ledsSenden();
}

// ---------------------------------------------------------------- Anzeige-Zustand
enum Modus { ANZEIGE, AUSWAHL, AUSWAHL_GRUPPE };
static Modus modus = ANZEIGE;
static int auswahl = 0;
static uint32_t auswahlBis = 0;
static const uint32_t AUSWAHL_MS = 8000;

// Zwei Ebenen: erst Gruppe (+ Stopp-Feld am Ende), dann Tätigkeit (+ „Zurück“ am Ende)
static int auswahlGruppe = 0;     // numGruppen = Stopp-Feld
static int tListe[MAX_PROJ];      // Tätigkeiten der gewählten Gruppe
static int tAnzahl = 0;
static int tPos = 0;              // tAnzahl = „Zurück“

static void tListeBauen(int g) {
  tAnzahl = 0;
  for (int i = 0; i < numProj; i++) if (projGruppe[i] == g && i != pauseProj) tListe[tAnzahl++] = i;
}

static void gruppenAuswahlOeffnen(uint32_t now) {
  modus = AUSWAHL_GRUPPE;
  int g = gruppeVon(aktuell != KEINS ? aktuell : letztes);
  auswahlGruppe = g >= 0 ? g : 0;
  auswahlBis = now + AUSWAHL_MS;
}

static void taetigkeitAuswahlOeffnen(int g, uint32_t now) {
  modus = AUSWAHL;
  tListeBauen(g);
  tPos = 0;
  for (int k = 0; k < tAnzahl; k++) if (tListe[k] == aktuell) tPos = k;
  if (tPos < tAnzahl) auswahl = tListe[tPos];
  auswahlBis = now + AUSWAHL_MS;
}

// n gleich große Abschnitte in den Farben f; sel hell, Rest gedimmt, markiert mit weißem Punkt
static void abschnitteZeichnen(int n, const uint8_t* const* f, int sel, int markiert) {
  for (int i = 0; i < NUM_LEDS; i++) {
    int a = i * n / NUM_LEDS;
    setzen(i, f[a], a == sel ? 255 : 28);
  }
  if (markiert >= 0 && markiert != sel) {
    static const uint8_t weiss[3] = {255, 255, 255};
    setzen((markiert * NUM_LEDS * 2 + NUM_LEDS) / (2 * n), weiss, 70);
  }
}

enum Effekt { E_KEINER, E_START, E_STOPP, E_KORREKTUR, E_HALLO };
static Effekt effekt = E_HALLO;
static uint32_t effektStart = 0;
static uint8_t effektFarbe[3] = {0, 0, 0};
static int effektProj = 0;

static int zeigeProj = -1;       // von der App: Projekt zeigen (Projekte-Seite, Kalibrieren)
static uint32_t zeigeBis = 0;
static uint32_t letzteLokaleAktion = 0;

static void effektStarten(Effekt e, int proj) {
  effekt = e;
  effektStart = millis();
  effektProj = proj;
  if (proj >= 0 && proj < numProj) memcpy(effektFarbe, colors[proj], 3);
}

// ---------------------------------------------------------------- Effekte im Stopp
// Solange nichts läuft, wechseln am Ring zufällig Effekte (alle 40 s ein anderer).
static uint32_t gestopptMs = 0;      // seit wann gestoppt (0 = läuft)
static int schonerNr = -1;
static uint32_t schonerSeit = 0;
static uint8_t glanz[NUM_LEDS];      // Funkeln/Feuer: Helligkeit je LED
static uint8_t glanzFarbe[NUM_LEDS];
static uint32_t schonerTakt = 0;
static const int NUM_SCHONER = 7;

static void hsv(uint16_t h, uint8_t* rgb) {
  uint32_t c = Adafruit_NeoPixel::ColorHSV(h, 255, 255);
  rgb[0] = c >> 16; rgb[1] = c >> 8; rgb[2] = c;
}

static bool schonerAktiv(uint32_t now) {
  if (pausenModus == PAUSE_AUS || beendet || aktuell != KEINS || modus != ANZEIGE || zeigeProj >= 0) return false;
  if (gestopptMs == 0) gestopptMs = now;
  uint32_t seit = now - gestopptMs;
  if (seit < 3000) return false;                                     // erst nach dem Ausblenden
  if (effekteMinuten > 0 && seit > (uint32_t)effekteMinuten * 60000UL) return false;
  return true;
}

static void schonerZeichnen(uint32_t now) {
  if (schonerNr < 0 || now - schonerSeit > 40000) {
    int neu;
    do { neu = esp_random() % NUM_SCHONER; } while (neu == schonerNr);
    schonerNr = neu;
    schonerSeit = now;
    memset(glanz, 0, sizeof(glanz));
  }
  uint32_t t = now - schonerSeit;
  int lvl = 150 * min((uint32_t)1000, t) / 1000;   // 1 s einblenden, gedämpft
  uint8_t c[3];
  switch (schonerNr) {
    case 0:  // Regenbogen, der sich dreht
      for (int i = 0; i < NUM_LEDS; i++) { hsv(i * 65536 / NUM_LEDS + t * 12, c); setzen(i, c, lvl); }
      break;
    case 1: {  // Komet mit Schweif, jede Runde in der nächsten Projektfarbe
      int kopf = (t / 55) % NUM_LEDS;
      const uint8_t* f = colors[(t / (55 * NUM_LEDS)) % numProj];
      for (int k = 0; k < 9; k++) setzen(kopf - k, f, lvl * (9 - k) * (9 - k) / 81);
      break;
    }
    case 2: {  // Atmen, jeder Atemzug in einer anderen Projektfarbe
      uint32_t periode = 4000;
      float x = (float)(t % periode) / periode;
      float a = 0.5f - 0.5f * cosf(x * 6.2832f);
      ringFuellen(colors[(t / periode) % numProj], (int)(lvl * a * a));
      break;
    }
    case 3:    // Funkeln in den Projektfarben
    case 4: {  // Feuer
      bool feuer = schonerNr == 4;
      if (now - schonerTakt >= 40) {
        schonerTakt = now;
        for (int i = 0; i < NUM_LEDS; i++) glanz[i] = glanz[i] > 14 ? glanz[i] - 14 : 0;
        if (feuer) {
          for (int i = 0; i < NUM_LEDS; i++) {
            glanz[i] = max((int)glanz[i], 120 + (int)(esp_random() % 136));
            glanzFarbe[i] = 20 + esp_random() % 60;   // Grünanteil: rot bis orange
          }
        } else if (esp_random() % 3 == 0) {
          int i = esp_random() % NUM_LEDS;
          glanz[i] = 255;
          glanzFarbe[i] = esp_random() % numProj;
        }
      }
      for (int i = 0; i < NUM_LEDS; i++) {
        if (feuer) { uint8_t f[3] = {255, glanzFarbe[i], 0}; setzen(i, f, lvl * glanz[i] / 255); }
        else setzen(i, colors[glanzFarbe[i] % numProj], lvl * glanz[i] / 255);
      }
      break;
    }
    case 5: {  // Scanner: zwei Punkte laufen gegeneinander
      int p = (t / 70) % (2 * NUM_LEDS - 2);
      int pos = p < NUM_LEDS ? p : 2 * NUM_LEDS - 2 - p;
      for (int k = 0; k < 4; k++) {
        setzen(pos - k, colors[0], lvl * (4 - k) / 4);
        setzen(NUM_LEDS - 1 - pos + k, colors[numProj > 1 ? 1 : 0], lvl * (4 - k) / 4);
      }
      break;
    }
    default: {  // Farbrad: alle Projektfarben drehen sich langsam
      int verschub = t / 150;
      for (int i = 0; i < NUM_LEDS; i++) setzen(i, colors[projVonLed((i + verschub) % NUM_LEDS)], lvl);
      break;
    }
  }
}

static void zeichnen() {
  uint32_t now = millis();
  memset(px, 0, sizeof(px));

  if (zeigeProj >= 0) {
    if (now < zeigeBis) {
      if (zweiEbenen()) ringFuellen(colors[zeigeProj], 255);
      else projektSetzen(zeigeProj, 255);
      ausgeben();
      return;
    }
    zeigeProj = -1;
  }

  if (zweiEbenen() && modus == AUSWAHL_GRUPPE) {
    const uint8_t* f[MAX_GRUPPEN + 1];
    for (int g = 0; g < numGruppen; g++) f[g] = gruppenFarbe[g];
    f[numGruppen] = colors[pauseProj];
    if (auswahlGanz) ringFuellen(f[min(auswahlGruppe, numGruppen)], 255);
    else abschnitteZeichnen(numGruppen + 1, f, auswahlGruppe, gruppeVon(aktuell));
    ausgeben();
    return;
  }
  if (zweiEbenen() && modus == AUSWAHL) {
    static const uint8_t zurueck[3] = {140, 140, 140};
    const uint8_t* f[MAX_PROJ + 1];
    int markiert = -1;
    for (int k = 0; k < tAnzahl; k++) {
      f[k] = colors[tListe[k]];
      if (tListe[k] == aktuell) markiert = k;
    }
    f[tAnzahl] = zurueck;
    if (auswahlGanz) ringFuellen(f[min(tPos, tAnzahl)], 255);
    else abschnitteZeichnen(tAnzahl + 1, f, tPos, markiert);
    ausgeben();
    return;
  }
  if (modus == AUSWAHL && auswahlGanz) {
    ringFuellen(colors[auswahl], 255);
    ausgeben();
    return;
  }
  if (modus == AUSWAHL) {
    for (int p = 0; p < numProj; p++) projektSetzen(p, p == auswahl ? 255 : 28);
    // laufendes Projekt mit einem hellen Punkt in der Mitte seines Abschnitts markieren
    if (aktuell != KEINS && aktuell != auswahl) {
      static const uint8_t weiss[3] = {255, 255, 255};
      setzen(mitteLed(aktuell), weiss, 70);
    }
    ausgeben();
    return;
  }

  if (wlanAnzeigeAktiv(now)) {
    uint32_t w = now - wlanAnzeigeStart;
    if (wlanAnzeigeProzent == -2) {           // keine Verbindung: rot, am Ende ausblenden
      static const uint8_t rot[3] = {255, 0, 0};
      int lv = w < 3000 ? 160 : 160 * (WLAN_ANZEIGE_MS - w) / 1000;
      ringFuellen(rot, lv);
    } else {                                  // Signal: grün im Uhrzeigersinn auffüllen, Rest weiß
      static const uint8_t gruen[3] = {0, 255, 0};
      static const uint8_t weiss[3] = {255, 255, 255};
      int n = (wlanAnzeigeProzent * NUM_LEDS + 50) / 100;
      int bis = w < 800 ? w * NUM_LEDS / 800 : NUM_LEDS;
      for (int i = 0; i < NUM_LEDS && i < bis; i++) setzen(i, i < n ? gruen : weiss, i < n ? 255 : 60);
    }
    ausgeben();
    return;
  }

  uint32_t t = now - effektStart;
  switch (effekt) {
    case E_HALLO: {  // nach dem Einschalten einmal reihum alle Projektfarben
      if (t < 900) {
        int bis = t * NUM_LEDS / 900;
        for (int i = 0; i <= bis && i < NUM_LEDS; i++) setzen(i, colors[projVonLed(i)], 200);
        ausgeben();
        return;
      }
      break;
    }
    case E_START: {  // im Uhrzeigersinn auffüllen (ganzer Ring oder nur der Abschnitt)
      if (t < 450) {
        int ab = ersteLed(effektProj);
        int laenge = laufendGanz ? NUM_LEDS : ersteLed(effektProj + 1) - ab;
        int bis = t * laenge / 450;
        for (int i = 0; i <= bis && i < laenge; i++) setzen(ab + i, effektFarbe, 255);
        ausgeben();
        return;
      }
      break;
    }
    case E_STOPP: {  // ausblenden
      if (t < 700) { laufendSetzen(effektProj, effektFarbe, 255 - t * 255 / 700); ausgeben(); return; }
      break;
    }
    case E_KORREKTUR: {  // dreimal blinken
      if (t < 900) {
        if ((t / 150) % 2 == 0) laufendSetzen(effektProj, effektFarbe, 255);
        ausgeben();
        return;
      }
      break;
    }
    default: break;
  }
  effekt = E_KEINER;

  if (aktuell != KEINS) {
    laufendSetzen(aktuell, colors[aktuell], 255);
    gestopptMs = 0;
  } else if (schonerAktiv(now)) {
    if (pausenModus == PAUSE_FARBE) {
      uint32_t seit = now - gestopptMs - 3000;          // sanft einblenden
      ringFuellen(pausenFarbe, 150 * min((uint32_t)1000, seit) / 1000);
    } else {
      schonerZeichnen(now);
    }
  } else {
    schonerNr = -1;
  }
  ausgeben();
}

// ---------------------------------------------------------------- Display
// Zeigt den Namen des laufenden Projekts, beim Drehen den des gewählten. Gestoppt geht es
// nach 20 s aus. Gegen Einbrennen wandert der Inhalt jede Minute ein paar Pixel.
static const uint8_t* const SCHRIFTEN[] = {
  u8g2_font_helvB18_tf, u8g2_font_helvB14_tf, u8g2_font_helvB12_tf, u8g2_font_helvB10_tf};
static const int NUM_SCHRIFTEN = sizeof(SCHRIFTEN) / sizeof(SCHRIFTEN[0]);
static const int OLED_B = 128, OLED_H = 64;
static const int RAND = 4;                       // Platz für das Wandern
static bool oledDa = false;
static bool oledAn = true;
static uint32_t gestopptSeit = 0;
static uint32_t oledSignatur = 0;

static uint32_t fnv(uint32_t h, const char* s) {
  while (*s) { h ^= (uint8_t)*s++; h *= 16777619UL; }
  return h;
}

// Text mittig zeichnen, in der größten Schrift, die passt; sonst zweizeilig, sonst gekürzt
static void nameZeichnen(const char* text, int oben, int unten, int dx, int dy) {
  int breite = OLED_B - 2 * RAND;
  int mitte = (oben + unten) / 2 + dy;
  for (int i = 0; i < NUM_SCHRIFTEN; i++) {
    oled.setFont(SCHRIFTEN[i]);
    if (oled.getUTF8Width(text) <= breite && oled.getMaxCharHeight() <= unten - oben) {
      int w = oled.getUTF8Width(text);
      oled.drawUTF8((OLED_B - w) / 2 + dx, mitte + oled.getAscent() / 2, text);
      return;
    }
  }
  // zweizeilig: am letzten Leerzeichen trennen, das in die erste Zeile passt
  char z1[MAX_NAME + 1], z2[MAX_NAME + 1];
  for (int f = 2; f < NUM_SCHRIFTEN; f++) {
    oled.setFont(SCHRIFTEN[f]);
    int h = oled.getAscent() - oled.getDescent() + 2;
    if (2 * h > unten - oben) continue;
    for (int k = strlen(text) - 1; k > 0; k--) {
      if (text[k] != ' ') continue;
      strlcpy(z1, text, min(k + 1, (int)sizeof(z1)));
      strlcpy(z2, text + k + 1, sizeof(z2));
      if (oled.getUTF8Width(z1) <= breite && oled.getUTF8Width(z2) <= breite) {
        int y1 = mitte - h / 2 + oled.getAscent() / 2;
        oled.drawUTF8((OLED_B - oled.getUTF8Width(z1)) / 2 + dx, y1, z1);
        oled.drawUTF8((OLED_B - oled.getUTF8Width(z2)) / 2 + dx, y1 + h, z2);
        return;
      }
    }
  }
  // gekürzt mit "…" (UTF-8-Zeichen nicht zerschneiden)
  oled.setFont(u8g2_font_helvB10_tf);
  char k[MAX_NAME + 4];
  strlcpy(k, text, sizeof(k));
  int n = strlen(k);
  while (n > 0) {
    do { n--; } while (n > 0 && (k[n] & 0xC0) == 0x80);
    k[n] = 0;
    char t[MAX_NAME + 8];
    snprintf(t, sizeof(t), "%s...", k);
    if (oled.getUTF8Width(t) <= breite) {
      oled.drawUTF8((OLED_B - oled.getUTF8Width(t)) / 2 + dx, mitte + oled.getAscent() / 2, t);
      return;
    }
  }
}

static void oledAnzeigen(int modusJetzt, int auswahlJetzt, int zeigen) {
  if (!oledDa) return;
  uint32_t now = millis();

  // Was soll drauf?
  const char* titel = nullptr;
  const char* name;
  const char* fuss = nullptr;     // kleine Zeile unten (zwei Ebenen)
  static char fussText[96];
  bool ausmachen = false;
  static char wlanTitel[24];
  bool wlanZeigen = modusJetzt != 1 && zeigen < 0 && wlanAnzeigeAktiv(now);
  if (wlanZeigen) {
    if (wlanAnzeigeProzent == -2) {
      titel = "WLAN";
      name = "nicht verbunden";
    } else {
      snprintf(wlanTitel, sizeof(wlanTitel), "WLAN verbunden %d %%", wlanAnzeigeProzent);
      titel = wlanTitel;
      name = wlanAnzeigeName;
    }
  } else if (zeigen >= 0) {
    name = namen[zeigen];
    if (gruppeVon(zeigen) >= 0) titel = gruppenName[gruppeVon(zeigen)];
  } else if (zweiEbenen() && modusJetzt == 1 && modus == AUSWAHL_GRUPPE) {
    if (auswahlGruppe >= numGruppen) {
      titel = "kurz Pause, lang Ende";
      name = "Stopp";
    } else {
      titel = "Gruppe";
      name = gruppenName[auswahlGruppe];
      // darunter, was in der Gruppe steckt
      fussText[0] = 0;
      for (int i = 0; i < numProj; i++) {
        if (projGruppe[i] != auswahlGruppe || i == pauseProj) continue;
        if (fussText[0]) strlcat(fussText, ", ", sizeof(fussText));
        strlcat(fussText, namen[i], sizeof(fussText));
      }
      fuss = fussText;
    }
  } else if (zweiEbenen() && modusJetzt == 1) {
    int g = auswahlGruppe < numGruppen ? auswahlGruppe : 0;
    titel = gruppenName[g];
    if (tPos < tAnzahl) {
      name = namen[tListe[tPos]];
      snprintf(fussText, sizeof(fussText), "%d / %d", tPos + 1, tAnzahl);
    } else {
      name = "\u00ab Zur\u00fcck";
      snprintf(fussText, sizeof(fussText), "zur Gruppenauswahl");
    }
    fuss = fussText;
  } else if (modusJetzt == 1) {
    titel = auswahlJetzt == pauseProj ? "kurz Pause, lang Ende" : "Drücken = starten";
    name = auswahlJetzt == pauseProj ? "Stopp" : namen[auswahlJetzt];
  } else if (aktuell != KEINS) {
    name = namen[aktuell];
    if (gruppeVon(aktuell) >= 0) titel = gruppenName[gruppeVon(aktuell)];
    gestopptSeit = 0;
  } else {
    name = beendet ? "Beendet" : "Gestoppt";
    if (gestopptSeit == 0) gestopptSeit = now;
    ausmachen = now - gestopptSeit > 20000;
  }
  if (aktuell != KEINS || modusJetzt == 1 || zeigen >= 0 || wlanZeigen) gestopptSeit = 0;

  if (ausmachen) {
    if (oledAn) { oled.setPowerSave(1); oledAn = false; }
    return;
  }

  // jede Minute ein paar Pixel weiter
  static const int8_t WEG[8][2] = {{0, 0}, {2, 0}, {2, 2}, {0, 2}, {-2, 2}, {-2, 0}, {-2, -2}, {0, -2}};
  int schritt = (now / 60000) % 8;
  int dx = WEG[schritt][0], dy = WEG[schritt][1];

  uint32_t sig = fnv(2166136261UL, name);
  sig = fnv(sig, titel ? titel : "");
  sig = fnv(sig, fuss ? fuss : "");
  sig ^= (schritt << 24) ^ (brightness << 16);
  if (oledAn && sig == oledSignatur) return;
  oledSignatur = sig;

  oled.setContrast(brightness);
  oled.clearBuffer();
  int unten = OLED_H;
  if (fuss && fuss[0]) {
    // kleine Zeile unten; zu lang → gekürzt mit „..“
    oled.setFont(u8g2_font_6x10_tf);
    char z[sizeof(fussText) + 4];
    strlcpy(z, fuss, sizeof(z));
    if (oled.getUTF8Width(z) > OLED_B - 4) {
      char k[sizeof(fussText) + 4];
      strlcpy(k, fuss, sizeof(k));
      int n = strlen(k);
      while (n > 0) {
        do { n--; } while (n > 0 && (k[n] & 0xC0) == 0x80);   // UTF-8 nicht zerschneiden
        k[n] = 0;
        snprintf(z, sizeof(z), "%s..", k);
        if (oled.getUTF8Width(z) <= OLED_B - 4) break;
      }
    }
    oled.drawUTF8((OLED_B - oled.getUTF8Width(z)) / 2 + dx, OLED_H - 2, z);
    unten = OLED_H - 12;
  }
  if (titel) {
    oled.setFont(u8g2_font_6x10_tf);
    oled.drawUTF8((OLED_B - oled.getUTF8Width(titel)) / 2 + dx, 10 + dy, titel);
    nameZeichnen(name, 14, unten, dx, dy);
  } else {
    nameZeichnen(name, 0, unten, dx, dy);
  }
  oled.sendBuffer();
  if (!oledAn) { oled.setPowerSave(0); oledAn = true; }
}

// ---------------------------------------------------------------- BLE
static void updateStateChar(bool notify) {
  if (!chState) return;
  IPAddress ip = wlanZustand == WLAN_VERBUNDEN ? WiFi.localIP() : IPAddress(0, 0, 0, 0);
  uint8_t buf[8] = {aktuell, letztes, (uint8_t)(timeValid() ? 1 : 0), wlanZustand, ip[0], ip[1], ip[2], ip[3]};
  chState->setValue(buf, sizeof(buf));
  if (notify && connected) chState->notify();
}

// Erste Zeile: verbundenes WLAN (leer, wenn keins), danach alle gespeicherten
static void wlanListeMelden() {
  if (!chWlans) return;
  String t = wlanSchritt == W_VERBUNDEN ? WiFi.SSID() : String("");
  for (int i = 0; i < wlanAnzahl; i++) { t += "\n"; t += wlanSsid[i]; }
  chWlans->setValue((uint8_t*)t.c_str(), t.length());
  if (connected) chWlans->notify();
}

static void sendEvent(const Event& e) {
  if (!connected || !chEvent) return;
  chEvent->setValue((uint8_t*)&e, sizeof(Event));
  chEvent->notify();
}

class ServerCB : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer* s, ble_gap_conn_desc* desc) override {
    connected = true;
    s->updateConnParams(desc->conn_handle, 24, 48, 0, 400);
  }
  void onDisconnect(NimBLEServer* s) override {
    connected = false;
    NimBLEDevice::startAdvertising();
  }
};

class ControlCB : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic* c) override {
    NimBLEAttValue v = c->getValue();
    Cmd cmd;
    cmd.len = (uint8_t)min((size_t)sizeof(cmd.data), (size_t)v.length());
    memcpy(cmd.data, v.data(), cmd.len);
    xQueueSend(cmdQueue, &cmd, 0);
  }
};

static void setupBle() {
  NimBLEDevice::init("Zeitbuzzer");
  NimBLEDevice::setPower(ESP_PWR_LVL_P3);
  NimBLEDevice::setMTU(185);
  NimBLEServer* server = NimBLEDevice::createServer();
  server->setCallbacks(new ServerCB());

  NimBLEService* svc = server->createService(UUID_SERVICE);
  chState = svc->createCharacteristic(UUID_STATE, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
  chEvent = svc->createCharacteristic(UUID_EVENT, NIMBLE_PROPERTY::NOTIFY);
  NimBLECharacteristic* chCtrl = svc->createCharacteristic(
    UUID_CONTROL, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR);
  chCtrl->setCallbacks(new ControlCB());
  chWlans = svc->createCharacteristic(UUID_WLANS, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
  chWlanStatus = svc->createCharacteristic(UUID_WLAN_ST, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
  {
    String t = wlanStatusBauen();
    chWlanStatus->setValue((uint8_t*)t.c_str(), t.length());
  }
  NimBLECharacteristic* chInfo = svc->createCharacteristic(UUID_INFO, NIMBLE_PROPERTY::READ);
  chInfo->setValue(FW_VERSION);
  svc->start();

  updateStateChar(false);
  wlanListeMelden();

  NimBLEAdvertising* adv = NimBLEDevice::getAdvertising();
  adv->addServiceUUID(UUID_SERVICE);
  adv->setScanResponse(true);
  adv->setMinInterval(160);   // 100 ms – hängt am USB, Strom ist egal
  adv->setMaxInterval(320);   // 200 ms
  adv->start();
}

// ---------------------------------------------------------------- Ereignis anlegen
static void addEvent(uint8_t proj, uint8_t art) {
  if (eventCount >= MAX_EVENTS) {  // voll: ältestes verwerfen
    memmove(events, events + 1, sizeof(Event) * (MAX_EVENTS - 1));
    eventCount--;
  }
  Event e{nextSeq++, nowEpoch(), proj, art};
  events[eventCount++] = e;
  saveEvents();
  sendEvent(e);
}

// ---------------------------------------------------------------- Aktionen
static void starten(int p) {
  if (p == pauseProj) return;
  beendet = false;
  aktuell = p;
  letztes = p;
  addEvent(p, ART_WECHSEL);
  saveLauf();
  updateStateChar(true);
  effektStarten(E_START, p);
  letzteLokaleAktion = millis();
}

static void anhalten() {
  if (aktuell == KEINS) return;
  int war = aktuell;
  aktuell = KEINS;
  beendet = false;
  addEvent(STOPP, ART_WECHSEL);
  saveLauf();
  updateStateChar(true);
  effektStarten(E_STOPP, war);
  letzteLokaleAktion = millis();
}

// Aufzeichnung ganz beenden (auch aus der Pause heraus)
static void beenden() {
  if (beendet && aktuell == KEINS) return;
  int war = aktuell != KEINS ? aktuell : pauseProj;
  aktuell = KEINS;
  beendet = true;
  addEvent(STOPP, ART_BEENDET);
  saveLauf();
  updateStateChar(true);
  effektStarten(E_STOPP, war);
  letzteLokaleAktion = millis();
}

static void korrigieren(int p) {
  beendet = false;
  addEvent(p, ART_KORREKTUR);
  if (p == pauseProj) {
    aktuell = KEINS;
  } else {
    aktuell = p;
    letztes = p;
  }
  saveLauf();
  updateStateChar(true);
  effektStarten(E_KORREKTUR, p);
  letzteLokaleAktion = millis();
}

// ---------------------------------------------------------------- WLAN-Update
static void runUpdateMode() {
  NimBLEDevice::deinit(true);
  if (apiLaeuft) { api.stop(); apiLaeuft = false; }   // Port 80 frei für die Update-Seite
  String wo;
  if (wlanSchritt == W_VERBUNDEN && WiFi.status() == WL_CONNECTED) {
    wo = "http://" + WiFi.localIP().toString();   // im eigenen WLAN
  } else {
    WiFi.disconnect(true);
    WiFi.mode(WIFI_AP);
    WiFi.softAP("Zeitbuzzer-Update", "zeitbuzzer");
    sendeleistung();
    wo = "http://192.168.4.1";
  }
  if (oledDa) {
    oled.setPowerSave(0);
    oled.clearBuffer();
    oled.setFont(u8g2_font_helvB10_tf);
    oled.drawUTF8((OLED_B - oled.getUTF8Width("Update")) / 2, 16, "Update");
    oled.setFont(u8g2_font_6x10_tf);
    if (wo != "http://192.168.4.1") {
      oled.drawUTF8((OLED_B - oled.getUTF8Width("Im Browser öffnen:")) / 2, 34, "Im Browser öffnen:");
    } else {
      oled.drawUTF8((OLED_B - oled.getUTF8Width("WLAN Zeitbuzzer-Update")) / 2, 30, "WLAN Zeitbuzzer-Update");
      oled.drawUTF8((OLED_B - oled.getUTF8Width("Passwort zeitbuzzer")) / 2, 41, "Passwort zeitbuzzer");
    }
    oled.drawUTF8((OLED_B - oled.getUTF8Width(wo.c_str())) / 2, 56, wo.c_str());
    oled.sendBuffer();
  }
  WebServer web(80);
  web.on("/", HTTP_GET, [&]() {
    web.send(200, "text/html",
      "<meta name=viewport content='width=device-width'><h2>Zeitbuzzer " FW_VERSION "</h2>"
      "<form method=POST action=/update enctype=multipart/form-data>"
      "<input type=file name=f accept=.bin><br><br><input type=submit value='Firmware hochladen'></form>");
  });
  web.on("/update", HTTP_POST,
    [&]() {
      web.send(200, "text/plain", Update.hasError() ? "Fehler beim Update" : "OK - Buzzer startet neu");
      delay(500);
      ESP.restart();
    },
    [&]() {
      HTTPUpload& up = web.upload();
      if (up.status == UPLOAD_FILE_START) Update.begin(UPDATE_SIZE_UNKNOWN);
      else if (up.status == UPLOAD_FILE_WRITE) Update.write(up.buf, up.currentSize);
      else if (up.status == UPLOAD_FILE_END) Update.end(true);
    });
  web.begin();
  static const uint8_t blau[3] = {0, 0, 255};
  uint32_t start = millis();
  while (millis() - start < 10UL * 60 * 1000) {  // 10 Minuten
    web.handleClient();
    memset(px, 0, sizeof(px));
    if ((millis() / 500) % 2 == 0) for (int i = 0; i < NUM_LEDS; i += 2) setzen(i, blau, 120);
    ausgeben();
    delay(2);
  }
  ESP.restart();
}

// ---------------------------------------------------------------- Befehle
// ---------------------------------------------------------------- WLAN-Schnittstelle
// GET  /api/sync    → Zustand, WLAN und alle noch nicht bestätigten Ereignisse (JSON)
// POST /api/befehl  → Befehl wie über Bluetooth, als Hex-Text (z. B. "0b02ff")
// Beides nur mit Kopfzeile X-Token (kommt per Bluetooth von der App, Befehl 14).

static String jsonText(const char* t) {
  String o = "\"";
  for (; *t; t++) {
    char ch = *t;
    if (ch == '"' || ch == '\\') { o += '\\'; o += ch; }
    else if ((uint8_t)ch < 0x20) o += ' ';
    else o += ch;
  }
  return o + "\"";
}

static bool apiErlaubt() {
  if (token[0] == 0 || api.header("X-Token") != token) {
    api.send(401, "text/plain", "Token fehlt oder falsch");
    return false;
  }
  return true;
}

static void apiSync() {
  if (!apiErlaubt()) return;
  String j;
  j.reserve(200 + eventCount * 32);
  j += "{\"aktuell\":"; j += aktuell;
  j += ",\"letztes\":"; j += letztes;
  j += ",\"uhr\":"; j += timeValid() ? 1 : 0;
  j += ",\"fw\":\"" FW_VERSION "\"";
  j += ",\"wlan\":"; j += wlanZustand;
  j += ",\"ip\":\""; j += WiFi.localIP().toString(); j += "\"";
  j += ",\"wlanAktiv\":"; j += jsonText(wlanSchritt == W_VERBUNDEN ? WiFi.SSID().c_str() : "");
  j += ",\"wlanListe\":[";
  for (int i = 0; i < wlanAnzahl; i++) { if (i) j += ","; j += jsonText(wlanSsid[i]); }
  j += "],\"wlanStatus\":"; j += jsonText(wlanStatusBauen().c_str());
  j += ",\"ereignisse\":[";
  for (int i = 0; i < eventCount; i++) {
    if (i) j += ",";
    j += "["; j += events[i].seq; j += ","; j += events[i].epoch; j += ",";
    j += events[i].proj; j += ","; j += events[i].art; j += "]";
  }
  j += "]}";
  api.send(200, "application/json", j);
}

static int hexWert(char c) {
  if (c >= '0' && c <= '9') return c - '0';
  if (c >= 'a' && c <= 'f') return c - 'a' + 10;
  if (c >= 'A' && c <= 'F') return c - 'A' + 10;
  return -1;
}

static void apiBefehl() {
  if (!apiErlaubt()) return;
  String h = api.arg("plain");
  h.trim();
  Cmd cmd;
  cmd.len = 0;
  for (int i = 0; i + 1 < (int)h.length() && cmd.len < sizeof(cmd.data); i += 2) {
    int a = hexWert(h[i]), b = hexWert(h[i + 1]);
    if (a < 0 || b < 0) { api.send(400, "text/plain", "kein Hex"); return; }
    cmd.data[cmd.len++] = (a << 4) | b;
  }
  if (cmd.len == 0) { api.send(400, "text/plain", "leer"); return; }
  xQueueSend(cmdQueue, &cmd, 0);
  api.send(200, "text/plain", "ok");
}

static void apiStarten() {
  MDNS.end();
  if (MDNS.begin("zeitbuzzer")) MDNS.addService("zeitbuzzer", "tcp", 80);
  if (apiLaeuft) return;
  static const char* kopf[] = {"X-Token"};
  api.collectHeaders(kopf, 1);
  api.on("/api/sync", HTTP_GET, apiSync);
  api.on("/api/befehl", HTTP_POST, apiBefehl);
  api.on("/", HTTP_GET, []() {
    api.send(200, "text/html", "<meta name=viewport content='width=device-width'><h2>Zeitbuzzer " FW_VERSION
      "</h2><p>Die Zeiten zeigt die App.</p>");
  });
  api.onNotFound([]() { api.send(404, "text/plain", "nicht gefunden"); });
  api.begin();
  apiLaeuft = true;
}

static int dumpIndex = -1;
static uint32_t lastDumpSend = 0;

static void handleCmd(const Cmd& c) {
  if (c.len == 0) return;
  const uint8_t* d = c.data + 1;
  switch (c.data[0]) {
    case CMD_SET_TIME: {
      if (c.len < 5) break;
      uint32_t t; memcpy(&t, d, 4);
      int64_t offset = (int64_t)t - (int64_t)nowEpoch();
      // Ereignisse ohne gültige Uhrzeit (vor der ersten Verbindung) nachträglich richtigstellen
      bool changed = false;
      for (int i = 0; i < eventCount; i++) {
        if (events[i].epoch < 1600000000UL) { events[i].epoch = (uint32_t)(events[i].epoch + offset); changed = true; }
      }
      if (changed) saveEvents();
      struct timeval tv = {(time_t)t, 0};
      settimeofday(&tv, nullptr);
      updateStateChar(true);
      break;
    }
    case CMD_DUMP:
      dumpIndex = 0;
      break;
    case CMD_ACK: {
      if (c.len < 5) break;
      uint32_t s; memcpy(&s, d, 4);
      int keep = 0;
      for (int i = 0; i < eventCount; i++) if (events[i].seq > s) events[keep++] = events[i];
      if (keep != eventCount) { eventCount = keep; saveEvents(); }
      if (dumpIndex > eventCount) dumpIndex = eventCount;
      break;
    }
    case CMD_COLORS:  // ältere Apps: genau 6 Farben
      if (c.len < 1 + 6 * 3) break;
      if (memcmp(colors, d, 18) != 0) {
        memcpy(colors, d, 18);
        prefs.putBytes("col", colors, sizeof(colors));
      }
      break;
    case CMD_PROJEKTE: {
      if (c.len < 2) break;
      int n = constrain((int)d[0], 2, MAX_PROJ);
      if (c.len < 2 + 3 * n) break;
      bool anders = n != numProj || memcmp(colors, d + 1, 3 * n) != 0;
      if (!anders) break;
      memcpy(colors, d + 1, 3 * n);
      numProj = n;
      prefs.putBytes("col", colors, sizeof(colors));
      prefs.putUChar("np", numProj);
      if (aktuell != KEINS && aktuell >= numProj) aktuell = KEINS;
      if (letztes != KEINS && letztes >= numProj) letztes = KEINS;
      if (auswahl >= numProj) auswahl = 0;
      modus = ANZEIGE;
      updateStateChar(true);
      break;
    }
    case CMD_GRUPPEN: {
      if (c.len < 2) break;
      int g = min((int)d[0], MAX_GRUPPEN);
      if (c.len < 2 + 3 * g) break;
      if (g == numGruppen && memcmp(gruppenFarbe, d + 1, 3 * g) == 0) break;
      numGruppen = g;
      memcpy(gruppenFarbe, d + 1, 3 * g);
      prefs.putUChar("ng", numGruppen);
      prefs.putBytes("gcol", gruppenFarbe, sizeof(gruppenFarbe));
      modus = ANZEIGE;
      break;
    }
    case CMD_GRUPPENAME: {
      if (c.len < 2 || d[0] >= MAX_GRUPPEN) break;
      char n[MAX_NAME + 1];
      int l = min((int)c.len - 2, MAX_NAME);
      memcpy(n, d + 1, l);
      n[l] = 0;
      if (l == 0) snprintf(n, sizeof(n), "Gruppe %d", d[0] + 1);
      if (strcmp(n, gruppenName[d[0]]) != 0) {
        strlcpy(gruppenName[d[0]], n, sizeof(gruppenName[d[0]]));
        char key[4] = {'g', (char)('0' + d[0]), 0};
        prefs.putString(key, gruppenName[d[0]]);
      }
      break;
    }
    case CMD_ZUORDNUNG: {
      if (c.len < 2) break;
      int n = min((int)d[0], MAX_PROJ);
      if (c.len < 2 + n) break;
      uint8_t neu[MAX_PROJ];
      memset(neu, 0xFF, sizeof(neu));
      memcpy(neu, d + 1, n);
      if (memcmp(neu, projGruppe, sizeof(neu)) == 0) break;
      memcpy(projGruppe, neu, sizeof(neu));
      prefs.putBytes("gzu", projGruppe, sizeof(projGruppe));
      modus = ANZEIGE;
      break;
    }
    case CMD_TOKEN: {
      if (c.len < 2) break;
      int l = min((int)d[0], min(32, (int)c.len - 2));
      char t[33];
      memcpy(t, d + 1, l);
      t[l] = 0;
      if (strcmp(t, token) != 0) {
        strlcpy(token, t, sizeof(token));
        prefs.putString("tok", token);
      }
      break;
    }
    case CMD_WLAN_NEU:
      if (wlanAnzahl > 0 && wlanSchritt != W_VERBUNDEN && wlanSchritt != W_VERBINDET && wlanSchritt != W_SCANNT) {
        WiFi.disconnect();
        wlanSchrittSetzen(W_SCAN_STARTEN);
      }
      break;
    case CMD_SAETTIGUNG:
      if (c.len < 2) break;
      saettigung = min((int)d[0], 100);
      prefs.putUChar("satt", saettigung);
      break;
    case CMD_RINGMODUS:
      if (c.len < 3) break;
      laufendGanz = d[0] != 0;
      auswahlGanz = d[1] != 0;
      prefs.putBool("lganz", laufendGanz);
      prefs.putBool("aganz", auswahlGanz);
      break;
    case CMD_EFFEKTE:
      if (c.len < 4) break;
      pausenModus = min((int)d[0], (int)PAUSE_EFFEKTE);
      effekteMinuten = d[1] | (d[2] << 8);
      if (c.len >= 7) {
        memcpy(pausenFarbe, d + 3, 3);
        prefs.putBytes("pfar", pausenFarbe, 3);
      }
      prefs.putUChar("pmod", pausenModus);
      prefs.putUShort("effmin", effekteMinuten);
      gestopptMs = 0;   // Zeitlimit neu starten, damit man die Änderung sieht
      break;
    case CMD_SHOW_FACE:
      if (c.len < 2) break;
      if (d[0] >= numProj) { zeigeProj = -1; break; }
      zeigeProj = d[0];
      zeigeBis = millis() + 60000;
      break;
    case CMD_LIGHT:
      if (c.len < 2) break;
      if (brightness != max((uint8_t)10, d[0])) {
        brightness = max((uint8_t)10, d[0]);
        prefs.putUChar("bri", brightness);
      }
      break;
    case CMD_PAUSE_FACE:
      if (c.len < 2) break;
      if (pauseProj != d[0]) {
        pauseProj = d[0];
        prefs.putUChar("pause", pauseProj);
      }
      break;
    case CMD_UPDATE:
      runUpdateMode();
      break;
    case CMD_AKTUELL: {
      if (c.len < 3) break;
      // Kurz nach einer Eingabe am Buzzer gilt der eigene Stand, die App holt gleich auf
      if (millis() - letzteLokaleAktion < 1500) break;
      uint8_t a = d[0] < numProj && d[0] != pauseProj ? d[0] : KEINS;
      uint8_t l = d[1] < numProj ? d[1] : letztes;
      bool b = a == KEINS && c.len >= 4 && d[2];   // 3. Byte (neu): Aufzeichnung beendet
      if (a != aktuell || l != letztes || b != beendet) {
        aktuell = a;
        letztes = l;
        beendet = b;
        saveLauf();
        updateStateChar(true);
      }
      break;
    }
    case CMD_NAME: {
      if (c.len < 2 || d[0] >= MAX_PROJ) break;
      char n[MAX_NAME + 1];
      int l = min((int)c.len - 2, MAX_NAME);
      memcpy(n, d + 1, l);
      n[l] = 0;
      if (l == 0) snprintf(n, sizeof(n), "Projekt %d", d[0] + 1);
      if (strcmp(n, namen[d[0]]) != 0) {
        strlcpy(namen[d[0]], n, sizeof(namen[d[0]]));
        char key[4] = {'n', (char)('0' + d[0]), 0};
        prefs.putString(key, namen[d[0]]);
      }
      break;
    }
    case CMD_WLAN: {
      if (c.len < 2) break;
      int ls = min((int)d[0], 32);
      if (c.len < 3 + ls) ls = 0;
      if (ls == 0) {  // alle vergessen
        wlanAnzahl = 0;
      } else {
        char ssid[33], pw[65];
        memcpy(ssid, d + 1, ls);
        ssid[ls] = 0;
        int lp = min((int)d[1 + ls], 64);
        lp = min(lp, max(0, (int)c.len - 3 - ls));
        memcpy(pw, d + 2 + ls, lp);
        pw[lp] = 0;
        int i = 0;
        while (i < wlanAnzahl && strcmp(wlanSsid[i], ssid) != 0) i++;
        if (i == wlanAnzahl) {
          if (wlanAnzahl == MAX_WLANS) {  // voll: ältestes raus
            for (int k = 1; k < MAX_WLANS; k++) {
              memcpy(wlanSsid[k - 1], wlanSsid[k], sizeof(wlanSsid[0]));
              memcpy(wlanPw[k - 1], wlanPw[k], sizeof(wlanPw[0]));
            }
            i = MAX_WLANS - 1;
          } else {
            wlanAnzahl++;
          }
        }
        strlcpy(wlanSsid[i], ssid, sizeof(wlanSsid[i]));
        strlcpy(wlanPw[i], pw, sizeof(wlanPw[i]));
      }
      wlanSpeichern();
      wlanStarten();
      updateStateChar(true);
      wlanListeMelden();
      break;
    }
    case CMD_WLAN_WEG: {
      if (c.len < 2) break;
      int ls = min((int)d[0], min(32, (int)c.len - 2));
      char ssid[33];
      memcpy(ssid, d + 1, ls);
      ssid[ls] = 0;
      int keep = 0;
      bool warVerbunden = wlanSchritt == W_VERBUNDEN && WiFi.SSID() == ssid;
      for (int i = 0; i < wlanAnzahl; i++) {
        if (strcmp(wlanSsid[i], ssid) == 0) continue;
        if (keep != i) {
          memcpy(wlanSsid[keep], wlanSsid[i], sizeof(wlanSsid[0]));
          memcpy(wlanPw[keep], wlanPw[i], sizeof(wlanPw[0]));
        }
        keep++;
      }
      if (keep != wlanAnzahl) {
        wlanAnzahl = keep;
        wlanSpeichern();
        if (warVerbunden || wlanAnzahl == 0) wlanStarten();
        updateStateChar(true);
        wlanListeMelden();
      }
      break;
    }
    case CMD_AUSRICHT:
      if (c.len < 3) break;
      ledStart = d[0] % NUM_LEDS;
      ausrichtBits = d[1];
      prefs.putUChar("start", ledStart);
      prefs.putUChar("bits", ausrichtBits);
      // Vorschau: Auswahl mit Projekt 1 (bzw. Gruppe 1), so sieht man, wo es beginnt und wie herum es geht
      if (zweiEbenen()) {
        modus = AUSWAHL_GRUPPE;
        auswahlGruppe = 0;
      } else {
        modus = AUSWAHL;
        auswahl = 0;
      }
      auswahlBis = millis() + 5000;
      break;
  }
}

static void pumpDump() {
  if (dumpIndex < 0) return;
  if (!connected) { dumpIndex = -1; return; }
  if (millis() - lastDumpSend < 25) return;
  if (dumpIndex >= eventCount) { dumpIndex = -1; return; }
  sendEvent(events[dumpIndex++]);
  lastDumpSend = millis();
}

// ---------------------------------------------------------------- Eingaben
static void eingaben() {
  uint32_t now = millis();

  int r = encRasten();
  bool gedreht = r != 0;
  if (r != 0 && zweiEbenen()) {
    if (modus == ANZEIGE) {
      // erste Raste öffnet die Gruppenauswahl, bei der Gruppe des laufenden Projekts
      gruppenAuswahlOeffnen(now);
      if (r > 0) r--; else r++;
    }
    if (modus == AUSWAHL_GRUPPE) {
      int n = numGruppen + 1;
      auswahlGruppe = ((auswahlGruppe + r) % n + n) % n;
    } else {
      int n = tAnzahl + 1;
      tPos = ((tPos + r) % n + n) % n;
      if (tPos < tAnzahl) auswahl = tListe[tPos];
    }
  } else if (r != 0) {
    if (modus != AUSWAHL) {
      // erste Raste öffnet nur die Auswahl, beim laufenden bzw. zuletzt gelaufenen Projekt
      modus = AUSWAHL;
      auswahl = aktuell != KEINS ? aktuell : (letztes != KEINS ? letztes : 0);
      if (r > 0) r--; else r++;
    }
    auswahl = ((auswahl + r) % numProj + numProj) % numProj;
  }
  if (gedreht) {
    wlanAnzeigeProzent = -1;
    gestopptMs = 0;
    auswahlBis = now + AUSWAHL_MS;
    effekt = E_KEINER;
    zeigeProj = -1;
  }

  switch (tasterLesen()) {
    case T_KURZ:
      zeigeProj = -1;
      wlanAnzeigeProzent = -1;
      if (zweiEbenen() && modus == AUSWAHL_GRUPPE) {
        if (auswahlGruppe >= numGruppen) { modus = ANZEIGE; anhalten(); }
        else taetigkeitAuswahlOeffnen(auswahlGruppe, now);
      } else if (zweiEbenen() && modus == AUSWAHL) {
        if (tPos >= tAnzahl) { modus = AUSWAHL_GRUPPE; auswahlBis = now + AUSWAHL_MS; }
        else { modus = ANZEIGE; if (tListe[tPos] != aktuell) starten(tListe[tPos]); }
      } else if (modus == AUSWAHL) {
        modus = ANZEIGE;
        if (auswahl == pauseProj) anhalten();
        else if (auswahl != aktuell) starten(auswahl);
      } else if (aktuell != KEINS) {
        anhalten();
      } else if (letztes != KEINS && letztes != pauseProj) {
        starten(letztes);
      } else if (zweiEbenen()) {
        gruppenAuswahlOeffnen(now);  // noch nie etwas gelaufen: Auswahl zeigen
      } else {
        modus = AUSWAHL;  // noch nie etwas gelaufen: Auswahl zeigen
        auswahl = 0;
        auswahlBis = now + AUSWAHL_MS;
      }
      break;
    case T_LANG:
      zeigeProj = -1;
      wlanAnzeigeProzent = -1;
      if (zweiEbenen() && modus == AUSWAHL_GRUPPE) {
        if (auswahlGruppe >= numGruppen) { modus = ANZEIGE; beenden(); }
        else taetigkeitAuswahlOeffnen(auswahlGruppe, now);
      } else if (zweiEbenen() && modus == AUSWAHL) {
        if (tPos >= tAnzahl) { modus = AUSWAHL_GRUPPE; auswahlBis = now + AUSWAHL_MS; }
        else { modus = ANZEIGE; korrigieren(tListe[tPos]); }
      } else if (modus == AUSWAHL) {
        modus = ANZEIGE;
        if (auswahl == pauseProj) beenden();
        else korrigieren(auswahl);
      } else {
        beenden();
      }
      break;
    default:
      break;
  }

  if (modus != ANZEIGE && (int32_t)(now - auswahlBis) >= 0) modus = ANZEIGE;  // nichts gewählt
}

// ---------------------------------------------------------------- Setup / Loop
void setup() {
  Serial.begin(115200);
  setCpuFrequencyMhz(80);
  pinMode(PIN_ENC_A, INPUT_PULLUP);
  pinMode(PIN_ENC_B, INPUT_PULLUP);
  pinMode(PIN_TASTER, INPUT_PULLUP);

  cmdQueue = xQueueCreate(16, sizeof(Cmd));
  loadAll();

  memset(px, 0, sizeof(px));
  memset(pxAlt, 0, sizeof(pxAlt));
  ledsStarten();
  ledsSenden();

  oled.setBusClock(400000);
  oledDa = oled.begin();
  if (oledDa) {
    oled.enableUTF8Print();
    oled.clearBuffer();
    oled.setFont(u8g2_font_helvB12_tf);
    oled.drawUTF8((OLED_B - oled.getUTF8Width("Zeitbuzzer")) / 2, 30, "Zeitbuzzer");
    oled.setFont(u8g2_font_6x10_tf);
    oled.drawUTF8((OLED_B - oled.getUTF8Width(FW_VERSION)) / 2, 48, FW_VERSION);
    oled.sendBuffer();
  }

  encStarten();

  effektStarten(E_HALLO, -1);
  setupBle();
  wlanStarten();
}

// Uhr springt von „unbekannt“ auf echte Zeit (per NTP): Ereignisse ohne Uhrzeit nachziehen
static void uhrPruefen() {
  static uint32_t alt = 0, altMs = 0;
  uint32_t jetzt = nowEpoch();
  uint32_t ms = millis();
  if (alt != 0 && alt < 1600000000UL && jetzt >= 1600000000UL) {
    int64_t offset = (int64_t)jetzt - ((int64_t)alt + (ms - altMs) / 1000);
    bool changed = false;
    for (int i = 0; i < eventCount; i++) {
      if (events[i].epoch < 1600000000UL) { events[i].epoch = (uint32_t)(events[i].epoch + offset); changed = true; }
    }
    if (changed) saveEvents();
    updateStateChar(true);
  }
  alt = jetzt;
  altMs = ms;
}


void loop() {
  Cmd c;
  while (xQueueReceive(cmdQueue, &c, 0) == pdTRUE) handleCmd(c);
  uhrPruefen();
  wlanPruefen();
  if (apiLaeuft) api.handleClient();
  pumpDump();
  eingaben();
  zeichnen();
  if (millis() > 1500) oledAnzeigen(modus != ANZEIGE ? 1 : 0, auswahl, zeigeProj);  // erst Startbild
  delay(5);
}
