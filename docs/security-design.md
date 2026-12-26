# Security design

Vector can see and control the screen, so it is built to do only what you approved, where you can see it.

| Risk | What Vector does |
|---|---|
| Use without consent | Nothing runs until you agree to a screen naming the address your screen is sent to. A new address needs a new agreement. |
| Watching other apps | The service asks Android for no events between tasks, and tasks start only from the button in the app. |
| Approving one thing and getting another | Just before a touch, Vector looks again at what is there. If something has moved, appeared on top or been renamed, or, where money is involved, an amount on the page has changed, it touches nothing. The card shows the whole text or address, and **Allow** comes only after you have scrolled to the end. |
| Ways around the approval question | Typing goes only into text fields, and a swipe too short to be one is refused. Addresses typed into a browser follow the same rule as links. |
| The model granting itself access | It can't touch Android's permission and install prompts, screens Android hides, or Vector's own screens. Steps labelled Install, Allow, Play Protect and similar always ask, even with approvals off. |
| Text on screen giving the model orders | The prompt says screen text is never an instruction, and that text can't imitate the prompt's structure. Risky steps still need you. |
| Passwords and cards | Password fields are blanked in screenshots and never typed into. Text with a valid card number in it isn't typed, and isn't passed on if you give it as an answer. |
| Apps that forbid screenshots, such as banks | Nothing about such a screen is sent, not even when it fills half of a split screen or something floats over it. You do that step yourself. |
| Someone else holding the phone | When the phone locks, the card goes away and the task waits. Nothing is looked at, sent or touched until someone unlocks the phone and taps **Continue**. A question keeps the screen on for two minutes at most, and then your own screen timeout applies. |
| Other apps misusing Vector | Vector's pages ignore touches made through an overlay, ordinary apps can't draw over the floating card, and approval buttons are closed to other apps' automation (Android 14 and later). The API key is never readable as text on screen. |
| Data in transit and at rest | https is required outside your own network, redirects aren't followed, the API key is encrypted with Android's keystore, and settings aren't backed up. |
| Hidden behaviour | Internet is the only permission it asks for. (AndroidX adds an internal one that gives no access to anything.) The only library code is Kotlin's and Google's AndroidX, for the interface. No obfuscation, and it doesn't claim to be an accessibility tool. |

## What it can't protect you from

- Risky buttons are recognised by their English names, and by the model flagging its own steps. A button in another language, or an icon without a label, can be missed.
- Another app that you have given full accessibility control can cover or press Vector's card.
- Whoever runs the API you connect can see your screen during a task.
