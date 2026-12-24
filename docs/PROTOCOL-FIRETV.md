# Fire TV's remote service

What a phone and a Fire TV say to each other. Amazon publishes no description of it. This one was checked against a Fire TV Stick 4K Max of 2023 (AFTKRT, Fire OS 8.1.8.6). What is marked *not checked* comes from others who watched Amazon's app: [firehose-remote](https://github.com/AustrianCanvasSociety/firehose-remote/blob/main/docs/protocol.md), [hms-firetv](https://github.com/hms-homelab/hms-firetv) and [Edx0n](https://github.com/Edx0n/firetv-remote-control-adfree/blob/HEAD/docs/spec-app-oficial.md).

The phone asks and the TV answers, over HTTPS. The TV never says anything by itself.

| Port | |
|---|---|
| 8080 | the remote service, HTTPS. Closed when it rests |
| 8009 | DIAL, plain HTTP, which starts it |
| 9090 | the voice, a WebSocket with TLS |

## Finding a TV
mDNS, service `_amzn-wplay._tcp.local`. The name is in the TXT record, as `n=`. The SRV record's port is another service's. Amazon's speakers and tablets announce the same service. It's a Fire TV if `GET http://<host>:8009/apps/FireTVRemote` answers 200, which doesn't wake it.

## Certificate
The TV shows a certificate of its own, which leads to Amazon's *Turnstile Server* (in `FireTvProtocol`, valid until 2040). It keeps it, so it also tells one TV from another. No name in it is the TV's address. The phone shows none.

## Rest
The service ends when nobody has used it for a while, and port 8080 refuses connections then, whether the TV is on or not. `POST http://<host>:8009/apps/FireTVRemote` starts it again within a second. **It also wakes a sleeping TV**, which switches on the TV set over HDMI, even when the service was running. Nothing in the network tells a sleeping TV from one that is on.

In deep sleep 8009 is closed too (*not checked*). Some TVs can be woken with a magic packet then, and tell the address for it in the `WAKEUP` header of their SSDP answer. The stick tells none.

The TV ends a connection that was idle for 5 seconds.

## Requests
Each has these headers. The key is the same for everyone.

```
x-api-key: 0987654321
x-client-token: <token>, except while pairing
Content-Type: application/json; charset=utf-8
```

The answers are flat JSON objects: `{"description":"OK"}` where there's nothing to tell. The status is 400 for a wrong request, and 403 for a wrong token but also for an unknown path. So a 403 for `/v1/FireTV/status` is what tells that the TV has forgotten the phone.

## Pairing
1. `POST /v1/FireTV/pin/display` `{"friendlyName":"<phone>"}`: the TV shows four digits.
2. `POST /v1/FireTV/pin/verify` `{"pin":"1234"}`: the token is in `description`. It's empty for a wrong code, and `OK` when the token isn't there yet (*not checked*).

`{"pin":"-1"}` takes the code off the TV. After a wrong code the phone asks for a new one with the first request again.

## What it can do
`GET /v1/FireTV2`, or `/v1/FireTV` on older ones:

| Field | |
|---|---|
| `isVolumeControlsSupported`, `volumeCapabilityLevelOfSupport` | `false` and `MaybeSupported` on the stick, where the volume keys do go to the TV set over HDMI |
| `powerCapabilityLevelOfSupport` | the same for the power key |
| `ringableRemoteCount` | how many of its own remotes can make a sound, with `POST /v1/FireTV/ringRemotes` (*not checked*) |

## Keys
`POST /v1/FireTV?action=<key>`: `dpad_up`, `dpad_down`, `dpad_left`, `dpad_right`, `select`, `back`, `home`, `menu`, `volume_up`, `volume_down`, `mute`, `power`, `sleep`, `wakeup`, `backspace`. `POST /v1/media?action=play` is play and pause.

| Body | |
|---|---|
| none | one short press. The answer comes when it's over, after 100 ms |
| `{"keyActionType":"keyDown"}` | the key is down, and the TV repeats it until it's let go, however long that takes |
| `{"keyActionType":"keyUp"}` | the key is let go |

For `play` it's `{"keyAction":{"keyActionType":"keyDown"}}`.

A volume key's answer takes 220 ms, as long as one step. A tap sent as down and up is two steps therefore.

`power` switches the TV set on or off, and wakes a sleeping stick. `sleep` is for the stick alone. A key wakes it as long as the service runs.

## Text
`GET /v1/FireTV/keyboard` is `{"mode":"keyboard","state":"visible","text":"Search"}`. The state is `hidden` without a keyboard on the TV's screen, and `visible` or `text` with one. The `text` is the field's *hint*. What's in the field isn't told, nor its type: a password's looks like any other.

`POST /v1/FireTV/keyboard` `{"text":"…"}` replaces all of the field's text. Without a keyboard on the screen it answers 200 as well and does nothing.

`play` is the key for the field's action, as on the TV's own remote. After Next the keyboard stays, for the next field.

Old TVs don't know that path. They take one character at a time, with `POST /v1/FireTV/text` and the key `backspace` (*not checked* on one).

## Voice
1. `POST /v1/FireTV/voiceCommand?action=start`. It answers 500 when the last one wasn't stopped.
2. A WebSocket to `wss://<host>:9090/`, with the same headers and HTTP 1.1.
3. The samples in binary messages of any length: 16-bit, 16 kHz, one channel, as fast as they're spoken.
4. Closing it, and `POST /v1/FireTV/voiceCommand?action=stop`.

Alexa listens until then: she doesn't end it by herself, not even after 14 seconds of silence.
