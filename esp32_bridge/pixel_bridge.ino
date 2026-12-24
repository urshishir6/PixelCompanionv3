/*
 * PixelCompanion ESP32 Peripheral Bridge (Arduino / PlatformIO)
 *
 * Implements the newline-delimited JSON protocol (see PROTOCOL.md) over USB Serial (115200 baud)
 * and optional Wi-Fi TCP server (port 8787). Handles:
 *   - Status RGB LED / NeoPixel color matching Pixel's active emotion
 *   - Servo head nod / tilt cue
 *   - Buzzer chime pattern
 *   - Optional 16x2 I2C LCD telemetry (Daily Korean Word / backend status)
 *   - Button / PIR motion sensor events forwarded back to the Android tablet
 */

#include <Arduino.h>
#include <WiFi.h>
#include <ArduinoJson.h>

// Adjust pins for your ESP32 dev board
static const int PIN_LED_R   = 25;
static const int PIN_LED_G   = 26;
static const int PIN_LED_B   = 27;
static const int PIN_BUZZER  = 14;
static const int PIN_BTN_WAKE = 32;   // active LOW with INPUT_PULLUP
static const int PIN_BTN_WORD = 33;   // active LOW with INPUT_PULLUP
static const int PIN_PIR     = 13;    // optional motion sensor

// Optional Wi-Fi credentials for TCP bridge mode (leave SSID empty for USB Serial-only)
static const char* WIFI_SSID = "";
static const char* WIFI_PASS = "";
static const uint16_t TCP_PORT = 8787;

WiFiServer tcpServer(TCP_PORT);
WiFiClient tcpClient;

unsigned long lastBtnWake = 0;
unsigned long lastBtnWord = 0;
int lastPir = LOW;
String serialBuf;
String tcpBuf;

void setRgbHex(const char* hex) {
  if (!hex || hex[0] != '#' || strlen(hex) < 7) return;
  long val = strtol(hex + 1, nullptr, 16);
  int r = (val >> 16) & 0xFF;
  int g = (val >> 8) & 0xFF;
  int b = val & 0xFF;
  analogWrite(PIN_LED_R, r);
  analogWrite(PIN_LED_G, g);
  analogWrite(PIN_LED_B, b);
}

void playChime(const char* pattern) {
  if (!pattern) return;
  if (strcmp(pattern, "wake") == 0) {
    tone(PIN_BUZZER, 740, 70); delay(80);
    tone(PIN_BUZZER, 1109, 90); delay(95);
    noTone(PIN_BUZZER);
  } else if (strcmp(pattern, "alert") == 0) {
    tone(PIN_BUZZER, 980, 120); delay(140);
    tone(PIN_BUZZER, 980, 120); delay(140);
    noTone(PIN_BUZZER);
  } else {
    tone(PIN_BUZZER, 880, 60); delay(70);
    noTone(PIN_BUZZER);
  }
}

void emitJson(const JsonDocument& doc) {
  String out;
  serializeJson(doc, out);
  Serial.println(out);
  if (tcpClient && tcpClient.connected()) {
    tcpClient.println(out);
  }
}

void handleLine(const String& line) {
  StaticJsonDocument<512> doc;
  if (deserializeJson(doc, line)) return;
  const char* type = doc["type"] | "";

  if (strcmp(type, "hello") == 0) {
    StaticJsonDocument<192> ack;
    ack["type"] = "hello_ack";
    ack["device"] = "esp32_pixel_bridge";
    ack["proto"] = 1;
    emitJson(ack);
  } else if (strcmp(type, "led") == 0) {
    setRgbHex(doc["rgb"] | "#4DE8FF");
  } else if (strcmp(type, "buzzer") == 0) {
    playChime(doc["pattern"] | "chime");
  } else if (strcmp(type, "servo") == 0) {
    // Hook your ESP32Servo library write() here for physical head nod
    int angle = doc["angle"] | 15;
    int repeats = doc["repeats"] | 1;
    StaticJsonDocument<192> evt;
    evt["type"] = "servo_done";
    evt["angle"] = angle;
    evt["repeats"] = repeats;
    emitJson(evt);
  } else if (strcmp(type, "lcd") == 0) {
    // Hook LiquidCrystal_I2C lcd.print() here for secondary display
    const char* l1 = doc["line1"] | "";
    const char* l2 = doc["line2"] | "";
    StaticJsonDocument<192> evt;
    evt["type"] = "lcd_ack";
    evt["line1"] = l1;
    evt["line2"] = l2;
    emitJson(evt);
  }
}

void setup() {
  Serial.begin(115200);
  pinMode(PIN_LED_R, OUTPUT);
  pinMode(PIN_LED_G, OUTPUT);
  pinMode(PIN_LED_B, OUTPUT);
  pinMode(PIN_BUZZER, OUTPUT);
  pinMode(PIN_BTN_WAKE, INPUT_PULLUP);
  pinMode(PIN_BTN_WORD, INPUT_PULLUP);
  pinMode(PIN_PIR, INPUT);

  setRgbHex("#4DE8FF");

  if (strlen(WIFI_SSID) > 0) {
    WiFi.begin(WIFI_SSID, WIFI_PASS);
    unsigned long t0 = millis();
    while (WiFi.status() != WL_CONNECTED && millis() - t0 < 8000) delay(200);
    if (WiFi.status() == WL_CONNECTED) {
      tcpServer.begin();
      StaticJsonDocument<192> doc;
      doc["type"] = "wifi_ready";
      doc["ip"] = WiFi.localIP().toString();
      doc["port"] = TCP_PORT;
      emitJson(doc);
    }
  }
}

void loop() {
  // USB Serial lines
  while (Serial.available() > 0) {
    char c = (char)Serial.read();
    if (c == '\n') {
      serialBuf.trim();
      if (serialBuf.length() > 0) handleLine(serialBuf);
      serialBuf = "";
    } else if (serialBuf.length() < 512) {
      serialBuf += c;
    }
  }

  // Optional TCP client lines
  if (strlen(WIFI_SSID) > 0 && WiFi.status() == WL_CONNECTED) {
    if (!tcpClient || !tcpClient.connected()) {
      WiFiClient next = tcpServer.available();
      if (next) tcpClient = next;
    }
    while (tcpClient && tcpClient.available() > 0) {
      char c = (char)tcpClient.read();
      if (c == '\n') {
        tcpBuf.trim();
        if (tcpBuf.length() > 0) handleLine(tcpBuf);
        tcpBuf = "";
      } else if (tcpBuf.length() < 512) {
        tcpBuf += c;
      }
    }
  }

  // Physical buttons -> tablet events
  unsigned long now = millis();
  if (digitalRead(PIN_BTN_WAKE) == LOW && now - lastBtnWake > 500) {
    lastBtnWake = now;
    StaticJsonDocument<128> evt;
    evt["type"] = "button";
    evt["id"] = "wake";
    emitJson(evt);
  }
  if (digitalRead(PIN_BTN_WORD) == LOW && now - lastBtnWord > 500) {
    lastBtnWord = now;
    StaticJsonDocument<128> evt;
    evt["type"] = "button";
    evt["id"] = "korean_word";
    emitJson(evt);
  }

  // Optional PIR motion sensor
  int pir = digitalRead(PIN_PIR);
  if (pir == HIGH && lastPir == LOW) {
    StaticJsonDocument<128> evt;
    evt["type"] = "motion";
    evt["sensor"] = "pir";
    emitJson(evt);
  }
  lastPir = pir;
}
