# Timo-Remote v1.2
Standalone full-screen Icone Iron Pro Android remote (`com.timo.remote`) using live-verified `/dev/input/event0` scancodes over persistent LAN Telnet (`TCP_NODELAY`).
- Zero Termux dependency.
- Exact `DOWN` -> hold -> `UP` timing.
- Native `RECALL` (`0x02f0` / `752`): 1 press = ~14 last channels, 2 presses = toggle last 2 channels.
- `CURSOR` (`KEY_F9`), `VOD` (`KEY_F17`), `IP/SAT` (`KEY_F18`), `EXIT` (`KEY_F14`).
- `TV` long-press (`550ms`): independent in-app Telnet launcher unlock.
