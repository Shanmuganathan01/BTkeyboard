# BT Keyboard

Use your Android phone as a **wireless trackpad, keyboard and shortcut deck** for your Windows PC, over **Bluetooth**. No Wi-Fi and no IP address needed.

![Android](https://img.shields.io/badge/Android-Java-3DDC84?logo=android&logoColor=white)
![Bluetooth](https://img.shields.io/badge/Bluetooth-RFCOMM%20%2F%20SPP-0082FC?logo=bluetooth&logoColor=white)
![Java](https://img.shields.io/badge/PC%20Receiver-Java%20AWT%20Robot-orange)
![Min SDK](https://img.shields.io/badge/Min%20SDK-28%20(Android%209)-blue)

## Screenshots

| Setup | Connected | Shortcut deck | Full-screen trackpad |
|---|---|---|---|
| ![Setup](docs/images/setup.png) | ![Connected](docs/images/connected.png) | ![Deck](docs/images/more-options.png) | ![Fullscreen](docs/images/fullscreen.png) |

## Features

- **Trackpad:** one-finger move, tap to click, two-finger scroll
- **Drag and drop:** hold the left mouse button with the Drag button
- **Smooth scrolling:** joystick-style scroll bar (30 to 9,600 units per second, 120 units = 1 wheel click)
- **Typing sync:** type on the phone and the text appears on the PC, with cursor tracking
- **Voice typing:** speak on the phone and the PC types it
- **12 shortcut buttons:** Ctrl+A, Ctrl+C, Ctrl+V, Ctrl+S, Close Tab, Right Click, PrtScr, Drag, Tab, Win, Esc, Delete
- **Any character:** US-layout keys map directly; other languages and emoji are pasted through the clipboard
- **Full-screen landscape mode** for a bigger trackpad

## How it works

```
Android phone (BT Keyboard app)          Windows PC (KeyboardServer.java)
  Touch / typing / voice                   Bluetooth COM port listener
        |                                          |
   MainActivity  -->  BtHelper  ==RFCOMM (SPP)==>  handle(cmd)  -->  Java AWT Robot
                                                                 -->  PowerShell mouse_event (smooth scroll)
```

1. You touch the trackpad, press a button or type.
2. The app turns that action into a short text command, such as `MOVE:12:-5`.
3. The command is sent over Bluetooth Serial (SPP UUID `00001101-0000-1000-8000-00805F9B34FB`).
4. Windows shows the connection as a virtual COM port.
5. `KeyboardServer` reads each line and performs the action with Java AWT Robot.

### Control protocol

| Command | Action on the PC |
|---|---|
| `MOVE:dx:dy` | Move the pointer |
| `LEFT_CLICK` / `RIGHT_CLICK` | Mouse click |
| `MOUSE_DOWN` / `MOUSE_UP` | Hold or release the left button |
| `SCROLL_UNITS:n` | Smooth scroll (120 units = 1 click) |
| `SCROLL_UP:n` / `SCROLL_DOWN:n` | Scroll n wheel notches |
| `CTRL_A`, `CTRL_C`, `CTRL_V`, `CTRL_S` | Select all, copy, paste, save |
| `CLOSE_ALL` | Ctrl+W (close tab) |
| `ESCAPE`, `DELETE`, `BACKSPACE`, `TAB`, `WINDOWS`, `PRINTSCREEN` | Key taps |
| `<character>` | Types that character |

## Project structure

```
BTKeyboard/
├── app/                      Android app (Java)
│   └── src/main/java/com/shan/btkeyboard/
│       ├── MainActivity.java       UI, gestures, typing, shortcut deck
│       ├── BtHelper.java           Bluetooth RFCOMM (SPP) client
│       └── ScrollBarHelper.java    Joystick scroll engine
├── pc-receiver/
│   └── KeyboardServer.java   Windows receiver
├── docs/                     Documentation and screenshots
└── README.md
```

## Requirements

| Side | Requirement |
|---|---|
| Phone | Android 9 (API 28) or newer, Bluetooth, microphone permission for voice typing |
| PC | Windows with Bluetooth and **Java (JDK)** installed |

## Setup

### 1. Pair the phone with the PC
Pair them in Windows Bluetooth settings. Then add an incoming COM port:
**More Bluetooth options → COM Ports → Add → Incoming**

### 2. Start the PC receiver
```bash
cd pc-receiver
javac KeyboardServer.java
java KeyboardServer
```

### 3. Run the Android app
1. Open the project in **Android Studio**.
2. Run it on your phone (or build the APK).
3. Tap **Connect via Bluetooth**, allow the permissions, and choose your PC from the list.
4. The status changes to **Bluetooth connected to [PC name]**.

## Why Bluetooth Serial and not HID?

Making a phone act as a native Bluetooth keyboard depends on support from the phone maker, and it was restricted on the test device (Vivo V60). RFCOMM serial only needs a normal client socket, so it works on more phones. The trade-off is a small receiver program on the PC.

## Tech stack

| Layer | Technology |
|---|---|
| Android | Java 11, compile/target SDK 36, min SDK 28, AppCompat, Material, ConstraintLayout |
| Link | Bluetooth RFCOMM, Serial Port Profile (SPP) |
| PC receiver | Java (AWT Robot, MouseInfo, clipboard), Windows PowerShell |
| Smooth scroll | Windows `user32` `mouse_event` with sub-120 wheel deltas |

## Limitations and future work

- Windows only: the Bluetooth listener and smooth scroll use Windows features. Other systems get whole-click scrolling.
- Key mapping assumes a US keyboard layout.
- Planned: Wi-Fi/hotspot auto-discovery and a tray-icon app so nothing is started by hand.

## Author

**Shanmuganathan** · B.Tech Information Technology, P.A. College of Engineering and Technology, Pollachi
GitHub: [@Shanmuganathan01](https://github.com/Shanmuganathan01)
