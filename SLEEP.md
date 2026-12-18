# Sleep on a Galaxy Watch

Galaxios records sleep on the Wear OS watch, including while the iPhone is out of range. The paired iPhone receives completed sessions over Bluetooth. You can see them in Galaxios and choose whether to save them to Apple Health.

## Try this build

1. Install the watch APK on your paired Wear OS device. With ADB already connected to the watch, use `adb install -r Galaxios-Sleep.apk`. Look for **Galaxios (debug)**, package `com.watchbridge.debug`. It has its own settings and database. Stop the original Galaxios watch service before pairing the fork so only one bridge is active. The upstream installer targets the release package.
2. Open the watch app, complete pairing and tap **Sleep** on the home screen. Turn on **Record Health** and allow the requested activity and sensor permissions. Keep the bridge running. The separate Samsung sensor add-on isn't required for sleep.
3. Sign the iPhone IPA with a provisioning profile that allows HealthKit and install it. The app uses the original iPhone bundle identifier, so the signing setup may replace a previous installation. Allow Bluetooth. On **Summary**, turn on **Apple Health** and grant write access to **Sleep**. Without HealthKit access, received sessions remain visible under **Summary → Sleep** in Galaxios.
4. If both automatic sources are available, **Use Motion** selects the local detector. Turning it off selects Wear OS sleep events. Turn off **Auto Sleep** to use just the manual timer.

## What gets recorded

| Method | Start | Finish |
| --- | --- | --- |
| Motion estimate | Wear the unplugged watch between 8 pm and 10 am local time. After 30 mostly still minutes, the estimate starts at the beginning of that period. | Three consecutive active minutes end the estimate at the start of that movement. Removal, charging, a long sensor gap or noon ends it at the last available reading. |
| Wear OS | The watch reports an asleep event, if supported. | The watch reports leaving sleep. Intervals shorter than ten minutes are ignored. |
| Manual | Tap **Start Sleep** at bedtime or before a nap. | Tap **Stop & Save** when you wake up, or **Discard** and confirm. The minimum is one minute. |

The watch uses its wrist sensor to check that it is being worn. On models without that sensor, motion estimates need a passive heart-rate reading from the last ten minutes. Allow background heart-rate access for sleep stage estimates. The watch keeps no raw accelerometer history. Quiet time awake can count as sleep, and movement or missing readings can shorten a session.

## Experimental REM and deep sleep

On the iPhone, open **Summary → Sleep**. To export estimated stages, turn on **Send estimated stages to Apple Health** before the next sync. Also enable **Apple Health** on Summary and allow Sleep writes. The stage switch starts off. It affects records that have yet to be exported, including any pending history. It does not change previously exported nights.

Galaxios uses a simple, unvalidated rule on the iPhone. It looks for sustained patterns in the watch's minute-level heart rate, excluding minutes with recorded steps. It labels relatively low, steady readings as possible deep sleep and moderately elevated, fluctuating readings as possible REM. A pattern must persist through two or more complete five-minute windows. The session needs at least 90 minutes and usable data for at least two thirds of its minutes. Missing or inconclusive periods remain unclassified. These readings cannot reliably identify sleep stages. They are experimental guesses, unsuitable for medical decisions.

With the switch on, the iPhone sends consecutive REM, deep and unspecified intervals without adding a duplicate whole-night sample. Health may show the guesses like measured stages. A late Bluetooth batch can change the in-app estimate after export. Turning the switch off leaves previous Health entries intact.

Only one session can be active. The manual timer keeps running if you close the watch screen. Turning off **Record Health** drops an unfinished session. Finish before 18 hours because each Bluetooth record can carry at most 65,535 seconds.

## Check the first sync

- During a real nap, start and stop a manual session with the iPhone out of range. **Last sleep** on the watch should show the times and **Waiting for iPhone**.
- Reconnect and open Galaxios on the iPhone. Check **Summary → Sleep → Recent sessions** for a single manual entry with the expected times. **Sent to iPhone** means the iPhone saved its copy.
- In Apple Health, open **Sleep → Show All Data** and check the Galaxios entry. Short naps use **Asleep** with unspecified stage. Manual sessions are marked as user-entered. Refreshing or reconnecting should leave one copy.
- If Sleep access was off, grant write access to Galaxios in Health and reopen Galaxios. It retries retained sleep records independently of steps and heart rate. The archive covers about 30 days.
- To test automatic recording, leave **Auto Sleep** on overnight without starting a timer. Compare the next morning's entry with your actual bedtime and wake time. Check that a night on the charger produces no motion estimate.

## Build and tests

Run `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` with JDK 17 and Android SDK 34. The iPhone workflow uses XcodeGen and runs the Galaxios tests in an iOS simulator before building the device IPA. The workflow package needs signing for your device.

Both test suites share a Bluetooth fixture. Sleep continues to use type 5 and the original frame size. The value field identifies Wear OS (1), manual (2) or motion (3). The iPhone uses the watch database ID and record ID as the HealthKit sync identifier.
