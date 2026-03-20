# Arduino MICROLAB Controller

This folder contains a complete PlatformIO starter for the GEN1002 hardware controller.

## What is implemented

- WiFi and MQTT connection (`iti-mqtt.mni.thm.de:1883` by default).
- Controller registration: `controller/{controllerId}/register`.
- Heartbeat response: `controller/{controllerId}/pong`.
- Hardware ready toggle: `player/{playerId}/ready` with `controllerId` fallback.
- Answer submit on A/B/C/D buttons: `player/{playerId}/answer`.
- RFID scan publish: `controller/{controllerId}/rfid`.
- Device-side message topic: `controller/{controllerId}/message`.
- OLED + LED feedback for state/result/error.

## Important MICRO stability rules

To avoid the known station issues from Moodle (`not flashable` / `OLED stuck`), this code already does:

- Throttled serial logging (no print spam).
- Throttled OLED refresh (`OLED_REFRESH_MS`) instead of writing each loop.
- RFID cooldown (`RFID_COOLDOWN_MS`) to prevent flooding.

Keep these protections enabled when extending the code.

## Setup

1. Open this folder in PlatformIO.
2. Edit `include/secrets.h`:
   - WiFi SSID + password
   - MQTT username/password from `../mqtt_credentials.txt`
   - `MQTT_MESSAGE_PREFIX` must match your group/user prefix
   - unique `CONTROLLER_ID` per station
3. Verify/adjust pins in `include/hardware_config.h` according to MICRO pinout.
4. Build and upload.

## MQTT port split (PATCH from course team)

- Browser clients use WebSocket (`9001`).
- Java backend + hardware controller use TCP (`1883`).

This Arduino project uses TCP (`MQTT_BROKER_PORT_TCP`).
