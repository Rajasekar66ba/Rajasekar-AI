# RAJASEKAR AI – Android starter project

A native Android (Kotlin + Jetpack Compose) starter for the Hybrid JARVIS personal assistant.

## Included and working in this starter
- Dark JARVIS-inspired Home dashboard
- Five-tab navigation: Home, Chat, Memory, Tools, Profile
- Four AI modes: Bestie, Research, Planner, Writer
- Online chat through a Cloudflare Worker
- Local chat history on the phone (SharedPreferences)
- Android speech recognition launcher and TextToSpeech replies
- Speak-replies setting
- GitHub Actions workflow that builds and uploads a debug APK

## Not implemented yet
The dashboard shows the planned Personal Assistant modules, but these are not full working modules yet: reminders/notifications, calendar integration, finance records, goals, routines, travel itineraries, shopping lists, health logs, file vault, long-term editable memory, encrypted backup, floating overlay, always-on wake word, and advanced offline AI. They should be implemented in later phases.

## Requirements
- Android Studio with JDK 17
- Android SDK Platform 35
- Gradle 8.9-compatible environment (GitHub workflow uses Gradle setup action)
- Android device or emulator with API 26+

## Open locally
1. Extract this ZIP.
2. Open the extracted `RAJASEKAR_AI_GitHub_Project` folder in Android Studio.
3. Let Gradle sync.
4. Run the `app` configuration on a device/emulator.

Without Worker configuration, the app still opens and local chat history works; sending a message returns a setup notice.

## Connect GitHub Actions to Cloudflare Worker
In your GitHub repository:
1. Add repository **Variable** `WORKER_URL` = your deployed Cloudflare Worker URL.
2. Add repository **Secret** `BESTIE_APP_TOKEN` = the same app token configured as the Worker secret `APP_TOKEN`.
3. In Cloudflare Worker settings, add secrets:
   - `APP_TOKEN`
   - `OPENAI_API_KEY`
   Optional variable: `OPENAI_MODEL` (defaults to `gpt-4o-mini`).
4. Push to `main` or run **Actions → Build RAJASEKAR AI APK → Run workflow**.
5. Download the `RAJASEKAR-AI-APK` artifact from the successful workflow run.

The app uses the existing secret name `BESTIE_APP_TOKEN` and package id `com.rajasekar.bestie` to make migration from the earlier Bestie project easier. The launcher label is RAJASEKAR AI.

## Worker deployment
Deploy `worker/index.js` as a Cloudflare Worker. Add the secrets listed above in Worker Settings → Variables and Secrets. Never put `OPENAI_API_KEY` in Android source code or GitHub repository files.

## Important security note
`BESTIE_APP_TOKEN` is embedded into the APK at build time to authenticate to the Worker. A token embedded in a client APK can be extracted by a determined user; it is not a true secret. Use rate limits, usage limits, rotate it if exposed, and consider a stronger per-install authentication design before public distribution.

## Privacy note
Chat history in this starter is stored locally on-device. When online AI is used, the current conversation history is sent to your configured Worker and then to the AI provider for response generation. Do not send sensitive personal information unless you are comfortable with that processing. This starter does not claim that all personal data is encrypted at rest.


## Complete setup (Tamil + English)
See [`COMPLETE_SETUP_TA_EN.md`](COMPLETE_SETUP_TA_EN.md) for the full GitHub, Cloudflare Worker, APK build, Android install, troubleshooting and privacy steps.
