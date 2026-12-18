<p align="center"><img src="docs/icon.png" width="120" alt=""></p>
<h1 align="center">Galaxios</h1>

> **Sleep tracking fork** · [Set up automatic or manual sleep recording](SLEEP.md) on the watch, then sync completed sessions to Galaxios on iPhone and Apple Health. The upstream release downloads below do not include this fork's changes.

<p align="center"><b>Galaxy Watch, meet iPhone.</b><br>Use a Samsung Galaxy Watch 4 or newer with an iPhone. Free and open source.</p>
<p align="center"><img src="docs/hero.png" width="100%" alt="Galaxios on a Galaxy Watch and an iPhone: the connected iPhone, a run in progress, the daily summary and a route"></p>

Samsung's newer watches officially don't work with an iPhone. Galaxios is two apps that make them: one on the watch, which is enough for notifications, calls and music, and an optional one on the iPhone for everything else.

> **Not an official product.** Galaxios has nothing to do with Samsung or Apple. It isn't in any store: you install both apps yourself, from a computer. It has been used on a Galaxy Watch7, and a user reports a Galaxy Watch6 Classic on Wear OS 6 works too. Other watches with Wear OS 4 or newer should work; if you try one, open an issue and say how it went.

## What works

**With just the watch app**

- Notifications from every iPhone app, with the app's icon. Clear one on either side and it's gone on both.
- Calls: see who's calling, answer, and talk on the watch. Call back from your recent calls or contacts.
- A Favourites tile with the people you call most, one tap to call.
- Reply to iMessages and texts, with a quick reply, your voice or the keyboard. The iPhone sends them as if from a car.
- Music: what's playing, play and pause, skip, volume.
- A shutter button for the iPhone's camera, and a rest timer.
- Choose which iPhone apps may reach your wrist.
- It reconnects by itself, and switches between an iPhone and an Android phone with one tap.
- No "no phone" icon on the watch face while the iPhone is connected.
- The watch tells you when its clock or time zone doesn't match the iPhone's.

**With the iPhone app too**

- Steps, distance, floors, heart rate and sleep times, saved to Apple Health, with a daily step goal and trends.
- Workouts with GPS: maps, pace and heart rate graphs, splits, zones, records, and GPX export. In kilometres or miles.
- Weather, calendar and reminders on the watch.
- The iPhone's battery on the watch, and whether it is charging: in the app, on a tile and on the watch face.
- Find the iPhone from the watch, and the watch from the iPhone, also with Siri.
- See through the iPhone's camera on the watch, and take photos and videos with it.
- The watch goes quiet with your iPhone's Focus.
- Widgets for the watch's battery, your steps and your training, and a notification when the watch is low or full.
- Shortcuts for the watch's battery and today's steps, and an export of everything as GPX and CSV.
- Copy text on one and paste it on the other, and send photos and files both ways.
- Install Wear OS apps and watch faces by sending them from the iPhone.
- Say a reminder on the watch, with its day and time, and it lands in the iPhone's Reminders. Voice memos go to Files on the iPhone.
- Run your iPhone shortcuts from the watch. iOS lets an app start a shortcut only while it's on screen, so with Galaxios in the background the iPhone shows a notification, and one tap runs it.
- An opt-in Islamic section (off unless you turn it on): a verse from the Quran each day on the watch, and iPhone widgets for the verse (calligraphy, Arabic and English, or English, in four colour sets) and for prayer times, on the Home Screen and the Lock Screen. Prayer times are worked out on the iPhone with [Adhan](https://github.com/batoulapps/adhan-swift).
- A morning card with the weather, your first event, your sleep, the iPhone's charge and, if it's on, the verse.
- The watch's settings are kept on the iPhone, and come back after a reset.
- Your contacts and calendar in the watch's own Contacts and Calendar apps.
- The watch's display and sound settings, its alarms (also with Siri) and its apps (open, uninstall, see what takes space) from the iPhone.
- Send songs from Files on the iPhone to the watch, over Wi-Fi.
- Where you left the watch: the iPhone remembers where it last lost the watch, and warns you if you walk away without it.

**With Galaxios Health too**

Samsung's sensors on the watch: heart rate, blood oxygen, skin temperature, HRV and stress, body composition, ECG (a PDF on the iPhone), guided breathing (Mindful Minutes), overnight HRV and wrist temperature, and sweat loss on runs. Start a measurement on the watch or from the iPhone; readings go to Apple Health, with history, a widget and Siri. It's a separate watch app that you build yourself, because Samsung lets only its partners distribute apps that use these sensors: see [health/README.md](health/README.md).

## What doesn't

- **Blood pressure and sleep stages.** Samsung keeps those to its own app. ECG, blood oxygen and the other sensors need Galaxios Health, above.
- **Changing the iPhone's Focus from the watch.** iOS lets no app do that.
- **Galaxy Wearable features**, such as its watch face store. Watch faces you download as files can be sent from the iPhone.
- **Internet through the iPhone.** Apps on the watch use its own Wi-Fi or LTE.
- **Replying in group chats, or in apps other than Messages.** The iPhone only lets a car or watch answer in Messages, one person at a time.

## Install

**[SETUP.md](SETUP.md)** takes you through it. You need:

- a Galaxy Watch that has been set up once with any Android phone,
- a computer, for the first install,
- for the iPhone app, iOS 17 or newer and an Apple ID. A free one works, but Apple then lets the app run for 7 days at a time; SideStore renews it on the iPhone.

Both apps are on the [releases page](https://github.com/sherifrahim/galaxios/releases/latest).

## How it works

iOS offers notifications (ANCS) and media controls (AMS) to any Bluetooth device it is paired with, which is all the watch app needs. Like a car, the watch can also read the iPhone's contacts and recent calls (PBAP) and send messages through it (MAP), once you allow that under the watch in Settings > Bluetooth on the iPhone. It only connects for those when you open Phone or send a reply, so they cost no battery the rest of the time. The iPhone app finds the same connection and talks with the watch over it, in the background.

## Your data

Galaxios has no account, server, ads or tracking. The watch and the iPhone talk directly to each other: contacts, calls, messages and shared files only travel between them, over Bluetooth. These are the only things that go online:

- The watch gets the icon and name of an app it doesn't know yet from the App Store, and looks for updates here on GitHub.
- If you turn on the verse, the iPhone gets it from [AlQuran Cloud](https://alquran.cloud), once a day. Nothing about you is sent: only which verse. Prayer times are worked out on the iPhone from your approximate location, which never leaves it.
- The iPhone gets the day's verse from [AlQuran Cloud](https://alquran.cloud), once a day. Nothing about you is sent: only which verse.

## Build it yourself

- **Watch:** open the folder in Android Studio, or run `build.ps1` on Windows. Kotlin and Compose for Wear OS, in `app`.
- **iPhone:** `cd ios && xcodegen generate` and open the project in Xcode. SwiftUI, in `ios`. Without a Mac, `.github/workflows/ios.yml` builds and tests it on GitHub.

The code inside is still called `watchbridge`, and so are the app IDs: changing them would make everyone pair and install again.

## Thanks

Galaxios grew out of WatchBridge by [Raj Tiwari](https://github.com/rajtiwariee/watchbridge), who made the first connection to iOS's notifications, and the versions by [WasThatRudy](https://github.com/WasThatRudy/watchbridge), [Irwanripansyahh](https://github.com/Irwanripansyahh/watchbridge) and [Faizanabid1](https://github.com/Faizanabid1/OpenGalaxyWatch), who added calls, music, the camera remote, tiles and much more. Replies, contacts and recent calls, and sharing between the watch and the iPhone came after seeing them in [Loxis](https://github.com/geclon/Loxis) by geclon; Galaxios has its own code for them, written from the Bluetooth specifications. Much of the code was written with Claude. The daily verse comes from [AlQuran Cloud](https://alquran.cloud), in the Uthmani script and the Saheeh International translation, and prayer times from [Adhan](https://github.com/batoulapps/adhan-swift) by Batoul Apps (MIT).

[MIT License](LICENSE). The watch app uses the [Inter](https://github.com/rsms/inter) typeface under the [SIL Open Font License](docs/licenses/Inter.txt). Galaxy Watch and Samsung are trademarks of Samsung Electronics. Apple, iPhone and Apple Watch are trademarks of Apple Inc. App icons belong to their owners and are only used to show which app a notification comes from; if yours shouldn't be here, open an issue.
