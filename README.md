# EE Remote

An Android phone app that is a remote for Android TV and Google TV. It speaks to the remote service every such TV has built in, so nothing is installed on the TV, and it needs no Google account.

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
- Pairs once per TV, with the six characters it shows
- Arrow keys or a swipe pad, Back, Home, Power, volume and mute
- The phone's volume keys are the TV's while it's connected
- Opens the keyboard when a text field gets the focus on the TV
- Voice search with the phone's microphone
- Plays the sound of the TV's own remote, where the TV can
- Portrait and landscape, light and dark

## Compatibility
Android 7.0 or above on the phone. The TV needs Google's Android TV Remote Service, which TVs and boxes with Android TV or Google TV have. Fire TV doesn't come with it.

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

- `protocol`: pairing, connection, messages and search, in plain Kotlin without Android. [docs/PROTOCOL.md](docs/PROTOCOL.md) describes what goes over the network.
- `remote`: `RemoteController` keeps the connection and holds the state of the screen.
- `ui`: the screens.

### Trying it without a TV
[FakeTv](tools/faketv/org/cygnusx1/eeremote/faketv/FakeTv.java) is a TV's remote service on the computer. The unit tests run the whole remote against it. On its own it prints the pairing code and what it gets, and takes commands that open text fields, end the connection and so on:

```sh
java tools/faketv/org/cygnusx1/eeremote/faketv/FakeTv.java
```

An emulator doesn't see the network's TVs. [MdnsAnnounce](tools/faketv/org/cygnusx1/eeremote/faketv/MdnsAnnounce.java) makes the FakeTv show up in it.
