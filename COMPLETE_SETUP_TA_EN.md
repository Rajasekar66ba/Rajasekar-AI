# RAJASEKAR AI – Complete Setup Guide (Tamil + English)

இந்த guide, ZIP project-ஐ GitHub-ல் upload செய்து Cloudflare Worker connect செய்து Android APK build செய்வதற்கான முழு setup.

## Before starting

தேவையான accounts:
1. GitHub account – project source + APK build.
2. Cloudflare account – Worker backend.
3. OpenAI API account – API key and API billing/usage limits.
4. Android phone – APK install and testing.

**Important:** ChatGPT subscription and OpenAI API billing are separate. API usage may cost money. Set an API budget/usage limit before testing.

---

## PART A – GitHub repository setup

### A1. Download and extract
1. Download `RAJASEKAR_AI_GitHub_Project.zip`.
2. Extract it on your computer.
3. Open the extracted `RAJASEKAR_AI_GitHub_Project` folder.
4. Confirm these are visible at the top level:
   - `settings.gradle.kts`
   - `build.gradle.kts`
   - `gradle.properties`
   - `app/`
   - `worker/`
   - `.github/`

Do not upload the ZIP file inside the repository. Upload the extracted files and folders.

### A2. Upload to your existing repository
1. Open your GitHub repository: `https://github.com/Rajasekar66ba/Bestie`
2. If you want to preserve your old project, create a branch first (Repository → branch selector → create branch). Do not delete old files until you have a backup.
3. Choose **Add file → Upload files**.
4. Upload the contents of the extracted project folder, including the hidden `.github` folder.
5. Commit to `main` only if you intend to replace/update the current main project. Otherwise commit to a new branch and review it first.

**Folder structure matters.** `.github/workflows/android.yml` must remain exactly at that path. `worker/index.js` must remain inside `worker/`.

### A3. Add GitHub Actions values
In repository:
**Settings → Secrets and variables → Actions**

Under **Variables**, add:
- Name: `WORKER_URL`
- Value: your deployed Worker URL, e.g. `https://rajasekar-ai-api.<your-subdomain>.workers.dev`

Under **Secrets**, add:
- Name: `BESTIE_APP_TOKEN`
- Value: the exact same random token you will set as Cloudflare Worker secret `APP_TOKEN`.

Do not paste your OpenAI API key into this GitHub variable or Android code.

---

## PART B – Create and deploy Cloudflare Worker

### B1. Create Worker
1. Sign in at `https://dash.cloudflare.com/`.
2. Open **Workers & Pages**.
3. Choose **Create application** → **Create Worker**.
4. Give it a name such as `rajasekar-ai-api`.
5. Deploy the starter Worker if Cloudflare asks.
6. Open the Worker → **Edit code**.
7. Replace the editor content with the complete contents of this project's `worker/index.js`.
8. Save and deploy.
9. Copy the Worker URL shown by Cloudflare. It normally ends in `.workers.dev`.

### B2. Add Worker secrets
Open the Worker → **Settings** → **Variables and Secrets** (the exact label may vary).

Add these as **Secrets**, not plain text variables:
- `OPENAI_API_KEY` = your OpenAI API key.
- `APP_TOKEN` = a long random app token you create.

Optional plain-text variable:
- `OPENAI_MODEL` = `gpt-4o-mini`

Save changes and redeploy if Cloudflare requests it.

**Token matching rule:** `APP_TOKEN` in Cloudflare must exactly match `BESTIE_APP_TOKEN` in GitHub Actions. Do not include extra spaces.

### B3. Create a strong app token
Create a long random value (at least 32 random characters). Do not use your name, phone number, date of birth, or an easy password. Store it in a password manager. If you lose it, create a new token and update both Cloudflare and GitHub.

**Security warning:** This starter embeds the app token into the APK at build time. A determined person can extract a token from an APK. This is acceptable only for a private personal test with strict Worker rate limits and usage monitoring; it is not a production-grade authentication design for public distribution. Never embed the OpenAI API key in the APK.

### B4. Test Worker deployment
The Worker expects:
- HTTP method: `POST`
- Header: `Authorization: Bearer <APP_TOKEN>`
- JSON body containing `mode` and `messages`.

If the token or OpenAI key is missing, the Worker returns an error. The app should show a readable error instead of a reply.

---

## PART C – Build APK with GitHub Actions

1. Return to the GitHub repository.
2. Open **Actions**.
3. Select **Build RAJASEKAR AI APK**.
4. Select **Run workflow** → branch `main` → **Run workflow**.
5. Open the newest workflow run.
6. Wait for all steps to show green check marks.
7. At the bottom, under **Artifacts**, download `RAJASEKAR-AI-APK`.
8. Extract the downloaded artifact ZIP. Inside it is `app-debug.apk`.

If the workflow fails:
- Open the failed run.
- Tap the failed red step.
- Copy the first actual error and share the screenshot/log. Do not share API keys or tokens.

---

## PART D – Install APK on Android

1. Download `app-debug.apk` to your Android phone.
2. Open the APK.
3. If Android asks, allow **Install unknown apps** for the browser or file manager you used.
4. Install RAJASEKAR AI.
5. Open the app.
6. Allow microphone permission only when you want to use voice input.
7. Test typed chat first.
8. Test microphone and spoken replies next.

If Android says the app cannot be installed because of a signature conflict, uninstall the older app first (this may remove its local data). Back up anything important before uninstalling. The application ID is `com.rajasekar.bestie`; matching package ID alone does not guarantee update compatibility if signing keys differ.

---

## PART E – First test checklist

Test in this order:
1. App opens without crashing.
2. Home / Chat / Memory / Tools / Profile navigation works.
3. Type a short message in Bestie mode.
4. Worker returns an AI response.
5. Switch to Research, Planner and Writer and test each.
6. Restart app and check local chat history.
7. Test microphone permission and speech recognition.
8. Turn on Speak replies and test TextToSpeech.
9. Turn off internet: local screens and saved chat should still open; online AI will not respond.

---

## What this starter currently does and does not do

### Included in this ZIP
- Native Android Kotlin + Jetpack Compose starter.
- JARVIS-inspired dashboard.
- Five navigation tabs.
- Four AI chat modes.
- Cloudflare Worker → OpenAI chat connection.
- Local chat history.
- Android speech recognition launch and TextToSpeech replies.
- GitHub Actions debug APK workflow.

### Not complete yet (do not assume these buttons are fully functional)
- Actual reminder scheduling and notification delivery.
- Calendar integration.
- Finance database and reports.
- Goals, habits and daily routines.
- Travel itinerary storage.
- Shopping list persistence.
- Health tracking.
- File vault and document understanding.
- Editable long-term personal memory.
- Encrypted local database / encrypted backup.
- Floating overlay assistant.
- Always-on wake word.
- Full offline AI model.

These are the next development phases. The current project is a starter app, not the finished Complete Plus product.

## Troubleshooting

**App says “Online AI is not configured yet”**
- Check GitHub variable `WORKER_URL`.
- Check GitHub secret `BESTIE_APP_TOKEN`.
- Re-run GitHub Actions after adding/changing them.

**Worker returns 401 Unauthorized**
- Cloudflare `APP_TOKEN` and GitHub `BESTIE_APP_TOKEN` do not match exactly.
- Update both, then rebuild APK.

**Worker returns 500 / missing key**
- Add `OPENAI_API_KEY` as a Worker secret.
- Confirm the secret name is exactly `OPENAI_API_KEY`.

**Worker returns OpenAI billing / quota error**
- Check API account billing, project key and usage limits. ChatGPT plan does not include API credits automatically.

**GitHub Actions fails**
- Open the failing step and share the error log screenshot. Hide tokens and API keys first.

**APK installs but chat cannot connect**
- Check internet connection, Worker URL, token match, Worker deployment and OpenAI API usage.

---

## Privacy and safety

- Chat history in this starter is stored locally in app preferences; it is not yet an encrypted database.
- When online chat is used, recent conversation messages are sent from the phone to your Cloudflare Worker and then to OpenAI to generate the reply.
- Do not send passwords, bank credentials, OTPs, or highly sensitive personal information.
- Never share `OPENAI_API_KEY`, `APP_TOKEN`, or `BESTIE_APP_TOKEN` in screenshots, public GitHub commits, or chat messages.
- If a key/token is exposed, rotate it immediately.
