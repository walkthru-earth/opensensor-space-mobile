# Bluetooth pairing test page

A bench page for [issue 469](https://github.com/walkthru-earth/opensensor-space-mobile/issues/469). It shows if Chrome can pair with a
board by its six digit PIN, read the board info and read one file. It is no part of app.opensensor.space.

**No real board was tried yet.** The tests use a fake board, so they say nothing about pairing. Only the steps below can.

## Before you start

**This test can push out phones that are paired with the board now, also the phone of the owner.** A board keeps three pairings. Each
new computer or phone takes one place, and when all three are taken the board removes the oldest pairing. Runs on macOS, Windows and
Android are three new pairings, so together they can push out all three older ones.

- Begin with one computer only. Go on to the next system only when the owner of the board is fine with that.
- The way back for a phone that was pushed out has two steps. First forget the sensor in the Bluetooth settings of the phone, then pair
  it again in the app with the six digits. The phone still holds the old pairing, so do not skip the first step. The files that the
  phone already has stay.
- Forgetting the board on the computer does not free its place on the board.

Then prepare the test.

- Take a computer with Chrome or Edge on macOS or Windows, or an Android phone with Chrome. Safari and Firefox have no Web Bluetooth.
  Chrome on Linux needs `chrome://flags/#enable-experimental-web-platform-features`.
- Know the six digits. A board with a screen shows new ones for each try. A board without a screen has its own fixed PIN, which its
  owner reads over the USB cable with `parquet owner-pin`.
- Close the OpenSensor app on every phone near the board. A board takes one Bluetooth connection at a time.
- When this computer or phone was paired with the board before, forget the board in its Bluetooth settings. Otherwise no PIN is asked
  for and the test proves nothing about the PIN.
- The pairing mode of the board must be `random` or `fixed`. With `none` every computer gets in without a PIN.

## Open the page

The browser gives Bluetooth only to a secure address, and `localhost` is one. From the root of the repository run this.

```bash
python3 -m http.server 8469 --bind 127.0.0.1 --directory tools/ble-web-test
```

On Windows the command starts with `py` in place of `python3`. Then open <http://localhost:8469/>. Stop it with Ctrl and C.

For an Android phone, connect it to that computer by USB with USB debugging on, run the line below, and open the same address in Chrome
on the phone.

```bash
adb reverse tcp:8469 tcp:8469
```

## Do the test

1. Press **Choose a board and test** and choose the board in the list of the browser. It is called `OS-` and four characters.
2. Type the six digits in the window that the computer, the phone or the browser opens. The page never asks for them. Be quick. The
   board closes a link that is not paired 60 seconds after it showed the digits, and 30 seconds after the connection if nothing asked for them.
3. Wait until **Disconnect** has passed. A card with many files takes a while in **List the files**.
4. Write down if a window asked for the six digits. The page cannot see that.
5. Press **Connect again without choosing**. This tests a second connection in the same page.
6. Reload the page and press **Connect again without choosing** once more. This tests if the browser still knows the board.
7. Copy the result after each run into issue 469, with the answer of step 4 and the name of the system. The result has the
   version of the browser and no id of the board. The ids are under Board info, which you do not need to copy.

Do it on one computer first and add that result to the issue. macOS, Windows and Android each pair in their own way, so the issue needs
a run on each in the end, but each one takes a place on the board, see [Before you start](#before-you-start). For a refused pairing,
forget the board, start again and type wrong digits or close the window.

## What each result means for issue 469

| Result | Meaning |
| --- | --- |
| Every step passed and the six digits were asked for | Pairing and reading work on this system. The first two boxes of the issue are met for it |
| Every step passed and nothing asked for digits | The computer was paired before, or the board is in mode `none`. Forget the board and test again |
| **Pair by the first protected read** failed | The digits were wrong or late, or pairing does not work here. Try twice more with a fresh start. If it still fails, this system speaks for dropping the idea |
| **Pair** says that the link was lost | The board or the browser ended the link. Digits that come too late are one cause |
| **Find the board** failed with `NotFoundError` | The list was closed without a choice. When the board was not in the list, it is too far away, connected to a phone, or the browser may not use Bluetooth. On a Mac that is in System Settings, Privacy and Security, Bluetooth |
| **Connect and find the service** failed | No pairing was tried yet, so this says nothing about it. Go closer and try again |
| **List the files** or **Open one file** failed | Pairing worked. The text gives the answer of the board. `busy` means try again later. A board without a finished file has nothing to read |
| **Read the file** failed, or windows were asked for again | Pairing worked, but notifications or the link were lost. Try again next to the board. If it stays, a web version could not download files well here |
| **Check size, CRC-32 and PAR1** failed | The page did not get the file as the board announced it. Add the result to the issue |
| Connect again passed in the same page | A page that stays open can connect again without the list |
| Connect again passed after a reload | The browser keeps the permission. Note it for the third box |
| Connect again after a reload says no `getDevices` or no permission | A person has to choose the board on every visit. That is an answer for the third box too |

The [status page of Web Bluetooth](https://github.com/WebBluetoothCG/web-bluetooth/blob/main/implementation-status.md), read on 2026-12-29,
lists finding a board again after a reload only behind `chrome://flags/#enable-experimental-web-platform-features` and
`chrome://flags/#enable-web-bluetooth-new-permissions-backend`. Test without these flags first. A result with them does not count for visitors.

A web page cannot see or choose the MTU. The largest notification in the result gives a hint. The contract asks for an MTU of at least
247, which is a notification of up to 244 bytes.

## What it does to the board

It sends four commands, `LIST`, `OPEN`, `READ` and `CLOSE`, and reads the board info. `allowed` in `protocol.mjs` stops every other
command before it is sent, and a test tries all other numbers. It changes no setting, no clock and no file. Three things stay on the board.

- The pairing itself, one of three places. It can push out a phone that is paired now, and it stays when the computer forgets the board.
  [Before you start](#before-you-start) has the way back.
- A full listing clears the hint for new files that the board sends to phones nearby. A phone then finds the files with its next regular sync.
- The end of the connection in the board's own log.

The page contacts no server, stores nothing and has no analytics. Its own rule in `index.html` lets the browser load only the files of
this folder, and a test compares that rule word by word. It never shows a token, a PIN or a network name, and of a frame that it did
not ask for it keeps only the number.

## Tests

`verifyWeb` runs them in `:web:testBleBench`, with the Node of the build. They need Chrome, or `CHROME_BIN`, and `python3`.

```bash
./gradlew :web:testBleBench
node --test tools/ble-web-test/test/*.test.mjs   # the same with a Node of your own, 22 or newer
```

| File | Tests |
| --- | --- |
| `test/check.test.mjs` | The steps against the fake board, the allow list, the content policy, the secrets and the bytes of the contract |
| `test/page.test.mjs` | The page in headless Chrome, without Bluetooth and with the fake board |
| `test/site.test.mjs` | That `web_site.py` leaves this folder out and that `check_web_bundle.py` refuses its files |
