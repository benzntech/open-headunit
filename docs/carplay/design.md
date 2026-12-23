# Native CarPlay receiver — design record

Companion to the [BS-180](/BS/issues/BS-180) phased plan. This is a bounded,
compaction-friendly record of the native CarPlay stack that already lives in-tree.
It documents what exists; it does not introduce new code. Where protocol work was
informed by an external project, the class headers carry the attribution — this
doc keeps the same references.

- Package: `com.andrerinas.openheadunit.connection.carplaynative` — 98 Kotlin files
  under `app/src/main`, 90 JVM test files under `app/src/test`
- No submodules, no vendor directories, no external imports
- Wired into the app via `aap/AapService` (lazy `carPlayNativeManager` /
  `carPlayWirelessManager`), `main/SettingsFragment`, `main/HomeFragment`, and
  the USB attach path (`app/UsbAttachedActivity`, `connection/usb/UsbLauncherManager`)

## Layout

```
carplaynative/
  (root)  session orchestration, MFi signing, identity, activity
  iap2/   iAP2 CSM, control messages, MFi auth
  airplay/ AirPlay screen stream, audio, touch/HID, pairing
  lockdown/ usbmux lockdown client, TLS + PairSetup/PairVerify records
  usb/    USB transport: NCM, usbmux, legacy, policy
  net/    transport-neutral sockets + userspace IPv6 stack
  codec/  plist, RTSP, TLV8, base64 primitives
  crypto/ SRP6a server, nonces, key schedules
  wireless/ Wireless CarPlay: BT RFCOMM iAP2, mDNS, wireless link
```

## Transports

| Path | Entry | Notes |
|---|---|---|
| USB (wired) | `usb/IphoneUsbLink.kt`, `usb/NcmUsbLink.kt` | Android USB CDC-NCM; `usb/Ntb16Codec.kt` + `usb/NtbReassembler.kt` reassemble NCM data; `usb/EthernetIpv6.kt` does the IPv6/ARP-lite framing |
| USB (legacy) | `usb/LegacyIphoneLink.kt` | Pre-NCM iPhones over usbmux pipes |
| Userspace IPv6 | `net/UserspaceIpv6Stack.kt` | Minimal userspace IPv6 + NDP + UDP + TCP over an `EthernetLink`; no VpnService/TUN needed — the stack runs next to a dummy VPN and in the Play Store flavor |
| Wireless BT iAP2 | `wireless/CarPlayBluetoothIap2.kt` | Registers the iAP2 Accessory + CarPlay RFCOMM service records; accepted or initiated sockets wrap into `BlockingDuplexByteStream` and feed the same iAP2 pipeline as wired |
| Wireless Wi-Fi | `wireless/CarPlayMdnsResponder.kt`, `wireless/CarPlayWirelessLink.kt` | Pure-Kotlin mDNS (`_airplay._tcp.local` on 5353) over the active Wi-Fi/AP interface; also parses the phone's `_carplay-ctrl` announcements. The system-hotspot/Wi-Fi-Direct plumbing lives in `connection/wifi/modes/nativeaa` |

## iAP2 + MFi (`iap2/`)

- `Iap2Link.kt` — CSM channel framing (state machine, magic, retransmit),
  follows DiPlay's `Iap2LinkEngine` design; `Iap2Csm.kt` holds the wire codec
- `Iap2Control.kt` — MFi SAp authentication (challenge/response via the signer),
  control-message 0x4300/0x4301 exchange, StartSession
- `Iap2Identification.kt` — identification messages per the recorded wired session
- `Iap2Messages.kt` — message ids + encodings; `Iap2Pump.kt` — the read loop
- MFi: `MfiChipClient.kt` drives the Apple MFi I2C chip (register sequence,
  timing-injectable for tests); `MfiChipProbe.kt` / `MfiChipLocationPolicy.kt`
  locate the chip; `CarPlaySigner.kt` + `FileSigner.kt` / `LinkSigner.kt`
  hold the signed-payload producers; `CarPlaySignerPolicy.kt` picks the active
  signer and gates availability (`CarPlayNativeAvailability`)

## Pairing & crypto (`airplay/`, `lockdown/`, `crypto/`)

- `airplay/PairSetup.kt` / `airplay/PairVerify.kt` — SRP6a-based pairing and
  verify, ported from xcertplay; `crypto/Srp6aServer.kt` is the SRP server
  (ported from xcertplay + LIVI), `crypto/CarPlayCrypto.kt` the key schedules,
  `crypto/Nonces.kt` nonce handling
- `lockdown/LockdownClient.kt` + `lockdown/LockdownPlistChannel.kt` — usbmux
  lockdown over Plist channels; `lockdown/PairRecord.kt` / `PairRecordStore.kt`
  persist device pairing records; `lockdown/TlsDuplexChannel.kt` +
  `LockdownTlsEngineFactory.kt` the TLS layer
- `airplay/AuthSetup.kt`, `airplay/SetupNegotiation.kt`, `airplay/PeerGate.kt`
  — pre-session setup, capability negotiation, and peer-IP admission (only the
  phone side of the NCM link may open AirPlay)

## AirPlay media plane (`airplay/`)

- `AirPlayServer.kt` — the per-session AirPlay receiver, bound to the tunnel
  address only; RTSP routes in `RtspRoutes.kt`
- Screen: `ScreenPacket.kt`, `AirPlayStreams.kt` (socket/thread lifecycle),
  `AnnexB.kt` (H.264 Annex-B), `KeyFrameThrottle.kt`, `NtpPacket.kt`
  (timing), `AudioChannelFormats.kt` + `AudioPacket.kt`
- Touch/HID: `AirPlayTouchReport.kt` (phone → head-unit touch, pixel coords of
  the picture), `CarPlayHidInput.kt` (head-unit keys/steering wheel → CarPlay
  HID: media, telephony, and knob reports), `HidDevices.kt`
- `AirPlayCommands.kt` — control commands incl. screen key-frame request and
  host-UI "return to car"; `AirPlayAudioRouting.kt`, `PhoneSilence.kt`
- Identities: `AirPlayIdentity.kt` (generated device identity),
  `InfoPlist.kt` (the `/info` plist), `CarPlayOemIcons.kt`
- `AirPlayStorage.kt` — files on disk; `Der.kt` / `EcdsaSignature.kt` — ECDSA
  signing primitives; `CarPlayIdentityImport.kt` / `CarPlayIdentityLocalFiles.kt`
  / `CarPlayIdentityLocalPickerDialog.kt` — user-provided identity import

## Session orchestration (root)

- `CarPlayNativeSession.kt` — a pure reducer: events + a clock in, phase state
  and actions out. Phases: `Idle → AwaitReenumeration → AwaitSecondPermission →
  Opening → Pairing → Iap2 → Authenticating → StartSent → NetworkUp → AirPlay →
  Streaming → Ended`, with named deadlines (re-enumeration 10 s, NCM first
  frame 30 s, first 0x4300 30 s, AirPlay connect 2 s, video 15 s, detach
  grace 500 ms)
- `CarPlayNativeManager.kt` — threads and sockets around the reducer: attach /
  detach / permission / stop, a per-attempt ticker (250 ms), queued attach
  across a closing session, the user-exit latch, and the `StateFlow` surfaces
  (`phase`, `ends`, `hostUiRequests`, `videoSize`, `isLive`). The wired
  session object is the one that talks to `AirPlayServer` and the USB link
- `CarPlayNativeAndroid.kt` — the Android adapter: `IphoneDevice`, the
  `IphoneUsbPort` over `UsbManager`, `OpenedIphone` (usbmux + NCM), `CarkitOpener`
- `CarPlayNativeActivity.kt` — the full-screen surface for one session; holds
  no session state, follows the manager; touch input and HID output meet here
- `CarPlayNativeScreenPolicy.kt` — surface/scaling policy; `CarPlayNativeInfo.kt`
  — the product identity + `/info` options (RHD, night, fps, dpi presets, OEM
  icons); `CarPlayNativeAvailability.kt` — why native CarPlay cannot run on a
  unit (API floor, no TUN, no signer) and the log line of each verdict
- `HostMacPolicy.kt` — the host-side NCM MAC (locally administered, as
  xcertplay/DiPlay use it)

## Wireless controller

`wireless/CarPlayWirelessManager.kt` — the Wireless CarPlay controller:
RFCOMM iAP2 listen + initiate (`CarPlayBluetoothIap2`), MFi auth and wireless
identification on the BT socket, the Wi-Fi info (0x5703) and StartSession
(0x4301) flow, `_airplay._tcp` mDNS advertisement, and the `AirPlayServer`
on port 7000 over plain TCP/UDP. `CarPlayWirelessLink.kt` carries the
transport between the iAP2 phase and the AirPlay phase. `AapService` lazily
constructs it (`carPlayWirelessManagerIfMade`) and drives start/stop,
prompt hold, and background defer; `CarPlayNativeActivity` picks the manager
by source (wired attach vs. wireless session).

## Integration points

- `aap/AapService.kt` — construction, `watchCarPlayNative`, phase reporting,
  wireless start/stop, AA vs. CarPlay arbitration (the gate is `ConnectionArbiter`)
- `main/SettingsFragment.kt` — native CarPlay toggle + signer + options
- `main/HomeFragment.kt` — session status + entry point
- `utils/Settings.kt` — persisted keys (enable, signer, auto-reconnect, etc.)
- `connection/wifi/modes/nativeaa/NativeAaHandshakeManager.kt` — the hotspot /
  Wi-Fi Direct mode that feeds the wireless path

## Gaps vs. the ticket

Phases 1–3 (research, scaffold, protocol core) are complete and in-tree, as the
table above records. Phase 4 (BS-93 auto-start UX), Phase 5 (device smoke +
jam-proof evidence), and Phase 6 (NOTICE/README attribution) remain; they are
scoped in the plan document on this issue.
