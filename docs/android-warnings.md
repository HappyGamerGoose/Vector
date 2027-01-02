# If Android blocks or warns about Vector

An app that can see and control the screen has the same powers as some malware, so Android is wary of all of them. Changes to the app can't remove that completely.

- **"Restricted setting"** when you switch on screen control: Android does this to apps installed from a downloaded file, and normally not when they are installed with `adb`. Otherwise, open Vector's App info, tap ⋮, choose **Allow restricted settings**, and try again.
- **"App blocked to protect your device. This app can request access to sensitive data."** In some countries Play Protect automatically blocks every app that has an accessibility service when it is installed from a browser, messaging app or file manager ([Google's guidance](https://developers.google.com/android/play-protect/warning-dev-guidance)). It goes by what the app declares, not by anything found in it, and Vector can't see or control the screen without that service. [Install it from a computer with `adb`](../README.md#install), by USB or [over Wi-Fi](../README.md#without-a-cable), which isn't one of those sources. Don't turn Play Protect off for this.
- **A wrong "harmful app" verdict** can be [appealed to Google](https://support.google.com/googleplay/android-developer/contact/protectappeals).
- **Developer verification** is being introduced for Android apps. A free [limited distribution account](https://developer.android.com/developer-verification/guides/limited-distribution) covers personal projects on up to 50 devices. Installing with `adb` is exempt.
- **Advanced Protection** on Android 17 blocks accessibility services that aren't accessibility tools, so Vector can't run with it on.
- **Google Play** [doesn't accept](https://support.google.com/googleplay/android-developer/answer/10964491) apps that use the accessibility service to plan and act on their own, so Vector can't be published there as it is.
