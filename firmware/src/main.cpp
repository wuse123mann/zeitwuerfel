// Zeitwürfel – Firmware
// ESP32-C3 SuperMini + MPU6050 (GY-521) + 6x WS2812B, eine LED pro Würfelseite.
//
// Ablauf:
//  * Der Beschleunigungssensor sagt, welche Seite oben liegt.
//  * Liegt eine neue Seite 2 s ruhig oben, wird ein Ereignis (Zeit + Seite) gespeichert
//    und die LED dieser Seite leuchtet in der Projektfarbe.
//  * Die App holt die Ereignisse per Bluetooth LE ab und bestätigt sie, erst dann werden
//    sie im Würfel gelöscht. Ohne Handy in der Nähe gehen also keine Zeiten verloren.
//  * Liegt der Würfel länger auf der Pause-Seite, geht er in den Tiefschlaf und wacht
//    beim nächsten Bewegen wieder auf.

#include <Arduino.h>
#include <Wire.h>
#include <Preferences.h>
#include <NimBLEDevice.h>
#include <Adafruit_NeoPixel.h>
#include <WiFi.h>
#include <WebServer.h>
#include <Update.h>
#include <sys/time.h>
#include "esp_sleep.h"

#define FW_VERSION "1.0.0"

// ---------------------------------------------------------------- Pins
static const int PIN_SDA      = 6;
static const int PIN_SCL      = 7;
static const int PIN_MPU_INT  = 3;   // muss GPIO0..5 sein (Aufwecken aus Tiefschlaf)
static const int PIN_LED_DATA = 10;
static const int PIN_LED_PWR  = 4;   // Gate des P-MOSFET (LOW = LEDs an)
static const int PIN_BATT     = 1;   // Spannungsteiler 100k/100k von Akku+

static const int NUM_FACES = 6;
static const uint8_t NO_FACE = 0xFF;

// ---------------------------------------------------------------- BLE-UUIDs
#define UUID_SERVICE "7a3e0001-2f5d-4c1b-9b0e-5a7c3e9d0001"
#define UUID_STATE   "7a3e0002-2f5d-4c1b-9b0e-5a7c3e9d0001"  // read/notify: Seite, Akku, Zeit
#define UUID_EVENT   "7a3e0003-2f5d-4c1b-9b0e-5a7c3e9d0001"  // notify: seq u32, epoch u32, Seite u8
#define UUID_CONTROL "7a3e0004-2f5d-4c1b-9b0e-5a7c3e9d0001"  // write: Befehle
#define UUID_INFO    "7a3e0005-2f5d-4c1b-9b0e-5a7c3e9d0001"  // read: Firmware-Version

enum : uint8_t {
  CMD_SET_TIME   = 0x01,  // u32 epoch
  CMD_DUMP       = 0x02,  // alle gespeicherten Ereignisse senden
  CMD_ACK        = 0x03,  // u32 seq – alles bis inkl. seq löschen
  CMD_COLORS     = 0x04,  // 6 x (r,g,b)
  CMD_CALIBRATE  = 0x05,  // u8 Seite – aktuelle Lage als diese Seite merken
  CMD_SHOW_FACE  = 0x06,  // u8 Seite – LED dieser Seite 60 s weiß (Kalibrieren), 0xFF = Ende
  CMD_LIGHT      = 0x07,  // u8 Helligkeit, u8 Modus (0 = kurz nach Wechsel, 1 = dauerhaft)
  CMD_PAUSE_FACE = 0x08,  // u8 Seite oder 0xFF
  CMD_UPDATE     = 0x09,  // WLAN-Update-Modus starten
  CMD_RESET_CAL  = 0x0A,  // Kalibrierung auf Standard
};

// ---------------------------------------------------------------- Ereignisse
struct __attribute__((packed)) Event {
  uint32_t seq;
  uint32_t epoch;
  uint8_t face;
};
static const int MAX_EVENTS = 300;
static Event events[MAX_EVENTS];
static int eventCount = 0;
static uint32_t nextSeq = 1;

// ---------------------------------------------------------------- Einstellungen
static uint8_t colors[NUM_FACES][3] = {
  {230, 40, 40}, {40, 200, 60}, {40, 90, 240}, {240, 180, 20}, {170, 50, 220}, {60, 60, 60}};
static float cal[NUM_FACES][3] = {
  {0, 0, 1}, {0, 0, -1}, {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}};
static uint8_t brightness = 80;
static uint8_t lightMode = 0;
static uint8_t pauseFace = 5;

// Überlebt den Tiefschlaf
RTC_DATA_ATTR static uint8_t currentFace = NO_FACE;
RTC_DATA_ATTR static uint32_t currentSince = 0;

Preferences prefs;
Adafruit_NeoPixel strip(NUM_FACES, PIN_LED_DATA, NEO_GRB + NEO_KHZ800);

NimBLEServer* server = nullptr;
NimBLECharacteristic* chState = nullptr;
NimBLECharacteristic* chEvent = nullptr;
NimBLECharacteristic* chBattery = nullptr;
static volatile bool connected = false;

// Befehle aus dem BLE-Task werden hier abgelegt und in loop() abgearbeitet
struct Cmd { uint8_t len; uint8_t data[24]; };
static QueueHandle_t cmdQueue;

// ---------------------------------------------------------------- Zeit
static uint32_t nowEpoch() {
  struct timeval tv;
  gettimeofday(&tv, nullptr);
  return (uint32_t)tv.tv_sec;
}
static bool timeValid() { return nowEpoch() > 1600000000UL; }

// ---------------------------------------------------------------- Speicher
static void saveEvents() {
  prefs.putBytes("ev", events, sizeof(Event) * eventCount);
  prefs.putUInt("evn", eventCount);
  prefs.putUInt("seq", nextSeq);
}

static void loadAll() {
  prefs.begin("wuerfel", false);
  eventCount = prefs.getUInt("evn", 0);
  if (eventCount > MAX_EVENTS) eventCount = 0;
  if (eventCount > 0) prefs.getBytes("ev", events, sizeof(Event) * eventCount);
  nextSeq = prefs.getUInt("seq", 1);
  if (prefs.isKey("col")) prefs.getBytes("col", colors, sizeof(colors));
  if (prefs.isKey("cal")) prefs.getBytes("cal", cal, sizeof(cal));
  brightness = prefs.getUChar("bri", brightness);
  lightMode = prefs.getUChar("mode", lightMode);
  pauseFace = prefs.getUChar("pause", pauseFace);
}

// ---------------------------------------------------------------- Akku
static uint16_t batteryMilliVolts() {
  uint32_t sum = 0;
  for (int i = 0; i < 8; i++) sum += analogReadMilliVolts(PIN_BATT);
  return (uint16_t)(sum / 8 * 2);
}
static uint8_t batteryPercent() {
  int mv = batteryMilliVolts();
  if (mv < 1000) return 100;  // kein Teiler bestückt / am USB
  int p = (mv - 3300) * 100 / (4150 - 3300);
  return (uint8_t)constrain(p, 0, 100);
}

// ---------------------------------------------------------------- LEDs
static bool ledsPowered = false;
static uint32_t ledOffAt = 0;      // 0 = bleibt an
static int showOverride = -1;      // Kalibrier-Anzeige
static uint32_t overrideUntil = 0;

static void ledPower(bool on) {
  if (on == ledsPowered) return;
  if (on) {
    digitalWrite(PIN_LED_PWR, LOW);
    delay(2);
    strip.begin();
  } else {
    strip.clear();
    strip.show();
    pinMode(PIN_LED_DATA, OUTPUT);
    digitalWrite(PIN_LED_DATA, LOW);
    digitalWrite(PIN_LED_PWR, HIGH);
  }
  ledsPowered = on;
}

static void showFace(uint8_t face, uint8_t level) {
  ledPower(true);
  strip.clear();
  if (face < NUM_FACES) {
    strip.setPixelColor(face, strip.Color(
      colors[face][0] * level / 255, colors[face][1] * level / 255, colors[face][2] * level / 255));
  }
  strip.show();
}

static void fadeInFace(uint8_t face) {
  for (int l = 0; l <= brightness; l += 8) { showFace(face, l); delay(12); }
  showFace(face, brightness);
}

static void flashAll(uint8_t r, uint8_t g, uint8_t b, int times) {
  ledPower(true);
  for (int t = 0; t < times; t++) {
    for (int i = 0; i < NUM_FACES; i++) strip.setPixelColor(i, strip.Color(r, g, b));
    strip.show(); delay(120);
    strip.clear(); strip.show(); delay(120);
  }
}

static void lightAfterChange() {
  fadeInFace(currentFace);
  // 6 s volle Helligkeit, danach aus bzw. im Modus 1 gedimmt weiter (siehe updateLeds())
  ledOffAt = millis() + 6000;
}

static void updateLeds() {
  uint32_t now = millis();
  if (showOverride >= 0) {
    if (now < overrideUntil) {
      ledPower(true);
      strip.clear();
      strip.setPixelColor(showOverride, strip.Color(120, 120, 120));
      strip.show();
      return;
    }
    showOverride = -1;
    ledOffAt = now;  // danach normal weiter
  }
  if (ledOffAt != 0 && (int32_t)(now - ledOffAt) >= 0) {
    ledOffAt = 0;
    if (lightMode == 1 && currentFace != NO_FACE && currentFace != pauseFace) {
      showFace(currentFace, max(6, brightness / 6));  // dauerhaft gedimmt
    } else {
      ledPower(false);
    }
  }
}

// ---------------------------------------------------------------- MPU6050
static const uint8_t MPU = 0x68;

static void mpuWrite(uint8_t reg, uint8_t val) {
  Wire.beginTransmission(MPU);
  Wire.write(reg);
  Wire.write(val);
  Wire.endTransmission();
}
static uint8_t mpuRead8(uint8_t reg) {
  Wire.beginTransmission(MPU);
  Wire.write(reg);
  Wire.endTransmission(false);
  Wire.requestFrom((int)MPU, 1);
  return Wire.available() ? Wire.read() : 0;
}

static void mpuActive() {
  mpuWrite(0x6B, 0x00);   // aufwecken, interner Takt
  delay(10);
  mpuWrite(0x6C, 0x07);   // Gyro aus, nur Beschleunigung
  mpuWrite(0x1A, 0x04);   // Tiefpass ~20 Hz
  mpuWrite(0x1C, 0x00);   // ±2 g
  mpuWrite(0x38, 0x00);   // keine Interrupts
}

static bool mpuAccel(float& x, float& y, float& z) {
  Wire.beginTransmission(MPU);
  Wire.write(0x3B);
  if (Wire.endTransmission(false) != 0) return false;
  if (Wire.requestFrom((int)MPU, 6) != 6) return false;
  int16_t ax = (Wire.read() << 8) | Wire.read();
  int16_t ay = (Wire.read() << 8) | Wire.read();
  int16_t az = (Wire.read() << 8) | Wire.read();
  x = ax / 16384.0f; y = ay / 16384.0f; z = az / 16384.0f;
  return true;
}

// Bewegungs-Interrupt + Energiesparmodus für den Tiefschlaf
static void mpuSleepWithMotionWake() {
  mpuWrite(0x6B, 0x00);
  delay(5);
  mpuWrite(0x37, 0x20);   // INT aktiv high, Push-Pull, gehalten bis gelesen
  mpuWrite(0x1C, 0x01);   // Hochpass 5 Hz (nur Bewegung, nicht Schwerkraft)
  mpuWrite(0x1F, 12);     // Schwelle ~24 mg
  mpuWrite(0x20, 1);      // Dauer 1 ms
  mpuWrite(0x38, 0x40);   // Bewegungs-Interrupt an
  delay(50);
  mpuWrite(0x6C, 0x47);   // 5 Hz Weckrate, Gyro aus
  mpuWrite(0x6B, 0x28);   // Zyklus-Modus, Temperatursensor aus
  delay(20);
  mpuRead8(0x3A);         // anstehenden Interrupt löschen
}

// ---------------------------------------------------------------- Seite erkennen
static uint8_t detectFace(float x, float y, float z) {
  float mag = sqrtf(x * x + y * y + z * z);
  if (mag < 0.8f || mag > 1.2f) return NO_FACE;  // wird gerade bewegt
  x /= mag; y /= mag; z /= mag;
  uint8_t best = NO_FACE;
  float bestDot = 0.85f;  // max. ~32° schief
  for (int i = 0; i < NUM_FACES; i++) {
    float d = x * cal[i][0] + y * cal[i][1] + z * cal[i][2];
    if (d > bestDot) { bestDot = d; best = i; }
  }
  return best;
}

// ---------------------------------------------------------------- BLE
static void updateStateChar(bool notify) {
  if (!chState) return;
  uint8_t buf[7];
  uint32_t t = currentSince;
  buf[0] = currentFace;
  buf[1] = batteryPercent();
  memcpy(buf + 2, &t, 4);
  buf[6] = timeValid() ? 1 : 0;
  chState->setValue(buf, sizeof(buf));
  if (notify && connected) chState->notify();
  if (chBattery) {
    uint8_t b = buf[1];
    chBattery->setValue(&b, 1);
  }
}

static void sendEvent(const Event& e) {
  if (!connected || !chEvent) return;
  chEvent->setValue((uint8_t*)&e, sizeof(Event));
  chEvent->notify();
}

class ServerCB : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer* s, ble_gap_conn_desc* desc) override {
    connected = true;
    // etwas längeres Verbindungsintervall spart Akku
    s->updateConnParams(desc->conn_handle, 40, 80, 0, 400);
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
  NimBLEDevice::init("Zeitwuerfel");
  NimBLEDevice::setPower(ESP_PWR_LVL_P3);
  NimBLEDevice::setMTU(185);
  server = NimBLEDevice::createServer();
  server->setCallbacks(new ServerCB());

  NimBLEService* svc = server->createService(UUID_SERVICE);
  chState = svc->createCharacteristic(UUID_STATE, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
  chEvent = svc->createCharacteristic(UUID_EVENT, NIMBLE_PROPERTY::NOTIFY);
  NimBLECharacteristic* chCtrl = svc->createCharacteristic(
    UUID_CONTROL, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR);
  chCtrl->setCallbacks(new ControlCB());
  NimBLECharacteristic* chInfo = svc->createCharacteristic(UUID_INFO, NIMBLE_PROPERTY::READ);
  chInfo->setValue(FW_VERSION);
  svc->start();

  NimBLEService* bat = server->createService("180F");
  chBattery = bat->createCharacteristic("2A19", NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
  bat->start();

  updateStateChar(false);

  NimBLEAdvertising* adv = NimBLEDevice::getAdvertising();
  adv->addServiceUUID(UUID_SERVICE);
  adv->setScanResponse(true);
  adv->setMinInterval(320);   // 200 ms
  adv->setMaxInterval(800);   // 500 ms
  adv->start();
}

// ---------------------------------------------------------------- Ereignis anlegen
static void addEvent(uint8_t face) {
  if (eventCount >= MAX_EVENTS) {  // voll: ältestes verwerfen
    memmove(events, events + 1, sizeof(Event) * (MAX_EVENTS - 1));
    eventCount--;
  }
  Event e{nextSeq++, nowEpoch(), face};
  events[eventCount++] = e;
  saveEvents();
  sendEvent(e);
}

// ---------------------------------------------------------------- WLAN-Update
static void runUpdateMode() {
  NimBLEDevice::deinit(true);
  WiFi.mode(WIFI_AP);
  WiFi.softAP("Zeitwuerfel-Update", "zeitwuerfel");
  WebServer web(80);
  web.on("/", HTTP_GET, [&]() {
    web.send(200, "text/html",
      "<meta name=viewport content='width=device-width'><h2>Zeitw&uuml;rfel " FW_VERSION "</h2>"
      "<form method=POST action=/update enctype=multipart/form-data>"
      "<input type=file name=f accept=.bin><br><br><input type=submit value='Firmware hochladen'></form>");
  });
  web.on("/update", HTTP_POST,
    [&]() {
      web.send(200, "text/plain", Update.hasError() ? "Fehler beim Update" : "OK - Wuerfel startet neu");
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
  uint32_t start = millis();
  bool blink = false;
  while (millis() - start < 10UL * 60 * 1000) {  // 10 Minuten
    web.handleClient();
    static uint32_t last = 0;
    if (millis() - last > 500) {
      last = millis();
      blink = !blink;
      ledPower(true);
      for (int i = 0; i < NUM_FACES; i++) strip.setPixelColor(i, blink ? strip.Color(0, 0, 60) : 0);
      strip.show();
    }
    delay(2);
  }
  ESP.restart();
}

// ---------------------------------------------------------------- Befehle
static int dumpIndex = -1;      // >= 0: Ereignisse werden gerade gesendet
static uint32_t lastDumpSend = 0;

static void handleCmd(const Cmd& c) {
  if (c.len == 0) return;
  const uint8_t* d = c.data + 1;
  switch (c.data[0]) {
    case CMD_SET_TIME: {
      if (c.len < 5) break;
      uint32_t t; memcpy(&t, d, 4);
      uint32_t old = nowEpoch();
      int64_t offset = (int64_t)t - (int64_t)old;
      // Ereignisse ohne gültige Uhrzeit (vor der ersten Verbindung) nachträglich richtigstellen
      bool changed = false;
      for (int i = 0; i < eventCount; i++) {
        if (events[i].epoch < 1600000000UL) { events[i].epoch = (uint32_t)(events[i].epoch + offset); changed = true; }
      }
      if (currentSince < 1600000000UL && currentSince != 0) currentSince = (uint32_t)(currentSince + offset);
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
    case CMD_COLORS:
      if (c.len < 1 + NUM_FACES * 3) break;
      memcpy(colors, d, sizeof(colors));
      prefs.putBytes("col", colors, sizeof(colors));
      if (currentFace != NO_FACE) lightAfterChange();
      break;
    case CMD_CALIBRATE: {
      if (c.len < 2 || d[0] >= NUM_FACES) break;
      float sx = 0, sy = 0, sz = 0, x, y, z;
      for (int i = 0; i < 20; i++) { if (mpuAccel(x, y, z)) { sx += x; sy += y; sz += z; } delay(10); }
      float m = sqrtf(sx * sx + sy * sy + sz * sz);
      if (m < 1) break;
      cal[d[0]][0] = sx / m; cal[d[0]][1] = sy / m; cal[d[0]][2] = sz / m;
      prefs.putBytes("cal", cal, sizeof(cal));
      flashAll(0, 80, 0, 1);
      break;
    }
    case CMD_SHOW_FACE:  // 0xFF beendet die Anzeige
      if (c.len < 2) break;
      if (d[0] >= NUM_FACES) { if (showOverride >= 0) overrideUntil = millis(); break; }
      showOverride = d[0];
      overrideUntil = millis() + 60000;
      break;
    case CMD_LIGHT:
      if (c.len < 3) break;
      brightness = max((uint8_t)10, d[0]);
      lightMode = d[1];
      prefs.putUChar("bri", brightness);
      prefs.putUChar("mode", lightMode);
      if (currentFace != NO_FACE) lightAfterChange();
      break;
    case CMD_PAUSE_FACE:
      if (c.len < 2) break;
      pauseFace = d[0];
      prefs.putUChar("pause", pauseFace);
      break;
    case CMD_UPDATE:
      runUpdateMode();
      break;
    case CMD_RESET_CAL:
      prefs.remove("cal");
      ESP.restart();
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

// ---------------------------------------------------------------- Tiefschlaf
static void goToSleep() {
  ledPower(false);
  NimBLEDevice::deinit(true);
  mpuSleepWithMotionWake();
  esp_deep_sleep_enable_gpio_wakeup(1ULL << PIN_MPU_INT, ESP_GPIO_WAKEUP_GPIO_HIGH);
  esp_deep_sleep_start();
}

// ---------------------------------------------------------------- Setup / Loop
static uint8_t candidate = NO_FACE;
static uint32_t candidateSince = 0;
static uint32_t lastSample = 0;
static uint32_t lastMotion = 0;
static uint32_t lastStateNotify = 0;
static float lx = 0, ly = 0, lz = 0;

void setup() {
  Serial.begin(115200);
  pinMode(PIN_LED_PWR, OUTPUT);
  digitalWrite(PIN_LED_PWR, HIGH);
  pinMode(PIN_MPU_INT, INPUT);
  analogReadResolution(12);
  analogSetPinAttenuation(PIN_BATT, ADC_11db);
  setCpuFrequencyMhz(80);

  cmdQueue = xQueueCreate(16, sizeof(Cmd));
  loadAll();

  Wire.begin(PIN_SDA, PIN_SCL, 400000);
  mpuActive();

  bool fromSleep = esp_sleep_get_wakeup_cause() == ESP_SLEEP_WAKEUP_GPIO;
  if (!fromSleep) flashAll(40, 40, 40, 1);  // Lebenszeichen nach dem Einschalten

  if (batteryMilliVolts() > 1000 && batteryMilliVolts() < 3300) {
    flashAll(80, 0, 0, 3);  // Akku leer
    goToSleep();
  }

  setupBle();
  lastMotion = millis();
}

void loop() {
  Cmd c;
  while (xQueueReceive(cmdQueue, &c, 0) == pdTRUE) handleCmd(c);
  pumpDump();
  updateLeds();

  uint32_t now = millis();
  if (now - lastSample >= 50) {
    lastSample = now;
    float x, y, z;
    if (mpuAccel(x, y, z)) {
      if (fabsf(x - lx) + fabsf(y - ly) + fabsf(z - lz) > 0.08f) lastMotion = now;
      lx = x; ly = y; lz = z;
      uint8_t f = detectFace(x, y, z);
      if (showOverride >= 0) f = NO_FACE;  // beim Kalibrieren nichts aufzeichnen
      if (f != candidate) { candidate = f; candidateSince = now; }
      else if (f != NO_FACE && f != currentFace && now - candidateSince >= 2000) {
        currentFace = f;
        currentSince = nowEpoch();
        addEvent(f);
        updateStateChar(true);
        lightAfterChange();
      }
    }
  }

  if (now - lastStateNotify > 60000) {  // Akkustand jede Minute aktualisieren
    lastStateNotify = now;
    updateStateChar(true);
  }

  // Auf der Pause-Seite und ruhig: nach 5 min schlafen (gleich nach dem Aufwachen nur 30 s)
  bool woke = esp_sleep_get_wakeup_cause() == ESP_SLEEP_WAKEUP_GPIO;
  uint32_t idle = woke && now < 120000 ? 30000 : 5UL * 60 * 1000;
  if (currentFace == pauseFace && pauseFace != NO_FACE && dumpIndex < 0 &&
      now - lastMotion > idle && showOverride < 0) {
    goToSleep();
  }
  // Leerer Akku
  static uint32_t lastBattCheck = 0;
  if (now - lastBattCheck > 30000) {
    lastBattCheck = now;
    uint16_t mv = batteryMilliVolts();
    if (mv > 1000 && mv < 3250) { flashAll(80, 0, 0, 3); goToSleep(); }
  }
  delay(5);
}
