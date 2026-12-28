# Privacy notice

## SwitchMonitor 2

SwitchMonitor 2 stores its settings, profiles, learned monitor settings, paired phones and logs on your computer in `%LOCALAPPDATA%\SwitchMonitor-v2`. Nothing is uploaded by the application.

The application connects to the internet only to GitHub: it looks for a newer release (when it starts, every few hours and on *Check now*), downloads an update when you accept one, and downloads the shared monitor database when you press **Download** in Settings. Each request discloses ordinary metadata, such as your IP address, to GitHub under [GitHub's privacy statement](https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement).

**Camera.** Presence and the air gestures are off until you turn them on. While on, the camera of the computer, phone or tablet is read on that device: pictures are analyzed there and thrown away, never saved or sent. What travels between your devices is only the result (someone is there or not, a brightness or volume level). SwitchMonitor does not ask for your location.

**Phone screen.** When you share it, the phone's picture, its sound (if you allow it) and what you type from the computer travel encrypted between that phone and that computer only; nothing is recorded or uploaded. The phone lets a computer start without a tap only if you turn that on for it (and Android's own capture question was switched off beforehand), and it keeps a short local history of when its screen was shown.

**Phone access** is off until you turn it on in *Settings → Phone*. While it is on, the computer listens on TCP port 47820 and answers discovery on UDP port 47821, only for devices on private (home) network addresses. Only phones paired with a one-time code can control the displays. The pairing secret is kept encrypted for your Windows account (and with the Android Keystore on the phone) and is not sent again after pairing. The phone receives the display names, brightness, profiles, picture modes, inputs and the Windows volume; it is not sent anything else, and the Android app sends nothing outside your network except the update check to GitHub (the usage statistics of the hand-detection library are turned off). Removing a phone in Settings disconnects it immediately.

Startup shortcuts are created only when you enable **Start with Windows**. To remove SwitchMonitor 2, delete its folder and, if you also want to remove its settings, `%LOCALAPPDATA%\SwitchMonitor-v2`. On Android, uninstall the app.
