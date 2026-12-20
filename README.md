# Timo-Remote v1.6
Standalone full-screen Icone Iron Pro Android remote (`com.timo.remote`) with permanent JKS signing (`app/timo-remote.jks`), live-verified `/dev/input/event0` scancodes, and Egyptian Arabic voice control (`RecognizerIntent`).
- Permanent `timo-remote.jks` signing key for seamless in-place updates.
- `EXIT` = `KEY_ESC` (`1`), `MENU` short = `KEY_MENU` (`139`), `MENU` long (`550ms`) = `KEY_F14` (`184`) recent apps.
- `RECALL` = `0x02f0` (`752`) native, `CURSOR` = `KEY_F9` (`67`), `VOD` = `KEY_F17` (`187`), `IP/SAT` = `KEY_F18` (`188`).
- `setPointerCapture` so long holds on `INFO` (signal), `BLUE` (plugins), `MENU`, `VOL`, `CH` never slip early.
- `SOURCE` replaced with `🎤 Mic` (`ar-EG` voice commands + green listening glow).
- `TV` long-press (`550ms`): independent in-app Telnet launcher unlock.
