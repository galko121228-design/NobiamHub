# Ping HUD and FPS Unlock

Two new inbuilt modules (Mod menu -> Inbuilt): **Ping** (`net_stats`) and **FPS Unlock** (`fps_unlock`).

## Ping

HUD element, draggable in the HUD editor like the FPS counter. Text: `● 42 ms`.

| | green | yellow | red |
|---|---|---|---|
| ping | < 80 ms | 80-150 ms | > 150 ms |

States: `Ping: --` (no server session), yellow `No data for N s` (stalled), red `Connection lost` (silent for 5 s+).
Packet loss is **not** measured any more (removed together with its "show incoming / outgoing separately" setting).

How it works (`app/src/main/cpp/inbuiltmods/src/netstats/`):

* `netstats.cpp` hooks libc `sendto/recvfrom/sendmsg/recvmsg` (same Gloss mechanism as the FPS counter)
  and passes every UDP payload, read-only, to the tracker. Nothing is sent, delayed or modified.
* `netstats_core.h` follows RakNet's datagram bookkeeping: ping = send time of datagram N -> ACK for N (smoothed).
  A peer only counts as a server after 8 consecutive plausible datagrams.
* Crash-hardening: `sendmmsg/recvmmsg` are no longer hooked; hooks are installed at most once per process (a retry after a
  half-successful attempt used to hook the same function twice); the observer uses `try_lock`, so it can never block the
  game's network thread.
* Host-side unit test of the algorithm: `app/src/main/cpp/inbuiltmods/tests/netstats_core_test.cpp`
  (`g++ -std=c++17 -Isrc tests/netstats_core_test.cpp -o /tmp/t && /tmp/t`).

Diagnostics: logcat tag `LeviNet` lists which libc functions were hooked; `NetStatsOverlay` logs
`RakNet datagrams seen: tx=.. rx=..` 15 s after start. `tx=0` or `rx=0` means the game uses a call that is not hooked.

## FPS Unlock

Three independent limits are lifted:

1. **vsync / swap interval** - `eglSwapInterval` is forced to 0 (hook + re-applied on every new surface); turning the mod
   off restores whatever the game last requested. `ANativeWindow_setFrameRate*` calls (Android 11+) are neutralised.
2. **The game's own cap** - before launch `GameFramerate` sets `gfx_max_framerate:999` and `gfx_vsync:0` in options.txt,
   only on lines that already exist, remembers the old values and restores them when the mod is switched off
   (unless the user changed them in the meantime).
3. **Display mode** - the window requests the panel's highest refresh rate at the current resolution.

Limits that cannot be removed: the screen cannot show more frames than its refresh rate (extra FPS only lowers latency),
and the OS/thermal governor can still throttle the device.

## Not verified here

No Android toolchain / Gradle / network was available, so the APK was not built or run. Done instead: native files
syntax-checked against stub headers, RakNet tracker unit-tested on the host, `GameFramerate` text logic mirrored and checked,
Java/Kotlin brace-checked. Run `./gradlew :app:assembleDebug` and test on a device against a real server.
