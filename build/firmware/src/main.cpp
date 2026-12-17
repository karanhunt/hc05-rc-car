#include <Arduino.h>
#include <SoftwareSerial.h>
#include <Servo.h>
#include <DHT.h>

// --- Pins (fixed) ---
const uint8_t BT_RX_PIN = 2;      // Arduino RX  <- HC-05 TXD
const uint8_t BT_TX_PIN = 3;      // Arduino TX  -> HC-05 RXD (via 1k/2k divider)
const uint8_t IN1_PIN = 7;
const uint8_t IN2_PIN = 8;
const uint8_t IN3_PIN = 9;
const uint8_t IN4_PIN = 10;
const uint8_t SERVO_PIN = 4;
const uint8_t TRIG_PIN = 11;
const uint8_t ECHO_PIN = 12;
const uint8_t DHT_PIN = 13;
const uint8_t MQ2_PIN = A0;
const uint8_t SOIL_PIN = A1;

// --- Config ---
const unsigned long TELEMETRY_MS = 500;
const unsigned long ULTRASONIC_MS = 100;
const unsigned long DHT_MS = 2000;
const unsigned long ANALOG_MS = 500;
const unsigned long FAILSAFE_MS = 500;
const unsigned long PULSE_TIMEOUT_US = 30000; // 30 ms
const int OBSTACLE_CM = 15;

// Soil moisture calibration (raw ADC from analogRead):
// Put the sensor in dry air/soil and note the raw value -> SOIL_DRY.
// Put it in wet water/soil and note the raw value -> SOIL_WET.
// Most resistive soil sensors read HIGH when dry and LOW when wet.
const int SOIL_DRY = 800;
const int SOIL_WET = 400;

#define DHTTYPE DHT11

SoftwareSerial bt(BT_RX_PIN, BT_TX_PIN); // RX, TX
Servo servo;
DHT dht(DHT_PIN, DHTTYPE);

enum DriveState { DRIVE_STOP, DRIVE_FORWARD, DRIVE_BACKWARD, DRIVE_LEFT, DRIVE_RIGHT };
void receiveCommands(unsigned long now);
void handleIncomingChar(char c, unsigned long now, bool fromBt);
bool isDriveLetter(char c);
void processCommandLine(const char *line, unsigned long now, bool fromBt);
void handleCommand(char cmd, unsigned long now);
void controlMotors(bool in1, bool in2, bool in3, bool in4);
void forward();
void backward();
void turnLeft();
void turnRight();
void stopCar();
void setServo(int angle);
void readUltrasonic();
void readGas();
void readDHT(bool force);
void readSoil();
void sendTelemetry();

DriveState driveState = DRIVE_STOP;

char cmdBuffer[16];
uint8_t cmdLen = 0;

int distanceCm = 0;
int gasRaw = 0;
int temperatureC = 0;
int humidityPct = 0;
int soilPct = 0;
int servoAngle = 90;
bool dhtValid = false;

unsigned long lastTelemetryMs = 0;
unsigned long lastUltrasonicMs = 0;
unsigned long lastDhtMs = 0;
unsigned long lastAnalogMs = 0;
unsigned long lastCommandMs = 0;

void setup() {
  Serial.begin(9600);
  bt.begin(9600);

  pinMode(IN1_PIN, OUTPUT);
  pinMode(IN2_PIN, OUTPUT);
  pinMode(IN3_PIN, OUTPUT);
  pinMode(IN4_PIN, OUTPUT);
  pinMode(TRIG_PIN, OUTPUT);
  pinMode(ECHO_PIN, INPUT);

  stopCar();
  servo.attach(SERVO_PIN);
  setServo(90);
  dht.begin();

  // Initial sensor reads
  readUltrasonic();
  readGas();
  readSoil();
  readDHT(true);

  lastCommandMs = millis(); // don't trigger failsafe before first command
  Serial.println(F("RC car ready (9600). Commands: F B L R S V<0-180>"));
  Serial.println(F("HC-05 pins: RX=D2 (from HC-05 TXD), TX=D3 (to HC-05 RXD). Waiting for BT/USB input..."));
}

void loop() {
  unsigned long now = millis();

  receiveCommands(now);

  if (now - lastUltrasonicMs >= ULTRASONIC_MS) {
    lastUltrasonicMs = now;
    readUltrasonic();
  }

  if (now - lastAnalogMs >= ANALOG_MS) {
    lastAnalogMs = now;
    readGas();
    readSoil();
  }

  if (now - lastDhtMs >= DHT_MS) {
    lastDhtMs = now;
    readDHT(false);
  }

  // Safety: obstacle stop while moving forward
  if (driveState == DRIVE_FORWARD && distanceCm > 0 && distanceCm < OBSTACLE_CM) {
    stopCar();
    Serial.println(F("Auto-stop: obstacle"));
  }

  // Safety: failsafe if no command received recently while moving
  if (driveState != DRIVE_STOP && (now - lastCommandMs > FAILSAFE_MS)) {
    stopCar();
    Serial.println(F("Auto-stop: failsafe"));
  }

  if (now - lastTelemetryMs >= TELEMETRY_MS) {
    lastTelemetryMs = now;
    sendTelemetry();
  }
}

void receiveCommands(unsigned long now) {
  while (bt.available() > 0) {
    char c = (char)bt.read();
    handleIncomingChar(c, now, true);
  }
  while (Serial.available() > 0) {
    char c = (char)Serial.read();
    handleIncomingChar(c, now, false);
  }
}

void handleIncomingChar(char c, unsigned long now, bool fromBt) {
  if (fromBt) {
    Serial.print(F("[BT] rx="));
    if (c == '\r') Serial.print(F("\\r"));
    else if (c == '\n') Serial.print(F("\\n"));
    else if (c >= 32 && c <= 126) {
      Serial.print('\'');
      Serial.print(c);
      Serial.print('\'');
    } else {
      Serial.print('?');
    }
    Serial.print(F(" (0x"));
    if ((uint8_t)c < 0x10) Serial.print('0');
    Serial.print((uint8_t)c, HEX);
    Serial.println(')');
  }

  if (c == '\r') return;

  if (c == '\n') {
    if (cmdLen > 0) {
      cmdBuffer[cmdLen] = '\0';
      processCommandLine(cmdBuffer, now, fromBt);
      cmdLen = 0;
    }
    return;
  }

  // Tolerant: act immediately on single-letter drive commands even without newline
  if (cmdLen == 0 && isDriveLetter(c)) {
    char tmp[2] = {c, '\0'};
    processCommandLine(tmp, now, fromBt);
    return;
  }

  if (cmdLen < sizeof(cmdBuffer) - 1) {
    cmdBuffer[cmdLen++] = c;
  } else {
    // overflow: reset buffer
    cmdLen = 0;
  }
}

bool isDriveLetter(char c) {
  char u = toupper((unsigned char)c);
  return (u == 'F' || u == 'B' || u == 'L' || u == 'R' || u == 'S');
}

void processCommandLine(const char *line, unsigned long now, bool fromBt) {
  // skip leading spaces
  while (*line == ' ' || *line == '\t') line++;
  if (*line == '\0') return;

  char u = toupper((unsigned char)line[0]);

  const char *src = fromBt ? "[BT]" : "[USB]";

  if (u == 'V') {
    int angle = atoi(line + 1);
    angle = constrain(angle, 0, 180);
    setServo(angle);
    lastCommandMs = now;
    Serial.print(src);
    Serial.print(F(" CMD servo: "));
    Serial.println(angle);
    return;
  }

  if (isDriveLetter(u)) {
    Serial.print(src);
    Serial.print(' ');
    handleCommand(u, now);
    return;
  }

  // Unknown command: ignore (but do not update failsafe timer)
  Serial.print(src);
  Serial.print(F(" CMD unknown: "));
  Serial.println(line);
}

void handleCommand(char cmd, unsigned long now) {
  lastCommandMs = now;
  Serial.print(F("CMD drive: "));
  Serial.println(cmd);

  switch (cmd) {
    case 'F':
      // Only allow forward if no obstacle
      if (distanceCm > 0 && distanceCm < OBSTACLE_CM) {
        stopCar();
        Serial.println(F("Forward blocked: obstacle"));
      } else {
        forward();
      }
      break;
    case 'B': backward(); break;
    case 'L': turnLeft(); break;
    case 'R': turnRight(); break;
    case 'S': stopCar(); break;
    default: break;
  }
}

void controlMotors(bool in1, bool in2, bool in3, bool in4) {
  digitalWrite(IN1_PIN, in1 ? HIGH : LOW);
  digitalWrite(IN2_PIN, in2 ? HIGH : LOW);
  digitalWrite(IN3_PIN, in3 ? HIGH : LOW);
  digitalWrite(IN4_PIN, in4 ? HIGH : LOW);
}

void forward() {
  driveState = DRIVE_FORWARD;
  controlMotors(true, false, true, false);
}

void backward() {
  driveState = DRIVE_BACKWARD;
  controlMotors(false, true, false, true);
}

void turnLeft() {
  driveState = DRIVE_LEFT;
  // spin left: left motor backward, right motor forward
  controlMotors(false, true, true, false);
}

void turnRight() {
  driveState = DRIVE_RIGHT;
  // spin right: left motor forward, right motor backward
  controlMotors(true, false, false, true);
}

void stopCar() {
  driveState = DRIVE_STOP;
  controlMotors(false, false, false, false);
}

void setServo(int angle) {
  servoAngle = constrain(angle, 0, 180);
  servo.write(servoAngle);
}

void readUltrasonic() {
  digitalWrite(TRIG_PIN, LOW);
  delayMicroseconds(2);
  digitalWrite(TRIG_PIN, HIGH);
  delayMicroseconds(10);
  digitalWrite(TRIG_PIN, LOW);

  unsigned long duration = pulseIn(ECHO_PIN, HIGH, PULSE_TIMEOUT_US);
  if (duration == 0) {
    distanceCm = 0; // no echo / out of range
  } else {
    distanceCm = (int)(duration / 58UL);
    if (distanceCm <= 0) distanceCm = 0;
  }
}

void readGas() {
  gasRaw = analogRead(MQ2_PIN);
  // MQ-2 needs ~20s warm-up after power-on and calibration for real ppm.
  // We send raw ADC (0-1023) only.
}

void readDHT(bool force) {
  (void)force;
  float h = dht.readHumidity();
  float t = dht.readTemperature();
  if (!isnan(h) && !isnan(t)) {
    humidityPct = (int)round(h);
    temperatureC = (int)round(t);
    dhtValid = true;
  }
  // On failure keep last good values.
}

void readSoil() {
  int raw = analogRead(SOIL_PIN);
  // Map raw to 0-100%. Constrain to handle out-of-range calibration.
  int pct = map(raw, SOIL_DRY, SOIL_WET, 0, 100);
  soilPct = constrain(pct, 0, 100);
}

void sendTelemetry() {
  // Format: D:24,G:310,T:28,H:60,M:42,V:90\n
  char buf[64];
  snprintf(buf, sizeof(buf), "D:%d,G:%d,T:%d,H:%d,M:%d,V:%d",
           distanceCm, gasRaw, temperatureC, humidityPct, soilPct, servoAngle);
  bt.println(buf);
  // Do not spam telemetry to USB Serial.
}

