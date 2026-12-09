# Windows core: live relay check

`relay-e2e.mjs` starts a private local relay (`wrangler dev`, fresh state, random setup secret), plays a Pixel and a Mac, and pairs the Windows core's test harness with a real invitation code. It proves:
- a live text copy and a live image copy land on the Windows clipboard, while history from before joining only goes into history,
- named pins (and removing the name) arrive,
- the PC is receive only: a copy made on it stays local, the relay never sees an event from it, and its only requests are join, devices, the live socket, image downloads and acknowledgements.

Run from the repo root after `npm ci` in `relay/`: `node windows/e2e/relay-e2e.mjs` (needs the .NET SDK; it builds `windows/Clipboard.Windows.Tests` first).
