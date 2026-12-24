# EE Remote

An Android phone app that is a remote for Android TV, Google TV and Fire TV. It speaks to the remote service every such TV has built in, so nothing is installed on the TV, and it needs no Google or Amazon account.

<table>
  <tr>
    <td align="center"><img src="images/remote.png" width="100%" alt="The remote with the arrow keys"><br>Arrow keys</td>
    <td align="center"><img src="images/swipe-pad.png" width="100%" alt="The remote with the swipe pad"><br>Swipe pad</td>
    <td align="center"><img src="images/keyboard.png" width="100%" alt="Typing into a text field of the TV"><br>Keyboard</td>
    <td align="center"><img src="images/choose-tv.png" width="100%" alt="The list of TVs in the network"><br>Choosing a TV</td>
    <td align="center"><img src="images/pairing.png" width="100%" alt="Entering the code the TV shows"><br>Pairing</td>
  </tr>
  <tr>
    <td align="center" colspan="5"><img src="images/landscape.png" width="100%" alt="The remote in landscape"><br>Landscape</td>
  </tr>
</table>

### Features
- Finds the TVs in the network, and connects to the last one on opening
- Pairs once per TV, with the code it shows
- Arrow keys or a swipe pad, Back, Home, Power, volume and mute
- Play/Pause, rewind, forward, previous, next, Menu, Settings and Input in a sheet over the remote
- The phone's volume keys are the TV's while it's connected
- The keys in a notification too, which also work on the lock screen without unlocking the phone
- The TV's Power key as a tile for the phone's quick settings
- Opens the keyboard when a text field gets the focus on the TV
- Voice search with the phone's microphone, which is Alexa on a Fire TV
- Plays the sound of the TV's own remote, where the TV can
- Portrait and landscape, light and dark

## Donations
[<img src="./assets/badges/buymeacoffee_badge.png"
    alt="Buy me a coffee"
    height="80">](https://buymeacoffee.com/edgan)

## Compatibility
Android 7.0 or above on the phone, and one of these in the same network:
- a TV or box with Android TV or Google TV, which has Google's Android TV Remote Service
- a Fire TV with Fire OS, which has Amazon's own. Newer sticks with Vega OS, not being Android, are not supported. 

A Fire TV reports  less information than the others, and sleeps when nobody uses its remote service. So on a Fire TV:
- Power and Mute don't light up, and a field's text on the TV doesn't show up on the phone. Typing replaces it.
- Rewind, forward, previous, next, Settings and Input aren't available.
- The first key after a sleep also wakes it, which takes a second and switches on the TV set. Power only wakes it then: press it again to switch the TV set off.
- One in deep sleep, or without power, can't be woken by the phone.

## Test hardware
- [Nvidia Shield Pro 2017](https://www.nvidia.com/en-us/shield/shield-tv-pro/)
  * 3gb RAM, 16gb storage, WiFi 802.11ac, Gigabit Ethernet
  * Android 11
- [FireTV Stick 4K MAX Gen2](https://www.bestbuy.com/product/amazon-fire-tv-stick-2nd-gen-4k-max-streaming-device-wi-fi-6e-ambient-experience-16-gb-free-live-tv-black/J39HW6PCWK)
  * 2gb RAM, 16gb storage, WiFi 6E
  * Android 11
- [Onn 4k Pro](https://www.walmart.com/ip/4K-PRO-STREAMING/18382213962)
  * 3gb RAM, 32gb storage, WiFi 6, 10/100 Ethernet
  * Android 14

## Building
```sh
./gradlew assembleDebug
./gradlew assembleRelease
./gradlew testDebugUnitTest
```
`assembleRelease` puts the APKs in `app/build/outputs/release/`:
- `EERemote_<version>_arm64-v8a.apk` for nearly every phone
- `EERemote_<version>_armeabi-v7a.apk` for old 32-bit phones

Release builds are signed with the key in `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`), or with the debug key without that file.

## How it's made
Kotlin and Jetpack Compose (Material 3), without other libraries.

- `protocol`: pairing, connection, messages and search, in plain Kotlin without Android. [docs/PROTOCOL.md](docs/PROTOCOL.md) describes what goes over the network with an Android TV, and [docs/PROTOCOL-FIRETV.md](docs/PROTOCOL-FIRETV.md) with a Fire TV, which `protocol/firetv` is for.
- `remote`: `RemoteController` keeps the connection and holds the state of the screen.
- `ui`: the screens.
- `controls`: the notification with the keys, the service that keeps the TV connected for it while the phone's screen is on, and the quick settings tile.

### Trying it without a TV
[FakeTv](tools/faketv/org/cygnusx1/eeremote/faketv/FakeTv.java) is a TV's remote service on the computer. The unit tests run the whole remote against it, and against a [FakeFireTv](tools/faketv/org/cygnusx1/eeremote/faketv/FakeFireTv.java), which is only for them. On its own it prints the pairing code and what it gets, and takes commands that open text fields, end the connection and so on:

```sh
java tools/faketv/org/cygnusx1/eeremote/faketv/FakeTv.java
```

An emulator doesn't see the network's TVs. [MdnsAnnounce](tools/faketv/org/cygnusx1/eeremote/faketv/MdnsAnnounce.java) makes the FakeTv show up in it.
