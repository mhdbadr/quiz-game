#include <Arduino.h>
#include <ArduinoJson.h>
#include <PubSubClient.h>
#include <WiFi.h>
#include <cstring>

#include <Adafruit_GFX.h>
#include <Adafruit_SSD1306.h>
#include <MFRC522.h>
#include <SPI.h>
#include <Wire.h>

#include "hardware_config.h"
#include "secrets.h"

namespace {
constexpr int SCREEN_WIDTH = 128;
constexpr int SCREEN_HEIGHT = 64;
constexpr unsigned long WIFI_RETRY_MS = 4000;
constexpr unsigned long MQTT_RETRY_MS = 3000;
constexpr unsigned long RFID_COOLDOWN_MS = 1500;
constexpr unsigned long SERIAL_LOG_MIN_GAP_MS = 140;
constexpr unsigned long DISPLAY_BOOT_DELAY_MS = 500;

class ThrottledLogger {
public:
  explicit ThrottledLogger(unsigned long minGapMs) : minGapMs_(minGapMs) {}

  void info(const String &message) { log("INFO", message); }
  void warn(const String &message) { log("WARN", message); }
  void error(const String &message) { log("ERROR", message); }

private:
  unsigned long minGapMs_;
  unsigned long lastLogAtMs_ = 0;

  void log(const char *level, const String &message) {
    if (!Serial) return;

    const unsigned long now = millis();
    if (now - lastLogAtMs_ < minGapMs_) return;

    Serial.print("[");
    Serial.print(level);
    Serial.print("] ");
    Serial.println(message);
    lastLogAtMs_ = now;
  }
};

struct DebouncedButton {
  int pin = -1;
  bool enabled = false;
  bool stableLevel = HIGH;
  bool rawLevel = HIGH;
  unsigned long changedAtMs = 0;
};

struct RuntimeState {
  String prefix;
  String controllerId = CONTROLLER_ID;
  String playerId;
  String subscribedPlayerId;
  String playerName = "Not bound";
  String displayLine1 = "Booting...";
  String displayLine2;
  String displayLine3;
  bool displayDirty = true;
  bool ready = false;
  bool questionActive = false;
  bool answeredCurrentQuestion = false;
  bool connectedToMqtt = false;
  unsigned long questionStartedAtMs = 0;
  long currentQuestionId = 0;
  double score = 0.0;
  String lastRfidTag;
  unsigned long lastRfidPublishedAtMs = 0;
  unsigned long feedbackLedUntilMs = 0;
  int feedbackLedPin = -1;
};

WiFiClient wifiClient;
PubSubClient mqttClient(wifiClient);
Adafruit_SSD1306 display(SCREEN_WIDTH, SCREEN_HEIGHT, &Wire, OLED_RESET_PIN);
MFRC522 rfid(RFID_SS_PIN, RFID_RST_PIN);

ThrottledLogger logger(SERIAL_LOG_MIN_GAP_MS);
RuntimeState state;

DebouncedButton answerA;
DebouncedButton answerB;
DebouncedButton answerC;
DebouncedButton answerD;
DebouncedButton readyButton;

bool displayReady = false;
unsigned long nextDisplayUpdateAtMs = 0;
unsigned long lastWifiAttemptAtMs = 0;
unsigned long lastMqttAttemptAtMs = 0;

String normalizePrefix(const char *prefix) {
  String value = prefix == nullptr ? "" : String(prefix);
  if (!value.endsWith("/")) value += "/";
  return value;
}

String topicController(const String &action) {
  return state.prefix + "controller/" + state.controllerId + "/" + action;
}

String topicGame(const String &action) {
  return state.prefix + "game/" + action;
}

String topicPlayer(const String &playerId, const String &action) {
  return state.prefix + "player/" + playerId + "/" + action;
}

void queueDisplay(const String &line1, const String &line2 = "", const String &line3 = "") {
  state.displayLine1 = line1;
  state.displayLine2 = line2;
  state.displayLine3 = line3;
  state.displayDirty = true;
}

void flushDisplay() {
  if (!displayReady) return;
  if (!state.displayDirty) return;

  const unsigned long now = millis();
  if (now < nextDisplayUpdateAtMs) return;
  nextDisplayUpdateAtMs = now + OLED_REFRESH_MS;

  display.clearDisplay();
  display.setTextSize(1);
  display.setTextColor(SSD1306_WHITE);
  display.setCursor(0, 0);
  display.println(state.displayLine1);
  display.setCursor(0, 20);
  display.println(state.displayLine2);
  display.setCursor(0, 40);
  display.println(state.displayLine3);
  display.display();
  state.displayDirty = false;
}

void pinModeOutputIfEnabled(int pin) {
  if (pin < 0) return;
  pinMode(pin, OUTPUT);
  digitalWrite(pin, LOW);
}

void setLed(int pin, bool on) {
  if (pin < 0) return;
  digitalWrite(pin, on ? HIGH : LOW);
}

void updateReadyLed() { setLed(LED_READY_PIN, state.ready); }

void clearFeedbackLedIfNeeded() {
  if (state.feedbackLedPin < 0) return;
  if (millis() < state.feedbackLedUntilMs) return;

  digitalWrite(state.feedbackLedPin, LOW);
  state.feedbackLedPin = -1;
  state.feedbackLedUntilMs = 0;
}

void pulseFeedbackLed(int pin) {
  if (pin < 0) return;
  digitalWrite(pin, HIGH);
  state.feedbackLedPin = pin;
  state.feedbackLedUntilMs = millis() + STATUS_LED_PULSE_MS;
}

void initButton(DebouncedButton &button, int pin) {
  if (pin < 0) {
    button.enabled = false;
    return;
  }

  button.pin = pin;
  button.enabled = true;
  pinMode(pin, INPUT_PULLUP);
  button.stableLevel = digitalRead(pin);
  button.rawLevel = button.stableLevel;
  button.changedAtMs = millis();
}

bool readPressedEvent(DebouncedButton &button) {
  if (!button.enabled) return false;

  const unsigned long now = millis();
  const bool currentRaw = digitalRead(button.pin);
  if (currentRaw != button.rawLevel) {
    button.rawLevel = currentRaw;
    button.changedAtMs = now;
  }

  if (now - button.changedAtMs < BUTTON_DEBOUNCE_MS) return false;
  if (button.stableLevel == button.rawLevel) return false;

  button.stableLevel = button.rawLevel;
  return button.stableLevel == LOW;
}

bool publishJson(const String &topic, const JsonDocument &doc) {
  char payload[512];
  const size_t written = serializeJson(doc, payload, sizeof(payload));
  if (written == 0) {
    logger.warn("Could not serialize MQTT payload");
    return false;
  }
  return mqttClient.publish(topic.c_str(), reinterpret_cast<const uint8_t *>(payload), written, false);
}

void subscribePlayerTopicsIfNeeded() {
  if (!mqttClient.connected()) return;
  if (state.playerId.isEmpty()) return;
  if (state.playerId == state.subscribedPlayerId) return;

  if (!state.subscribedPlayerId.isEmpty()) {
    mqttClient.unsubscribe(topicPlayer(state.subscribedPlayerId, "status").c_str());
    mqttClient.unsubscribe(topicPlayer(state.subscribedPlayerId, "result").c_str());
  }

  const bool statusOk = mqttClient.subscribe(topicPlayer(state.playerId, "status").c_str(), 1);
  const bool resultOk = mqttClient.subscribe(topicPlayer(state.playerId, "result").c_str(), 1);
  if (statusOk && resultOk) {
    state.subscribedPlayerId = state.playerId;
    logger.info("Subscribed to player topics for " + state.playerId);
  } else {
    logger.warn("Failed to subscribe to player topics");
  }
}

void publishControllerRegister() {
  StaticJsonDocument<128> doc;
  doc["controllerType"] = "HARDWARE";
  doc["fw"] = "microlab-v1";
  publishJson(topicController("register"), doc);
}

void publishControllerPong(const String &requestId, const String &kind) {
  StaticJsonDocument<128> doc;
  doc["requestId"] = requestId;
  doc["kind"] = kind;
  doc["ts"] = static_cast<long>(millis());
  publishJson(topicController("pong"), doc);
}

void publishReadyState(bool ready) {
  if (state.playerId.isEmpty()) {
    logger.warn("Ready ignored because no playerId is known");
    return;
  }

  StaticJsonDocument<128> doc;
  doc["ready"] = ready;
  doc["controllerId"] = state.controllerId;
  if (publishJson(topicPlayer(state.playerId, "ready"), doc)) {
    state.ready = ready;
    updateReadyLed();
    queueDisplay(
        state.playerName,
        ready ? "READY" : "NOT READY",
        "Score: " + String(state.score, 2));
  }
}

void publishAnswer(char selectedOption) {
  if (state.playerId.isEmpty() || state.currentQuestionId <= 0) return;
  if (!state.questionActive || state.answeredCurrentQuestion) return;

  const long responseTimeMs = static_cast<long>(millis() - state.questionStartedAtMs);
  StaticJsonDocument<192> doc;
  doc["questionId"] = state.currentQuestionId;
  doc["selectedOption"] = String(selectedOption);
  doc["responseTimeMs"] = responseTimeMs;

  if (publishJson(topicPlayer(state.playerId, "answer"), doc)) {
    state.answeredCurrentQuestion = true;
    queueDisplay(state.playerName, String("Answer: ") + selectedOption, "Waiting result...");
  }
}

String formatRfid(const MFRC522::Uid &uid) {
  String tag;
  tag.reserve(uid.size * 3);
  for (byte i = 0; i < uid.size; i++) {
    if (i > 0) tag += ' ';
    if (uid.uidByte[i] < 0x10) tag += '0';
    tag += String(uid.uidByte[i], HEX);
  }
  tag.toUpperCase();
  return tag;
}

void publishRfidTag(const String &rfidTag) {
  StaticJsonDocument<128> doc;
  doc["rfidTag"] = rfidTag;
  if (publishJson(topicController("rfid"), doc)) {
    queueDisplay("RFID sent", rfidTag, "Waiting login...");
    logger.info("RFID published: " + rfidTag);
  } else {
    queueDisplay("RFID send failed", rfidTag, "Check MQTT");
  }
}

void handlePlayerStatus(const JsonDocument &doc) {
  if (doc.containsKey("playerId")) {
    state.playerId = String(doc["playerId"].as<const char *>());
    subscribePlayerTopicsIfNeeded();
  }
  if (doc.containsKey("username")) {
    state.playerName = String(doc["username"].as<const char *>());
  }
  if (doc.containsKey("ready")) {
    state.ready = doc["ready"].as<bool>();
    updateReadyLed();
  }
  if (doc.containsKey("score")) {
    state.score = doc["score"].as<double>();
  }

  const bool disconnected = doc["disconnected"] | false;
  if (disconnected) {
    queueDisplay(state.playerName, "DISCONNECTED", "Rebind required");
    return;
  }

  queueDisplay(
      state.playerName,
      state.ready ? "READY" : "NOT READY",
      "Score: " + String(state.score, 2));
}

void handlePlayerResult(const JsonDocument &doc) {
  const bool correct = doc["correct"] | false;
  const double points = doc["points"] | 0.0;
  state.score += points;

  if (correct) {
    pulseFeedbackLed(LED_CORRECT_PIN);
    queueDisplay(state.playerName, "Correct +" + String(points, 2), "Score: " + String(state.score, 2));
  } else {
    pulseFeedbackLed(LED_WRONG_PIN);
    queueDisplay(state.playerName, "Wrong", "Score: " + String(state.score, 2));
  }
}

void handleGameState(const JsonDocument &doc) {
  const String gameState = String(doc["state"] | "WAITING");
  if (gameState == "QUESTION") {
    state.questionActive = true;
    state.answeredCurrentQuestion = false;
    state.questionStartedAtMs = millis();
    setLed(LED_WAITING_PIN, false);
    queueDisplay(state.playerName, "QUESTION", "Pick A/B/C/D");
    return;
  }

  if (gameState == "COUNTDOWN") {
    state.questionActive = false;
    state.answeredCurrentQuestion = false;
    setLed(LED_WAITING_PIN, true);
    queueDisplay(state.playerName, "COUNTDOWN", "Get ready...");
    return;
  }

  if (gameState == "EVALUATION") {
    state.questionActive = false;
    setLed(LED_WAITING_PIN, true);
    queueDisplay(state.playerName, "EVALUATION", "Checking result...");
    return;
  }

  if (gameState == "LOBBY") {
    state.questionActive = false;
    state.answeredCurrentQuestion = false;
    state.currentQuestionId = 0;
    setLed(LED_WAITING_PIN, false);
    queueDisplay(state.playerName, state.ready ? "READY" : "NOT READY", "Waiting start");
    return;
  }

  if (gameState == "END") {
    state.questionActive = false;
    state.answeredCurrentQuestion = false;
    state.currentQuestionId = 0;
    setLed(LED_WAITING_PIN, false);
    queueDisplay(state.playerName, "GAME END", "Score: " + String(state.score, 2));
  }
}

void handleGameQuestion(const JsonDocument &doc) {
  state.questionActive = true;
  state.answeredCurrentQuestion = false;
  state.questionStartedAtMs = millis();
  state.currentQuestionId = doc["questionId"] | 0;
  const int questionIndex = doc["questionIndex"] | 0;
  const int totalQuestions = doc["totalQuestions"] | 0;

  queueDisplay(
      state.playerName,
      "Q " + String(questionIndex) + "/" + String(totalQuestions),
      "Use A/B/C/D");
}

void handleControllerMessage(const JsonDocument &doc) {
  const String message = String(doc["message"] | "");
  if (message.length() == 0) return;
  queueDisplay("Controller", message, "");
}

void handleControllerSession(const JsonDocument &doc) {
  const String playerId = String(doc["playerId"] | "");
  if (playerId.length() == 0) return;

  state.playerId = playerId;
  if (doc.containsKey("username")) {
    const char *username = doc["username"];
    if (username != nullptr && strlen(username) > 0) {
      state.playerName = String(username);
    }
  }
  subscribePlayerTopicsIfNeeded();
  queueDisplay(state.playerName, "BOUND", "playerId: " + state.playerId);
}

void onMqttMessage(char *topic, uint8_t *payload, unsigned int length) {
  String topicName(topic);
  String payloadText;
  payloadText.reserve(length);
  for (unsigned int i = 0; i < length; i++) payloadText += static_cast<char>(payload[i]);

  StaticJsonDocument<768> doc;
  const auto error = deserializeJson(doc, payloadText);
  if (error) {
    logger.warn("Invalid JSON payload on topic " + topicName);
    return;
  }

  if (topicName == topicController("ping")) {
    publishControllerPong(String(doc["requestId"] | ""), String(doc["kind"] | "heartbeat"));
    return;
  }
  if (topicName == topicController("message")) {
    handleControllerMessage(doc);
    return;
  }
  if (topicName == topicController("session")) {
    handleControllerSession(doc);
    return;
  }
  if (topicName == topicGame("state")) {
    handleGameState(doc);
    return;
  }
  if (topicName == topicGame("countdown")) {
    const int secondsLeft = doc["secondsLeft"] | 0;
    queueDisplay(state.playerName, "COUNTDOWN", String(secondsLeft) + "s");
    return;
  }
  if (topicName == topicGame("question")) {
    handleGameQuestion(doc);
    return;
  }
  if (topicName == topicGame("end")) {
    queueDisplay(state.playerName, "GAME END", "Score: " + String(state.score, 2));
    return;
  }

  if (!state.playerId.isEmpty() && topicName == topicPlayer(state.playerId, "status")) {
    handlePlayerStatus(doc);
    return;
  }
  if (!state.playerId.isEmpty() && topicName == topicPlayer(state.playerId, "result")) {
    handlePlayerResult(doc);
  }
}

void subscribeCoreTopics() {
  mqttClient.subscribe(topicController("ping").c_str(), 1);
  mqttClient.subscribe(topicController("message").c_str(), 1);
  mqttClient.subscribe(topicController("session").c_str(), 1);
  mqttClient.subscribe(topicGame("state").c_str(), 1);
  mqttClient.subscribe(topicGame("countdown").c_str(), 1);
  mqttClient.subscribe(topicGame("question").c_str(), 1);
  mqttClient.subscribe(topicGame("end").c_str(), 1);
}

void ensureWifiConnected() {
  if (WiFi.status() == WL_CONNECTED) return;

  const unsigned long now = millis();
  if (now - lastWifiAttemptAtMs < WIFI_RETRY_MS) return;
  lastWifiAttemptAtMs = now;

  logger.info("Connecting WiFi...");
  queueDisplay("WiFi", "Connecting...", "");
  WiFi.mode(WIFI_STA);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
}

void ensureMqttConnected() {
  if (WiFi.status() != WL_CONNECTED) return;
  if (mqttClient.connected()) return;

  const unsigned long now = millis();
  if (now - lastMqttAttemptAtMs < MQTT_RETRY_MS) return;
  lastMqttAttemptAtMs = now;

  logger.info("Connecting MQTT...");
  queueDisplay("MQTT", "Connecting...", "");
  const bool connected = mqttClient.connect(state.controllerId.c_str(), MQTT_USERNAME, MQTT_PASSWORD);
  state.connectedToMqtt = connected;
  if (!connected) {
    logger.warn("MQTT connect failed");
    return;
  }

  logger.info("MQTT connected");
  subscribeCoreTopics();
  subscribePlayerTopicsIfNeeded();
  publishControllerRegister();
  queueDisplay(state.playerName, state.ready ? "READY" : "NOT READY", "MQTT connected");
}

void pollButtons() {
  if (readPressedEvent(answerA)) publishAnswer('A');
  if (readPressedEvent(answerB)) publishAnswer('B');
  if (readPressedEvent(answerC)) publishAnswer('C');
  if (readPressedEvent(answerD)) publishAnswer('D');
  if (readPressedEvent(readyButton)) publishReadyState(!state.ready);
}

void pollRfid() {
  if (!mqttClient.connected()) return;
  if (!rfid.PICC_IsNewCardPresent()) return;
  if (!rfid.PICC_ReadCardSerial()) return;

  const String tag = formatRfid(rfid.uid);
  const unsigned long now = millis();
  if (tag == state.lastRfidTag && now - state.lastRfidPublishedAtMs < RFID_COOLDOWN_MS) {
    rfid.PICC_HaltA();
    rfid.PCD_StopCrypto1();
    return;
  }

  state.lastRfidTag = tag;
  state.lastRfidPublishedAtMs = now;
  publishRfidTag(tag);

  rfid.PICC_HaltA();
  rfid.PCD_StopCrypto1();
}

void initDisplay() {
  for (int attempt = 0; attempt < 3; attempt++) {
    if (display.begin(SSD1306_SWITCHCAPVCC, OLED_I2C_ADDRESS)) {
      displayReady = true;
      display.clearDisplay();
      display.display();
      queueDisplay("MICRO Controller", "Booted", state.controllerId);
      return;
    }
    delay(100);
  }
  displayReady = false;
  logger.warn("OLED init failed. Running without display.");
}
} // namespace

void setup() {
  Serial.begin(115200);
  delay(DISPLAY_BOOT_DELAY_MS);

  state.prefix = normalizePrefix(MQTT_MESSAGE_PREFIX);
  logger.info("Controller boot: " + state.controllerId);

  pinModeOutputIfEnabled(LED_CORRECT_PIN);
  pinModeOutputIfEnabled(LED_WRONG_PIN);
  pinModeOutputIfEnabled(LED_READY_PIN);
  pinModeOutputIfEnabled(LED_WAITING_PIN);

  initButton(answerA, BUTTON_A_PIN);
  initButton(answerB, BUTTON_B_PIN);
  initButton(answerC, BUTTON_C_PIN);
  initButton(answerD, BUTTON_D_PIN);
  initButton(readyButton, READY_BUTTON_PIN);

  Wire.begin(OLED_SDA_PIN, OLED_SCL_PIN);
  initDisplay();
  flushDisplay();

  SPI.begin();
  rfid.PCD_Init();

  mqttClient.setServer(MQTT_BROKER_HOST, MQTT_BROKER_PORT_TCP);
  mqttClient.setCallback(onMqttMessage);
}

void loop() {
  ensureWifiConnected();
  ensureMqttConnected();

  if (mqttClient.connected()) {
    mqttClient.loop();
    subscribePlayerTopicsIfNeeded();
  }

  pollButtons();
  pollRfid();
  clearFeedbackLedIfNeeded();
  flushDisplay();
}
