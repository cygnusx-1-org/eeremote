# Android TV Remote, version 2

What a phone and the TV's remote service (`com.google.android.tv.remote.service`) say to each other. Google publishes no description of it. This one comes from watching Google's own phone remote (Google TV 4.39), and was checked against a Shield (Android 11, remote service 7.00).

Everything is protobuf. Each message has its length before it, as a varint. Below, `{1: x}` is a message with `x` in field 1.

## Finding a TV
mDNS, service `_androidtvremote2._tcp.local`. The SRV record has the remote's port (6466). Pairing is on the next one (6467).

## Certificates
Both connections are TLS where both sides show a certificate signed by itself, with an RSA key. The phone makes its own once and keeps it. Names have `CN=atvremote/…`, or a `DNQ`.

After pairing, each side only accepts the other's known certificate. A TV that doesn't know the phone ends the connection with the alert *certificate unknown*. With TLS 1.3 that comes after the phone's side of the handshake is done, so on its first read. The certificate belongs to the TV's name, not to its address, which changes.

## Pairing
Every message is `{1: 2, 2: status, …}`. The status is 200, or 402 for a wrong code.

| Phone | TV |
|---|---|
| `10: {1: package, 2: phone's name}` | `11: {1: TV's name}` |
| `20: {1: {1: 3, 2: 6}, 3: 1}`: can enter 6 hexadecimal characters | `20: {2: {1: 3, 2: 6}, …}`: can show them |
| `30: {1: {1: 3, 2: 6}, 2: 1}` | `31: {}`, and the code is on the screen |
| `40: {1: secret}` | `41: {1: secret}` |

The secret is SHA-256 of: the phone key's modulus and exponent, the TV key's modulus and exponent (all without leading zeros), and the code's last two bytes. The code's first byte is the secret's first byte, so the phone sees most typing mistakes itself.

## Remote
The TV starts. Both tell their features, and use those that both have:

| Bit | Feature | Shield |
|---|---|---|
| 2 | keys | yes |
| 4 | text | yes |
| 8 | voice | yes |
| 16 | push to talk | yes |
| 32 | power | yes |
| 64 | volume | yes |
| 256 | game controller | no |
| 512 | opening links | yes |
| 2048 | sound of the TV's own remote | no |

| Field | From the phone | From the TV |
|---|---|---|
| 1 | `{1: features, 2: device}`, the answer to the TV's | `{1: features, 2: device}` |
| 2 | `{1: features}`, the answer to the TV's. The keys work from here on. | `{}` |
| 8, 9 | `9: {1: number}` | `8: {1: number}` every 5 seconds |
| 10 | key `{1: key code, 2: action}`. 1 is down, 2 is up, 3 is both. | |
| 20 | `{1: 67}`: deletes a character where the TV told no field | the focused field `{1: field, 2: text}` |
| 21 | edits `{1: field's number, 2: text's number, 3: edit}` | its keyboard opened or closed `{1: 1 or 0}` |
| 22 | | the text changed `{2: text}` |
| 30, 31, 32 | recording starts `{1: session, 10: 16000, 11: 16, 12: 2}`, samples, ends `{1: session}` | `30`: wants the microphone `{1: session}`, `31`: doesn't anymore |
| 40 | | the screen `{1: on}` |
| 50 | | volume `{4: 1, …}` if it only steps, `{4: 2, 6: most, 7: now, 8: muted}` otherwise |
| 70 | the remote's sound `{1: 1}`, and 2 to stop | |

**Held keys** are one "down" and one "up". The TV makes the repeats and the long press.

**Text.** A field is `{1: number, 2: inputType, 3: imeOptions, 10: hint, 11: label, 12: app}`, the numbers as in Android's `EditorInfo`. A text is `{1: number, 2: text, 3: selection start, 4: selection end}`. An edit is `{2: {1: from, 2: to, 3: text}}`, or `{5: {1: action}}` for the field's Search or Done. The phone replaces the whole text each time, and the TV tells the new text back, with a higher number. Some TVs drop an edit with an older number than their text has, which another project measured on a Sony BRAVIA (*not checked*): of a word typed fast only the first letters arrive. So the phone sends the text once more when the TV's stays another one. An app that uses its own keyboard on the screen has type 0 and no numbers. There, `{3: {2: {3: text}}}` types and `20` deletes.

**Voice** starts with the search key (84). The TV then asks for the microphone, and gets 16-bit samples, 16 kHz, one channel.
