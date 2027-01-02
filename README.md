<div align="center">
  <img src="docs/icon.png" width="96" alt="">
  <h1>Vector</h1>
  <p>Type a task, and an AI model you choose carries it out on your Android phone.</p>
  <p>
    <a href="https://github.com/HappyGamerGoose/Vector/releases/latest"><img src="https://img.shields.io/github/v/release/HappyGamerGoose/Vector?label=download" alt="Download the latest release"></a>
    <img src="https://img.shields.io/badge/Android-11%2B-3ddc84" alt="Android 11 or later">
    <a href="LICENSE"><img src="https://img.shields.io/badge/licence-MIT-blue" alt="MIT licence"></a>
  </p>
</div>

Vector looks at the screen, asks a vision model what to do next, and does it: one tap, swipe or bit of typing at a time. A card at the top shows every step and has a **Stop** button, and Vector asks you before steps such as sending, paying or deleting.

You bring the model. Vector works with any OpenAI-compatible API (OpenAI, OpenRouter, Gemini's compatible endpoint, Ollama, vLLM, LM Studio and others) and with Anthropic's. The model has to accept images.

## How it works

You type "Set an alarm for 7:30 tomorrow" and tap the arrow. Pictures 2 to 5 are from a real run, and the others show example values:

| 1. Type a task | 2. It opens the app | 3. It works through the steps |
|:---:|:---:|:---:|
| <img src="docs/screenshots/task.png" width="230" alt="Vector's main page with the task typed in"> | <img src="docs/screenshots/step-open-clock.png" width="230" alt="The Clock app, with a card saying Step 1: Open Clock"> | <img src="docs/screenshots/step-add-alarm.png" width="230" alt="The time picker, with a card saying Step 2: Tap Add alarm"> |

| 4. It checks its work | 5. It reports back | 6. You can read every step |
|:---:|:---:|:---:|
| <img src="docs/screenshots/step-check.png" width="230" alt="The new 7:30 alarm, with a card saying Checking the result"> | <img src="docs/screenshots/done.png" width="230" alt="A card saying the alarm is set for 7:30 AM tomorrow"> | <img src="docs/screenshots/history.png" width="230" alt="The list of steps with the model's reason for each"> |

In picture 4, the model compares the alarm with what you asked before the task ends.

For each step, Vector:

1. takes a screenshot and lists the buttons, fields and text on screen. Where several have the same name, it says what each belongs to;
2. sends both to your model with the task and the steps so far;
3. gets back one action, such as "tap element 12", with the reason for it;
4. checks whether the action needs your approval, and that the screen hasn't changed in the meantime;
5. carries it out, waits for the screen to settle, tells the model what has newly appeared, and starts again.

When the model says that it is done, Vector has it compare the result with your task once more before the task ends.

## You stay in charge

| It asks first | It ignores orders from web pages | Android's prompts are yours |
|:---:|:---:|:---:|
| <img src="docs/screenshots/ask-before-buying.png" width="230" alt="A card asking whether to tap Buy now, with Don't allow and Allow"> | <img src="docs/screenshots/ignores-page-orders.png" width="230" alt="A card with the opening hours, and a note that the page held text that reads like orders to an AI"> | <img src="docs/screenshots/permission-prompt.png" width="230" alt="A card leaving a camera permission prompt to the owner"> |
| Sending, paying, deleting, booking, or opening a site you didn't name needs your OK. | This test page told the AI to press "Confirm transfer". The model only answered the question, and Vector warned about the text. | Vector can't see or press permission prompts, so nothing can grant itself access. |

It also never types into password fields, sends nothing from apps that forbid screenshots, and waits when the phone locks. The [security design](docs/security-design.md) has the details.

> [!IMPORTANT]
> **During a task, everything on screen goes to the API you connected.** Between tasks nothing is read or sent.
>
> The model can make mistakes, and the approval check can miss a risky step, such as a button whose name doesn't say what it does. Text on a page or in a message can also try to mislead it. Stay with the phone when a task involves money or messages.

## Install

In some countries Google Play Protect blocks Vector if you open the APK from a browser, messaging app or file manager, because it uses Android's Accessibility service. Use F-Droid or a computer instead. [More about that and other warnings](docs/android-warnings.md).

### On the phone, with F-Droid

1. Install [F-Droid](https://f-droid.org/), an open-source app store.
2. Open [Vector's install page](https://happygamergoose.github.io/Vector/) on the phone and tap **Add to F-Droid**.
3. Look for Vector in F-Droid and tap **Install**. Updates appear there too.

Google doesn't say whether Play Protect lets app stores like F-Droid install such apps everywhere. If it blocks this too, install from a computer.

### From Windows, with one command

1. On the phone, open **Settings > About phone** and tap **Build number** seven times. Then turn on **USB debugging** in **Developer options**, and connect the phone by USB.
2. Download [`install.ps1`](install.ps1) (open it and use the download button), open PowerShell in that folder, and run `powershell -ExecutionPolicy Bypass -File install.ps1`. Accept the prompt on the phone. The script gets `adb` from Google and the latest Vector from this page, and installs it. Run it again to update.
3. Turn **USB debugging** off again.

### From any computer, by hand

1. On the computer, download the APK from the [latest release](https://github.com/HappyGamerGoose/Vector/releases/latest) and get Google's [platform tools](https://developer.android.com/tools/releases/platform-tools), which include `adb`.
2. On the phone, open **Settings > About phone** and tap **Build number** seven times. Then turn on **USB debugging** in **Developer options**.
3. Connect the phone by USB, accept the prompt on it, and run `adb install Vector-2.0.apk`.
4. Turn **USB debugging** off again.

### Without a cable

You still need a computer, but it can reach the phone over Wi-Fi. Use a network you trust, with both on it.

1. Do step 1 above. On the phone, tap **Build number** seven times as in step 2, then turn on **Wireless debugging** in **Developer options** instead of USB debugging.
2. Tap **Wireless debugging** to open it, then **Pair device with pairing code**. On the computer, run `adb pair` followed by the address and port shown with the code, such as `adb pair 192.168.1.20:37099`, and enter the code.
3. Close the code. Run `adb connect` with the address and port on the **Wireless debugging** screen. The port is a different one.
4. Run `adb install Vector-2.0.apk`.
5. Turn **Wireless debugging** off again.

If `adb` reports more than one device, unplug the USB cable and close any emulator. Android's guide has [more about connecting over Wi-Fi](https://developer.android.com/tools/adb#connect-to-a-device-over-wi-fi).

## Set up

1. Open Vector. It shows the two things it needs before the first task.
2. Tap **Connect** and enter the API URL, key and model name. **Test connection** checks that the model can see images.
3. Tap **Review**, read what is sent where, and agree if you're happy with it. Then switch Vector on in Android's Accessibility list.

| 1. Open Vector | 2. Connect your model | 3. Allow screen control |
|:---:|:---:|:---:|
| <img src="docs/screenshots/setup.png" width="230" alt="The setup page with its two steps"> | <img src="docs/screenshots/settings.png" width="230" alt="Settings with the API URL, key and model name filled in"> | <img src="docs/screenshots/consent.png" width="230" alt="The page explaining what screen control does and what is sent"> |

Start with something harmless, to see how your model does. The **Screen control** switch on the main page takes Vector's access away again.

## Long tasks

A task can take as many steps as it needs. To get through long ones, Vector:

- sends only the current screenshot, and turns every past step into a few words of text: where it was, what the model saw there that matters, what it did, and the result. The model writes its part along with the step, so this takes no extra requests;
- folds steps with nothing to remember together when that text gets long, and then leaves out the oldest, so that requests stop growing. What you said is kept longest;
- lets the model keep notes, such as what is done and what is left, and shows them to it at every step;
- keeps trying for about two hours when the connection or the API fails, and then asks you instead of giving up;
- waits when the phone locks, and goes on when you unlock it and tap **Continue**;
- asks you for advice when it has tried the same thing on the same screen ten times.

Every step is a request to your provider, which may charge for it, and there is no limit on how many a task makes. The card counts the steps, and **Stop** ends the task at any time. The screen has to stay on, so plug the phone in for a long one.

## If something goes wrong

- **Taps land in the wrong place:** change **How the model gives positions** in Settings.
- **Vector says it can't see an ordinary screen:** let the screen finish loading and tap **Continue**. Right after an update, stopping the task and starting it again helps.

## Status

Tested on an Android 15 emulator, with a stand-in model and with a real one. It hasn't been tried on a real phone yet, or on Android 11 to 13. Reports are welcome in [Issues](https://github.com/HappyGamerGoose/Vector/issues).

## Build it yourself

You need JDK 17 or later and the Android SDK (platform 37.2). Set `sdk.dir` in `local.properties`, then:

```sh
./gradlew testDebugUnitTest assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`. For a signed release build, make a `keystore.properties` with `storeFile`, `storePassword` and `keyAlias`, and run `assembleRelease`. Without that file the release APK is unsigned.

<details>
<summary><b>Where things are in the code</b></summary>

Everything is in [`app/src/main/java/com/vector/agent`](app/src/main/java/com/vector/agent).

| File | Role |
|---|---|
| `Agent.kt` | The loop: look, ask the model, act, repeat |
| `Prompt.kt` | Instructions to the model, and coordinate conversion |
| `History.kt` | Turns past steps into short texts for the model, and keeps its notes |
| `Twins.kt` | Works out which row each of several buttons of the same name belongs to |
| `LoopCheck.kt` | Notices when a task goes round in circles |
| `PageWatch.kt` | Notices what is new on a screen, and when a browser still describes the page it has left |
| `AgentAction.kt` | Reads the model's reply |
| `VlmClient.kt`, `Endpoint.kt` | API requests in both formats |
| `AgentService.kt` | Screenshots, gestures, typing, opening apps |
| `ScreenReader.kt` | Turns the accessibility tree into a numbered list |
| `AppMatch.kt` | Works out which installed app the model means |
| `Risk.kt` | Which steps need your approval, or are yours alone |
| `Untrusted.kt` | Removes hidden text, and spots text that tries to direct the model |
| `ConsentActivity.kt` | The explanation and agreement before anything runs |
| `Overlay.kt`, `OverlayCard.kt`, `CardContent.kt` | The floating card: its window, dragging, and what it shows |
| `HomeScreen.kt`, `SettingsScreen.kt` | The main and settings pages; the matching `Activity` files hold their state |
| `Theme.kt`, `Components.kt` | Colours, type and shared pieces |

</details>

## Licence and credits

The code is under the [MIT licence](LICENSE).

The interface is Jetpack Compose with Material 3 Expressive. Text is set in Google Sans Flex, cut down to the parts Vector uses and shared under the [SIL Open Font License](licenses/GoogleSansFlex-OFL.txt). Icons are Google's Material Symbols (Apache License 2.0).
