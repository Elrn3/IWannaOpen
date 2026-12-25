# IWannaOpen

[日本語](README.ja.md)

An Android app for playing Windows fangames, such as I Wanna games.

- It runs games made with **GameMaker 8, 8.2 and GameMaker: Studio 1.4** (YYC too)
- It's made to behave just like the original. The part for GameMaker: Studio 1.4 is compared, line by line, with about 7000 lines of results from the real one
- It has no ads and never connects to the internet
- It's in Japanese, English, Chinese (simplified and traditional), Korean, Spanish, Portuguese and Russian
- It's free software under the GPL-2.0. The part that runs the games is based on [OpenGMK](https://github.com/OpenGMK/OpenGMK)

This is an unofficial app, which has nothing to do with the makers of GameMaker. **There are no games in it.** Please get the games you want to play from where their authors offer them.

## Installing

You need a 64-bit phone with Android 8.0 or newer (it was tested on a Pixel 7).

1. Download `IWannaOpen-….apk` from [Releases](../../releases/latest) to your phone
2. Open the APK. If Android asks whether to allow installing unknown apps, allow it for the app you opened the file with, such as your browser

In Brazil, Indonesia, Singapore and Thailand, and in more countries from 2027 on, Android stops apps whose developer hasn't registered with Google, and this one hasn't. If that happens, turn on “Allow apps from unverified developers” in Settings → System → Developer options and follow the instructions. This takes 24 hours, but only once. After that, tap “Install anyway” when Android warns you ([Google's help](https://support.google.com/android/answer/17588095)).

Install new versions the same way, **over the old one**, without removing it first: your games, saves and settings stay. To see whether there's a new version, go to “⋮” → “About this app” → “Check for a new version” in the app. If you add the address of this page to [Obtainium](https://github.com/ImranR98/Obtainium), it finds updates by itself.

To make sure that an APK is the one from this page, compare it with the value in the `.sha256` file beside it.

## Playing

1. Download the ZIP, 7z or RAR file of a game to your phone, from its author's page
2. Tap “Add a game” in the app and pick that file. The app unpacks it
3. Tap the game in the list to start it

| What you want to do | How |
|---|---|
| Open the menu (quitting, zoom, clock and so on) | Go back twice |
| Move, add or resize the buttons | “Edit the buttons” in the menu. You can save the layout for all games or for one |
| Press a key that has no button | The “Keys” button on the screen |
| Play a game that uses the mouse | Tap and drag right on the game's picture |
| Play with a game controller | Just connect it by USB or Bluetooth. The buttons on the screen go away while you use it, and are back when you touch the screen. Under “Controller” in the menu, you can see what each button does and change it |
| Read the readme, set tags, delete a game | Touch and hold the game in the list |
| Use the app in another language than the phone | “⋮” → “Language” (from Android 13 on) |

**If a Bluetooth controller is slow**, turn on “Reduce Bluetooth delay” under “Controller”. To save battery, Android often lets Bluetooth rest, and this keeps it from resting while you play (it uses a little more battery on the phone and the controller). It needs the “Nearby devices” permission, which the app only asks for when you turn this on. If a button is still slow now and then, turn off “Scan for nearby devices”, which looks for new earphones and the like, in the phone's settings: your profile → “All services” → “Devices”.

[docs/compatibility.md](docs/compatibility.md) lists the games that were tested. Games made with GameMaker Studio 2 or later don't run yet.

## Moving your saves

- **To a new phone:** export everything into one file with “⋮” → “Transfer data”, and import it on the same screen of the new phone. You can export just the saves and settings, or the games too
- **For one game:** touch and hold it and pick “Saves”, where you can export and import
- **From Windows:** with the same “Saves” → “Import”, pick the files that the game saved on Windows

Saves that an import replaces are kept. “Undo the import”, also under “Saves”, brings them back.

**Uninstalling the app deletes your games and saves**, so please export them first. On Android 10 or newer, you can tick “Keep app data” while uninstalling, and everything is back once you install the app on the same phone again.

## If you find a bug

Save a report as soon as something looks wrong. It records what you did in the game, so even a bug that's hard to make happen again can be looked into.

1. While playing, press the “Keys” button on the screen and then “Bug report” at its top (“Save a bug report” in the menu does the same)
2. In the list of games, touch and hold the game → “Bug reports” → your report → “Export” → **“Export for everyone to see”**
3. Attach the ZIP to a new [issue](../../issues/new/choose) and write what was wrong

**Everyone can see issues.** The art and sounds of a game belong to its author, so what you export for everyone to see has none of the game's pictures, sounds or texts in it. Please don't attach files of the game, screenshots or the full report. What's in the report for everyone are the keys you pressed and what you typed, your saves, your note, and facts about the app and the device, such as its model.

Please don't ask a game's author about problems with this app.

## For authors of games

This app only runs games that players got themselves, just as they are. It has no way to hand out or download games, or to take art, sounds or code out of them. If something about it troubles you, please let me know in the [issues](../../issues).

## Development

The documents are in Japanese.

| Document | What's in it |
|---|---|
| [docs/building.md](docs/building.md) | How to build it, what's in which folder |
| [docs/testing.md](docs/testing.md) | Testing, playing back bug reports |
| [docs/releasing.md](docs/releasing.md) | How to release a version |
| [CONTRIBUTING.md](CONTRIBUTING.md) | Rules for contributing (which code may be used), translating (in English too) |
| [docs/app.md](docs/app.md) | How the app works in detail |
| [docs/opengmk-changes.md](docs/opengmk-changes.md) | What was changed in OpenGMK, udon and ramen |
| [docs/gamemaker-8.2.md](docs/gamemaker-8.2.md) | Games made with GameMaker 8.2 |
| [docs/gamemaker-studio.md](docs/gamemaker-studio.md) | Games made with GameMaker: Studio 1.4, comparing with the real one |
| [docs/yyc.md](docs/yyc.md), [docs/yyc-notes.md](docs/yyc-notes.md) | Games built with YYC, whose code is machine code |
| [docs/supersound-notes.md](docs/supersound-notes.md), [docs/gmfmod-notes.md](docs/gmfmod-notes.md) | Replacements for DLLs that play music |
| [docs/todo.md](docs/todo.md) | What's left to do |

## Licence

GPL-2.0-only ([LICENSE](LICENSE)), without any warranty. The licences of everything it's based on or uses are in [docs/licences.md](docs/licences.md).
