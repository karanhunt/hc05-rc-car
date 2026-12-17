# HC-05 RC Car (Arduino Uno + Android)

## What this is
- `firmware/rc_car/rc_car.ino` — Arduino Uno sketch (drive + sensors + HC-05 telemetry)
- `android-app/` — Native Android app (Kotlin/XML, min SDK 26) that connects over Bluetooth Classic (SPP) and shows live sensor data + controls.
- `build/firmware/` — PlatformIO build project used to compile/upload the firmware.

## Wiring (fixed)
| Component | Pin | Arduino |
|---|---|---|
| HC-05 TXD | data | D2 (SoftwareSerial RX) |
| HC-05 RXD | data (via divider) | D3 (SoftwareSerial TX, **1k/2k voltage divider**) |
| L298N IN1 | | D7 |
| L298N IN2 | | D8 |
| L298N IN3 | | D9 |
| L298N IN4 | | D10 |
| L298N ENA/ENB | jumpers | ON (no PWM speed control) |
| Servo SG90 signal | | D4 |
| HC-SR04 TRIG | | D11 |
| HC-SR04 ECHO | | D12 |
| DHT11 DATA | | D13 |
| MQ-2 AO | analog | A0 |
| Soil moisture AO | analog | A1 |

Power notes:
- Motors/L298N powered from battery (not from Arduino 5V).
- Arduino 5V/GND to HC-05 VCC/GND and sensors.
- Servo ideally on its own 5V supply (share common GND).
- **All grounds common.**
- HC-05 RXD is not 5V tolerant: use a 1k/2k divider from Arduino D3 to HC-05 RXD.

## Bluetooth protocol (9600 baud, `\n` line endings)
### App -> Arduino
- `F` forward, `B` backward, `L` left (spin), `R` right (spin), `S` stop
- `V<angle>` e.g. `V90` sets servo 0-180
- App resends drive command every 100 ms while held; sends `S` on release.

### Arduino -> App (every 500 ms)
`D:24,G:310,T:28,H:60,M:42,V:90\n`
- `D` distance cm (0 = no echo/out of range)
- `G` MQ-2 raw ADC 0-1023 (NOT ppm)
- `T` temperature °C (DHT11)
- `H` humidity % (DHT11)
- `M` soil moisture 0-100 %
- `V` servo angle degrees

## Firmware build / flash
### Option A: Arduino IDE
1. Open `firmware/rc_car/rc_car.ino`.
2. Install libraries: **DHT sensor library** (Adafruit) + **Adafruit Unified Sensor** (Servo/SoftwareSerial are built-in).
3. Board: **Arduino Uno**, Port: your COM port (e.g. COM16), baud 9600.
4. Upload.

### Option B: PlatformIO (used to verify build here)
```powershell
cd build\firmware
platformio run                 # build
platformio run -t upload --upload-port COM16   # upload
platformio device monitor -b 9600              # serial monitor
```

## Android app build / install
### Android Studio
1. Open `android-app/` in Android Studio.
2. Let Gradle sync (uses Android SDK; `local.properties` points to `C:\Users\ASUS\.android-dev\sdk` — update if your SDK path differs).
3. Build > Build APK(s), or Run on a device/emulator.

### Command line (Gradle)
```powershell
cd android-app
$env:JAVA_HOME="C:\Users\ASUS\.android-dev\jdk17"
.\gradlew :app:assembleDebug   # if wrapper present
# or use an installed gradle:
# gradle :app:assembleDebug
```
APK output: `app/build/outputs/apk/debug/app-debug.apk`

Install to a connected device/emulator:
```powershell
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Notes:
- The app uses **Bluetooth Classic SPP** (HC-05). It works on a real Android phone. Android emulators generally do **not** have real Bluetooth; use a physical phone for the actual HC-05 link.
- Pair HC-05 in system Bluetooth first (default PIN often `1234` or `0000`), then open the app and tap Connect.
- The app shows a debug RX/TX log panel to diagnose Bluetooth issues.

## Calibration / tuning
- **Soil moisture**: in `rc_car.ino` set `SOIL_DRY` (raw reading in dry air/soil) and `SOIL_WET` (raw in wet water/soil). Most resistive sensors read higher when dry.
- **MQ-2**: needs ~20s warm-up after power-on; raw ADC only is sent (no ppm calibration).
- **Obstacle stop**: triggers when moving forward and distance is 1–15 cm (`OBSTACLE_CM`).
- **Failsafe**: motors stop if no valid command arrives for 500 ms while moving (app resends every 100 ms while a button is held).
- **DHT11**: read every 2s; last good value is kept on read failure.

## Test order
1. Flash firmware, test drive from Serial Monitor (`F B L R S`), then from "Serial Bluetooth Terminal" phone app.
2. Confirm `D:` and `V:` in telemetry.
3. Confirm full telemetry line `D,G,T,H,M,V`.
4. App: Connect screen + raw debug log, then full dashboard.
5. Verify: obstacle auto-stop, disconnect failsafe (~0.5s), servo slider, all 5 readings live.
