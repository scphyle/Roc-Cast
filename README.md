# Taz Roc Cast

Cast your Android phone's audio to any [Roc](https://roc-streaming.org) receiver
(PipeWire `roc-source`, PulseAudio, `roc-recv`). License: GPL-3.0. Bundled
third-party code and its licenses: `THIRD_PARTY_LICENSES.txt` (also shown in the
app under Settings > Full license texts).

## Features

* App audio capture (AudioPlaybackCapture, Android 10+), not the mic
* Roc sender: plain RTP, **FEC off** (some distro builds of libroc can't decode FEC)
* 44.1 kHz float stereo (roc 0.2 L16 is fixed at 44.1 kHz, so roc never resamples),
  5 ms chunks; capture buffer drained if a backlog builds
* Cast volume: 25 steps (dB curve), on the hardware volume keys via a remote
  MediaSession, plus the in-app slider
* Foreground service + notification with Stop
* Low-latency Wi-Fi lock while casting
* Android 17: asks for `ACCESS_LOCAL_NETWORK` (without it every `sendto()` fails with EPERM)
* Receiver discovery over mDNS (`_roc._udp`), manual host/port as fallback
* Quick Settings tile and resizable home screen widget: one tap casts to the
  last receiver (Android still shows its capture consent prompt each time)
* Compose + Material 3 UI with Material You colors and light/dark; wavy volume
  slider that scrolls while casting; Settings with source link and credits
* Adaptive launcher icon with themed (monochrome) variant
* Mutes the phone's own media output (speaker, Bluetooth) while casting (setting)
* Per-receiver delay, 0 to 1000 ms, to line a receiver up with other speakers
* Receivers on several addresses: each path is pinged and the fastest is used
* Stops if Wi-Fi is gone for 8 s; follows the receiver to a new IP mid-cast

Not yet: FEC toggle.
Packet length is 5 ms (`PACKET_LENGTH_NS` in CastService); try 2.5 ms when tuning latency.

## Build and run

Gradle 9.5, AGP 9.3 (built-in Kotlin), compileSdk/targetSdk 37, JDK 17+,
NDK r28c (28.2.13676358), cmake, python3.

    git clone --recurse-submodules https://git.tazhome.net/Taz/Roc-Cast.git
    roc/build-libroc.sh        # once: libroc.so for arm64-v8a, armeabi-v7a, x86_64
    ./gradlew installDebug     # or assembleRelease (R8, about 11 MB)
    adb logcat -s RocCast

Pick a receiver from the list (or enter one), Start casting, allow the capture
prompt.

## Receiver setup (Linux)

Any Linux machine running PipeWire can be a receiver: a desktop, a laptop, or a
small box wired to speakers. These steps make it play whatever the phone casts
on its default output, and show up in the app by name.

### 1. Check for PipeWire

    pactl info | grep "Server Name"

It should say `PulseAudio (on PipeWire ...)`. Most current distros (Ubuntu
22.10+, Debian 12+, Fedora 34+, Arch) use PipeWire by default.

### 2. Install the Roc module and Avahi

Debian / Ubuntu:

    sudo apt install libpipewire-0.3-modules avahi-daemon

Arch:

    sudo pacman -S pipewire-roc avahi
    sudo systemctl enable --now avahi-daemon

Other distros: install the package that provides
`libpipewire-module-roc-source.so`, plus Avahi.

### 3. Add the Roc receiver to PipeWire

Create `~/.config/pipewire/pipewire.conf.d/roc-cast.conf`:

```
context.modules = [
  { name = libpipewire-module-roc-source
    flags = [ nofail ]
    args = {
      local.ip = 0.0.0.0
      local.source.port = 10001
      local.repair.port = 10002
      local.control.port = 10003
      fec.code = disable
      sess.latency.msec = 100
      source.name = "Roc Cast"
      source.props = {
        node.name = "roc-cast"
        node.description = "Roc Cast"
      }
    }
  }
]
```

`fec.code = disable` must stay: the app sends plain RTP, and a receiver
expecting FEC plays it as a loud buzz. Then restart PipeWire:

    systemctl --user restart pipewire pipewire-pulse wireplumber
    wpctl status | grep roc-cast        # should list the roc-cast stream

The "Roc Cast" stream plays on the default output. To send it somewhere else,
move it in `pavucontrol` (Playback tab) or your desktop's sound settings.

On a headless box with no one logged in, keep the user's PipeWire running after
boot with `sudo loginctl enable-linger $USER`.

### 4. Announce it so the app can find it

Create `/etc/avahi/services/roc-cast.service` (Avahi picks it up without a
restart). `<name>` is what the app shows:

```xml
<?xml version="1.0" standalone="no"?>
<!DOCTYPE service-group SYSTEM "avahi-service.dtd">
<service-group>
  <name>Living Room</name>
  <service>
    <type>_roc._udp</type>
    <port>10001</port>
    <txt-record>fec=disable</txt-record>
  </service>
</service-group>
```

Skip this step if you'd rather type the receiver's IP and port 10001 into the app.

### 5. Open the firewall

The audio arrives on UDP 10001, and discovery uses mDNS on UDP 5353. With ufw,
allowing only your local network (adjust the subnet):

    sudo ufw allow from 192.168.1.0/24 to any port 10001 proto udp
    sudo ufw allow from 192.168.1.0/24 to any port 5353 proto udp

### 6. Cast

Open the app, pick the receiver, tap Start casting and allow the capture prompt.

### Troubleshooting

* **Receiver not in the list:** mDNS is blocked or Avahi isn't running
  (`systemctl status avahi-daemon`). Some routers block mDNS between Wi-Fi and
  wired, or on guest networks. Enter the IP and port 10001 by hand instead.
* **Loud buzz:** FEC mismatch. Check `fec.code = disable` and restart PipeWire.
* **Casting but silent:** the firewall drops UDP 10001, or the "Roc Cast" stream
  is muted or routed to the wrong output (check `pavucontrol`).
* **Several network paths:** a receiver on the network through several
  interfaces (say wired and Wi-Fi) is announced on all of them; the app pings each
  address and uses the fastest. To pin it to one, set `allow-interfaces=` in
  `/etc/avahi/avahi-daemon.conf`.
* **Lower latency:** reduce `sess.latency.msec` (default 100; lower means more
  dropouts on poor Wi-Fi), and set a smaller `node.latency` in `source.props`.
* **Several receivers out of sync:** set a per-receiver delay in the app's
  Settings.

## Security and privacy

* No accounts, no analytics, no internet traffic: the app only talks to the local
  network (mDNS discovery, ping to compare paths, RTP audio to the receiver).
* Audio is sent as **unencrypted** RTP (Roc has no encryption). Anyone on the same
  network can listen in. Use it on networks you trust.
* mDNS is not authenticated: a device on the network can announce a receiver
  under any name. Check the address shown under a receiver if that matters.
* Nothing is recorded or stored. Settings (receivers, delays, volume) stay on the
  phone and are excluded from backups.
* The only app component other apps can reach is the launcher activity; the
  Quick Settings tile is bound by the system only.

## F-Droid

* Native code is built from source: `:roc` holds roc-java 0.2.1's bindings
  (MIT, `roc/LICENSE-roc-java`), and `roc/build-libroc.sh` builds the
  `roc/roc-toolkit` submodule (pinned v0.2.6, plus `roc/patches/`). Its
  `3rdparty/_distfiles` submodule bundles libuv, OpenFEC, SpeexDSP and Ragel, so
  the build is offline. The recipe removes the bundled tarballs it doesn't use.
* Store listing: `fastlane/metadata/android/en-US/`. Recipe draft:
  `fdroid/net.tazhome.roccast.yml` (submit to fdroiddata as a merge request).
* All `.so` files are 16 KB page aligned (NDK r28+), so no Android 16+ warning.
* Package ID is final: `net.tazhome.roccast`.
