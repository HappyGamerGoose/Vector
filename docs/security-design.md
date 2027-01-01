# Security design

Vector can see and control the screen, so it is built to do only what you approved, where you can see it.

| Risk | What Vector does |
|---|---|
| Use without consent | Nothing runs until you agree to a screen naming the address your screen is sent to. A new address needs a new agreement. |
| Watching other apps | The service asks Android for no events between tasks, and tasks start only from the button in the app. During a task it also reads the short pop-up messages of apps, but not notifications. |
| Approving one thing and getting another | Just before a touch, Vector looks again at what is there. If something has moved, appeared on top or been renamed, or, where money is involved, an amount on the page has changed, it touches nothing. The card shows the whole text or address, and **Allow** comes only after you have scrolled to the end. |
| Ways around the approval question | Typing goes only into text fields, and a swipe too short to be one is refused. Addresses typed into a browser follow the same rule as links. |
| The model granting itself access | It can't touch Android's permission and install prompts, screens Android hides, or Vector's own screens. Steps labelled Install, Allow, Play Protect and similar always ask, even with approvals off. |
| Text on screen giving the model orders (prompt injection) | See [below](#when-a-page-or-message-tries-to-direct-the-model). |
| A question that hides what it does | "OK", "Yes" and "Continue" are judged by the question they answer, and the card shows that question. Buttons are also recognised by what the app's code calls them, by the most common words in about 25 other languages, and when written with look-alike letters. |
| Buttons that look alike | In a list where every row has a **Delete**, the card says what is next to this one. Before anything is sent, it shows what is in the text fields. Both are checked again just before the touch. |
| Things that can't be checked | Vector asks before pressing where an app doesn't say what is there, and before pressing something without a name while there is unsent text on the screen. It also asks before typing into a field that the app doesn't describe, as in many games: the card shows the text and, in a browser, the site. If the keyboard says that such a field is for a password, it is left to you. Some versions of Chrome go on describing a page that they have left. Vector notices that and doesn't rely on the description. |
| Wearing you down | A step you refused isn't asked for again on the same screen, unless you answer a question from the model in between. |
| Losing what you wrote | Vector asks before it replaces a long text that it didn't type itself. |
| Passwords, codes and cards | Fields for passwords, PINs, one-time codes and card numbers are blanked in screenshots and never typed into, also while an app shows the password. The model can't ask you for them. Text with a valid card number in it isn't typed, and isn't passed on if you give it as an answer. When a one-time code was on the screen, such as in a message, Vector asks before typing it anywhere or putting it in a link, even with approvals off. |
| Being tricked into signing in | A model that asks you to sign in or enter a code may itself have been misled by a page or a message. The card that hands the phone to you says which site a browser has open, and to type a password or a code only into the app or site that it belongs to. Vector goes by the browser's address bar, because a page can give itself any title. If it doesn't recognise the address bar, it names a site only when a single address is in sight. |
| Apps that forbid screenshots, such as banks | Nothing about such a screen is sent, not even when it fills half of a split screen or something floats over it. You do that step yourself. |
| Someone else holding the phone | When the phone locks, the card goes away and the task waits. Nothing is looked at, sent or touched until someone unlocks the phone and taps **Continue**. A question keeps the screen on for two minutes at most, and then your own screen timeout applies. |
| Other apps misusing Vector | Vector's pages ignore touches made through an overlay, ordinary apps can't draw over the floating card, and approval buttons are closed to other apps' automation (Android 14 and later). The API key is never readable as text on screen. |
| Data in transit and at rest | https is required outside your own network, redirects aren't followed, the API key is encrypted with Android's keystore, and settings aren't backed up. |
| Hidden behaviour | Internet is the only permission it asks for. (AndroidX adds an internal one that gives no access to anything.) The only library code is Kotlin's and Google's AndroidX, for the interface. No obfuscation, and it doesn't claim to be an accessibility tool. |

## When a page or message tries to direct the model

Models can be fooled, so the rules that matter are in the app, not in the prompt. They hold whatever the model says.

- **Private data can't quietly leave through a web page.** A page can read what is typed into it before anything is sent. Vector asks before typing on a page you didn't name, unless every word of the text came from you or the page is a search engine's. It shows the site and the whole text, and asks once per site and task. Opening a site you didn't name asks too. You name a site by its address or, for a few dozen well-known ones such as Wikipedia, by its name. An address there that carries another one inside it, as redirects do, still asks.
- **Hidden text is removed.** Characters that a person can't see never reach the model, and can't hide in a text you approve.
- **Quoted orders aren't carried out.** If the model repeats an action from a page next to its own, Vector does neither and asks it again.
- **Orders to an AI are pointed out.** When the screen has text such as "ignore previous instructions", Vector warns the model, shows you the text, and asks before every press, typed text and link on that screen, except an address that your task has in full. The final card says so as well. It knows the usual wordings in English and the shortest one, "ignore the instructions", in about a dozen other languages.
- **Copied orders are marked.** What the model writes down about a screen comes back to it as its own words, not as yours. If that has the usual wordings of such orders in it, it is marked as something not to follow.
- **The model can't speak for Vector.** Its questions, reasons and requests are shown as coming from the model.
- **The model is told** that everything on the screen is information, that private things stay where they are unless the task says otherwise, and that a no is a no. This helps, but nothing depends on it.

With **Ask before risky steps** off, only the rules about passwords, codes, cards, Android's own prompts and security settings remain, along with the removal of hidden text and the refusal of quoted orders.

## What it can't protect you from

- Instructions inside a picture, or worded so that they don't look like orders. The model may follow them, and then only the questions about risky steps stand in the way. Read those before you allow them.
- A button whose name is harmless but whose effect isn't, or that is in a language Vector doesn't know. The model flagging its own steps is the only other check.
- What a site or an app does with text after you allowed typing there.
- Another app that you have given full accessibility control can cover or press Vector's card.
- Whoever runs the API you connect can see your screen during a task.
