#pragma once

#include <Arduino.h>

// Adjust these pins to the pinout shown in your MICRO station.
// Use -1 to disable a pin in software.
static constexpr int BUTTON_A_PIN = 32;
static constexpr int BUTTON_B_PIN = 33;
static constexpr int BUTTON_C_PIN = 25;
static constexpr int BUTTON_D_PIN = 26;
static constexpr int READY_BUTTON_PIN = 27;

static constexpr int LED_CORRECT_PIN = 14;
static constexpr int LED_WRONG_PIN = 12;
static constexpr int LED_READY_PIN = 13;
static constexpr int LED_WAITING_PIN = 15;

static constexpr int OLED_SDA_PIN = 21;
static constexpr int OLED_SCL_PIN = 22;
static constexpr int OLED_RESET_PIN = -1;
static constexpr uint8_t OLED_I2C_ADDRESS = 0x3C;

static constexpr int RFID_SS_PIN = 5;
static constexpr int RFID_RST_PIN = 17;

static constexpr unsigned long BUTTON_DEBOUNCE_MS = 50;
static constexpr unsigned long OLED_REFRESH_MS = 150;
static constexpr unsigned long STATUS_LED_PULSE_MS = 2000;
