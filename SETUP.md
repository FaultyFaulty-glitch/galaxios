# Setting up Galaxios

The watch app alone brings notifications, calls and music. The iPhone app is optional and adds health data, workouts with maps, weather, calendar and widgets.

## What you get

| Works over Bluetooth | Does not work |
|---|---|
| Notifications from every iPhone app | Replying to messages (iOS only allows that on Apple Watch) |
| Calls: answer and talk on the watch | Starting a call from the watch |
| Music: track, play/pause, skip, volume | ECG, blood pressure, sleep stages and blood oxygen: Samsung keeps those to its own app |
| Camera remote, iPhone battery level and charging | Galaxy Wearable features, such as changing watch settings from the phone |
| Reconnecting by itself | |
| Steps, distance, floors, heart rate and sleep times, with the iPhone app | |
| Watch battery, steps and training widgets, with the iPhone app | |
| Workouts with GPS, maps, graphs, splits and records | Uploading to Strava by itself: export a workout as GPX and upload that |
| Weather, calendar and reminders on the watch, with the iPhone app | |
| Find the iPhone from the watch, and the watch from the iPhone | |
| Do Not Disturb on the watch following an iPhone Focus | The other way round: iOS lets no app change a Focus |
| Live view of the iPhone's camera | Opening the camera while the iPhone is locked: you tap a notification first |

Apps on the watch use the watch's own Wi-Fi or LTE for internet, not the iPhone's connection.

## 1. Set up the watch with your Android phone

Skip this if the watch already shows a watch face.

1. Set up the watch in Galaxy Wearable.
2. On the watch, connect to your Wi-Fi and sign in to your Google account.

Then **turn off Bluetooth on the Android phone**, and keep it off while you pair the iPhone. The watch can't be seen by the iPhone while it is connected to another phone. Don't press Reset or Disconnect in Galaxy Wearable: that can erase the watch.

## 2. Install the app on the watch

Download this project (**Code > Download ZIP** on GitHub) and unpack it. Put `Galaxios.apk` from the [releases page](https://github.com/sherifrahim/galaxios/releases/latest) in the same folder, or build it with `build.ps1`. The computer also needs `adb`, from Google's [platform-tools](https://developer.android.com/tools/releases/platform-tools) or Android Studio.

Open PowerShell in this folder and run:

```powershell
powershell -ExecutionPolicy Bypass -File .\install-watch.ps1
```

To update from version 1.1, run it again: in that version, opening Settings on the watch closes the app, so it can't update itself. From 1.2 on, updates are on the watch under **Settings > Software Update**.

It says what to tap on the watch, installs `Galaxios.apk`, allows Bluetooth, notifications and calls, and exempts the app from battery saving.

Then check Samsung's own list on the watch: **Settings > Battery > More battery settings > Sleeping apps**. Galaxios must not be in it.

## 3. Pair the iPhone

1. On the watch, in Galaxios: **Get Started**, then **Connect**, then **Start Pairing**. Wait for "Ready to Pair".
2. On the iPhone: **Settings > Bluetooth**, tap **Galaxios**, then **Pair**. Allow notifications if it asks.
3. Tap the **ⓘ** next to Galaxios and turn on **Share System Notifications**. For replies, contacts and recent calls on the watch, turn on **Sync Contacts** and **Show Notifications** there too, if your iPhone lists them.
4. For calls, tap the watch in that Bluetooth list once more. After pairing the iPhone may list it as **Galaxy Watch** instead of Galaxios. The iPhone drops calls from the watch now and then (out of range, a restart) and only reconnects them when you tap it there again. The watch tells you when that happens. Until then, calls still ring on the watch, but answering takes the call on the iPhone.

Test it with the iPhone locked: send yourself a message, then have someone call you.

## 4. Record health data

For this fork's watch timer, automatic sleep estimates and Apple Health setup, use the [sleep guide](SLEEP.md).

On the watch, in Galaxios: **Health**, then turn on **Record health**. It records from then on; it can't read what Samsung Health stored earlier. The data stays on the watch for up to 30 days, until the iPhone app collects it.

For workouts, open the **Workout** app on the watch, pick one and press start. Outdoor ones wait for GPS first. They work without the iPhone nearby and move over when it's back.

## 5. The iPhone app (optional)

It shows the watch's battery, status and health data, and your workouts with maps and graphs. It saves steps, distance, floors, heart rate, sleep and workouts to Apple Health, and has widgets for the Home Screen and Lock Screen.

### Install it the first time

You need a Windows PC for this, once.

1. Install [Impactor](https://github.com/claration/impactor/releases) (`Impactor-windows-x86_64-setup.exe`), a free and open-source app. It also needs iTunes, for Apple's drivers.
2. Connect the iPhone with a cable, unlock it and tap **Trust**.
3. In Impactor, sign in with your Apple ID and open `Galaxios.ipa`. **Tick Auto Refresh**, leave the other options as they are, and install it. If it says an **Application Group** is not available, click **OK**, go back and install again: the second try works.
4. On the iPhone, turn on **Settings > Privacy & Security > Developer Mode** and restart when asked. Then allow your Apple ID under **Settings > General > VPN & Device Management**.

With a free Apple ID, Apple lets an app run for 7 days. Auto Refresh renews it when the iPhone is connected to the PC and Impactor is running. Your data stays either way. You can have 3 such apps at a time.

### Update it without the PC

[SideStore](https://sidestore.io) installs and renews apps on the iPhone itself. It counts as one of the 3 apps. You need the PC once, to put SideStore on the iPhone. Tried on 11 December 2026 with SideStore 0.7.0-alpha and iOS 27.2: it renewed itself and installed and renewed Galaxios, and the data stayed. Updated to Galaxios 1.6.0 with Clash Mi on 17 December. It's still an alpha, so parts of this may change.

**1. Let the iPhone reach itself.** SideStore used LocalDevVPN for this, which Apple removed from the App Store in December 2026. If you had it before, you can download it again from your purchases. Otherwise the app **Clash Mi** does the same with a small profile. You don't need a server.

1. Install [Clash Mi](https://apps.apple.com/app/id6744321968) from the App Store. Next to **My Profiles**, tap **+ > Add Profile Link**, paste this and tap the check mark. It only sends the address 10.7.0.1 back to your iPhone; everything else goes on as before:
   ```
   https://raw.githubusercontent.com/barismd/BariStore/107304df84ff4c1077a414b704ca91b1479a9bc1/docs/loopback.yaml
   ```
2. Leave the mode on **Rule**, turn on the switch at the top and allow the VPN. It has to run whenever SideStore installs or renews something, and the iPhone has to be on Wi-Fi.

Used the app **Clash** with a module before? It stopped sending 10.7.0.1 back in December 2026, so SideStore says it can't reach the device even while Clash runs. Turn it off and use Clash Mi.

**2. Install SideStore.** Download its `.ipa` from [sidestore.io](https://sidestore.io) and install it with Impactor, like Galaxios above. Then, in Impactor's **Utilities**, turn on **Use Remote Pairing (17.4+)** and choose **Install Pairing** for SideStore. Allow SideStore under **VPN & Device Management** on the iPhone and open it.

**3. Connect it.** In SideStore, under **Settings > Connection Config**, turn **Use Local VPN** off, enter the Device IP `10.7.0.1` and the RemotePair Port `49152`, and tap **Confirm**. Close SideStore in the app switcher and open it again. **Settings > Health Check** should now be green. If the iPhone isn't reachable, restart it and connect Clash Mi again.

**4. Sign in** with the **same Apple ID** as in Impactor, so that it updates the Galaxios you have.

- **If you get error 503**, Apple is refusing the name SideStore gives itself ([known problem](https://github.com/SideStore/SideStore/issues/1745)). Under **Settings > User Customizations**, turn **On-Device Anisette** off. Under **Anisette Client Configuration**, enter the two lines below and tap **Save Overrides**. Then tap **Reset adi.pb**, keep the header customizations, choose **jkcoxson** under **Settings > Anisette Servers**, restart SideStore and sign in again. That server belongs to the developer of LocalDevVPN, not to Apple. Apple then lists a MacBook Pro among your devices: leave it there.
  ```
  <MacBookPro13,3> <Mac OS X;26.6;25F84> <com.apple.AuthKit/1 (com.apple.akd/1.0)>
  ```
  ```
  akd/1.0 CFNetwork/811.5.4 Darwin/16.7.0
  ```
- **It asks to revoke the old certificate.** With a free Apple ID it has to. Apps you installed with Impactor or AltServer may stop opening until you install them again, and this can't be undone.
- **Then tap Revoke and Resign Now.** SideStore closes. Open it again and sign in once more: it signs you out the first time after this.

**5. Add Galaxios.** Under **Sources**, add `https://raw.githubusercontent.com/sherifrahim/galaxios/main/apps.json` and install Galaxios from there. If it asks about extensions, choose **Keep App Extensions (Register App ID for Each Extension)**: that's the widget.

**6. Let it renew by itself.** SideStore has a **Background Refresh** switch, but we haven't seen it do anything. A daily shortcut does work. In the iPhone's **Shortcuts** app (these are the steps on iOS 27), tap **+**, then **Edit**, and add these actions in this order:

1. **Set VPN**, set to **Connect** and **Clash Mi**
2. **Wait**, set to 10 seconds
3. **Refresh All Apps**, the one from SideStore. Tap the arrow next to it and turn **Show When Run** off.

Tap play once to try it. Then add **Automation > Time of Day** to the same shortcut, with a time when the iPhone is at home on Wi-Fi and **Repeat** on **Every Day**. Leave **Automation** on. On older iOS versions, make the shortcut first and then run it from the **Automation** tab, with **Run Immediately**. You can see every run under **Settings > View Refresh Attempts** in SideStore.

**From then on**, SideStore shows new versions under **My Apps**, where you tap **Update**. Both apps start again at 7 days with every daily run, so a missed night doesn't matter. Don't use Impactor for these apps any more: it would sign them with another certificate. To turn its **Auto Refresh** off, click its icon next to the Windows clock, then **Auto-Refresh Apps > the app > Forget App**, for both apps.


If **Apple Health** can't be turned on afterwards, Apple hasn't allowed it for your copy yet. Installing Galaxios with Impactor first, as above, takes care of that.

### Set it up

1. Open Galaxios, allow Bluetooth, and turn on **Apple Health** at the bottom.
2. Add the widget: hold the Home Screen, tap **Edit > Add Widget** and search for Galaxios.
3. In the **Watch** tab, turn on what you want on the watch: **Weather** and **Calendar and Reminders**. Allow notifications there too, for Find iPhone and the battery and goal alerts. Your daily step goal is there as well, and shows on the watch. Weather sends your location, rounded to about a kilometre, to Open-Meteo.com.
4. To silence the watch with the iPhone: **Settings > Focus**, pick a Focus, **Add Filter > Galaxios**. To find the watch, say "Find my watch with Galaxios" to Siri, or add the control in Control Centre (iOS 18 and newer).

Don't swipe the app away in the app switcher: iOS then stops it from updating in the background until you open it again.

Your iPhone counts steps too. Apple Health doesn't add the two together: to prefer the watch, put Galaxios first in **Health > Steps > Data Sources & Access > Edit**.

## Using the watch with your Android phone too

On the watch, in Galaxios, tap **Switch to Android**. The iPhone stays connected but goes quiet: no notifications, Galaxios call screens or music from it. **Switch to iPhone** brings them back at once, without pairing. The Galaxios tile has the same button.

The Android phone connects through Galaxy Wearable as usual. The switch doesn't turn that connection on or off.

## On the watch

- **Tiles:** swipe left from the watch face and add Activity, Today, Now Playing, Rest Timer or iPhone.
- **Watch face:** steps, heart rate, the iPhone's battery, the weather and the next event can be shown on faces with room for them.
- **The iPhone's battery:** at the top of Galaxios, on the iPhone tile and on the watch face, with a bolt while it charges. The watch asks the iPhone app whether it is charging when you open Galaxios or the tile. Without the iPhone app it can only tell from the level going up, so the bolt comes a few minutes late.
- **Quiet an app:** Galaxios > **Settings > Notifications > Apps**. An app is listed once it has sent something.
- **Reply:** open a message from the Messages app and tap **Reply**. The watch needs the sender in the contacts it copied from the iPhone; open **Phone** in Galaxios to bring them up to date.
- **Phone:** your recent calls and contacts. Tap one to call it through the iPhone, with the sound on the watch. Contacts are copied again at most once a day, or when you tap **Update from iPhone**.
- **Share:** sends what you copied on the watch, a screenshot or a recording to the iPhone. From the iPhone, use **Share with Watch** in the Galaxios app, or the **Send Text to Watch** and **Send File to Watch** actions in Shortcuts (with **Get Clipboard** before it, the first one sends the iPhone's clipboard). Photos arrive in the watch's Gallery, other files in its Downloads, and text on its clipboard.
- **Apps and watch faces:** on the iPhone, tap **File** under **Share with Watch** and pick a Wear OS app or watch face (an `.apk` file, up to 16 MB). The watch shows **Install?**; tap it, and allow Galaxios to install apps the first time.
- **Voice:** tap **Remind Me** and say what and when, like "call Omar tomorrow at 5". It goes to Reminders on the iPhone (turn on **Calendar and Reminders** in the iPhone app first). **Record** makes a voice memo, which goes to Files on the iPhone.
- **Favourites tile:** long-press the watch face, add tiles, and pick **Favourites**. It shows the people you call most, once **Phone** has brought your recent calls over.
- **Morning summary:** the first time you look at the watch after 4 AM, a card with the weather, your first event, your sleep, the iPhone's charge and, if it's on, the day's verse. Turn it off under **Settings > Alerts**.
- **Islamic (opt-in):** in Galaxios on the iPhone, **Watch > Islamic** turns on the verse of the day and prayer times. Then long-press the Home Screen or the Lock Screen, tap **Edit > Add Widget**, find Galaxios and add **Verse of the Day** or **Prayer Times**. Long-press a verse widget and tap **Edit Widget** for its style, script and colours.
- **Shortcuts:** in Galaxios on the iPhone, **Watch > Shortcuts on Watch**, type the names of the shortcuts you want, exactly as they are in the Shortcuts app. They show under **Shortcuts** on the watch. One runs straight away while Galaxios is open on the iPhone; otherwise the iPhone shows a notification, and tapping it runs the shortcut. That's the most iOS allows an app.
- **Camera:** tap **PHOTO** at the top to switch to **VIDEO**. Videos are saved to Photos on the iPhone, with sound if you allow the microphone.

## Battery

Contacts, replies and sharing only use Bluetooth while you use them. The watch and the iPhone talk about 8 times a second when there is nothing to send, instead of the usual 33, and more often only for the camera picture. The watch's processor sleeps between messages, and during a workout too: the sensors collect by themselves and hand over what they have when you look, at every kilometre, or when their memory is full. The iPhone app is only woken when the watch has something new, at most every two minutes for health data.

## If something goes wrong

- **The iPhone doesn't list Galaxios:** check that the Android phone's Bluetooth is off and the watch says "Ready to Pair". Turn the iPhone's Bluetooth off and on. If it still isn't there, install the free **nRF Connect** app on the iPhone, scan, and connect to Galaxios once from there.
- **Connected, but no notifications:** turn on Share System Notifications (step 3.3).
- **Pairing fails or loops:** forget Galaxios on the iPhone and the iPhone on the watch, then pair again.
- **"Calls ring on the iPhone only" on the watch:** on the iPhone, open **Settings > Bluetooth** and tap **Galaxy Watch** (step 3.4).
- **Stops after a while:** check Sleeping apps again (step 2).
- **A crossed-out phone on the watch face:** that is the Android phone the watch was set up with, not the iPhone. In the watch's **Settings**, under **Advanced > Status indicators**, choose the option that slides them in and out: they then show for a moment only. This goes for the charging and Do Not Disturb icons too.
- **Anything else:** with the watch still connected to this PC, save a log and read it before sharing it, because it can contain notification text:

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" logcat -d -s MainActivity WatchBridgeService BleAdvertiser ConnStateMachine BleConnectionManager WatchCalls AndroidRuntime > log.txt
```

## Updating the watch app

On the watch: **Galaxios > Settings > Updates**. It downloads the newest release over Wi-Fi and asks you to confirm. Or put the new `Galaxios.apk` in the folder and run `install-watch.ps1` again. The pairing is kept both ways.

An app you built yourself is signed with your own key, so a release can't be installed over it. Build again to update.
