# Contributing

Thanks for your interest. This is a small research-driven project, so the bar is simple: keep it honest, keep it private, keep it buildable.

## Ground rules

- **Never commit personal data.** No recordings, logs, screenshots with real notifications, contact lists, phone numbers, device addresses, UDIDs or LAN IPs. `recordings/` is git-ignored for a reason.
- **Never commit Samsung or other third-party binaries.** The Samsung Health Sensor SDK (`*.aar`) may not be redistributed; each developer downloads it from Samsung. Same for APKs and papers (PDFs).
- **No invented numbers.** If a metric has no real source, the app shows it as missing. New metrics need a cited method (add it to `docs/RESEARCH.md`) and must say how reliable they are.
- **Mark what you tested.** In your PR, say which watch model / Wear OS version and which iPhone / iOS version you tried it on, and what you did not test. The README status table only moves an item to "Verified" after a real device test.

## Useful contributions

- Test reports from other Galaxy Watch models (Watch4, 5, 7, Ultra) and other iPhones: what works, what does not.
- The roadmap items in the README (Wi-Fi fast lane for real files, live heart rate / Gym Mode, smart alarm, sleep staging research).
- Battery measurements of the recorder and the link service.
- Better artifact handling for wrist beat-to-beat intervals.

## Development setup

See **Build & install** in the [README](README.md). In short:

- Watch app: `link/`, Kotlin, Gradle wrapper, JDK 21, Android SDK 35, plus the Samsung Health Sensor SDK `.aar` you download yourself.
- iPhone app: `ios/`, SwiftUI, generated with XcodeGen from `ios/project.yml`. Use your own Team ID and bundle identifiers, and do not commit them.
- Algorithms can be run on a Mac without a device: see `ios/analysis-test/` and `algo/`.

## Pull requests

- One topic per PR, with a short description of the why.
- Keep the style of the surrounding code (small files, comments that explain the reason, plain words in UI text).
- By contributing you agree that your contribution is licensed under the MIT License of this repository.
