# What Mika can do, in detail

[简体中文](features.md) | English

Tell Mika what you want in one sentence, and it gets it done on your phone. This page has the details behind each item under "What it can do" in the [README](../README.md).

## Saved tasks

- Long-press one of your text messages and choose “Save as task”, then edit its title and instructions. You can also add, edit, or delete tasks in Settings › Data › Saved tasks.
- Tap “＋” beside the composer, open “Saved”, and choose one under “Saved phrases”. It fills the current composer for editing before sending. Existing text requires confirmation before replacement.
- While editing, place the cursor where the text should vary and choose “Add a fill-in field”, then name it (for example, “Contact” or “Time range”). Selected text can also be replaced by a field. Choosing this task asks for those values before filling the composer. Repeated names share one value, with up to 12 distinct fields.
- You can still edit before sending. Cancelling the form or draft replacement leaves the original input untouched. Entered values do not change the saved task and are requested afresh next time.
- Tasks are stored locally, preserving the previous recommended-task list. Existing tasks remain literal until “Add a fill-in field” is used. Saving, filling and selecting tasks do not call a model or execute a task.

## Checklist updates and reuse

- Long-press a text reply from Mika and choose “Save to checklist”. Create a list or select an existing one, review the complete reply, and save it as a new version. Earlier versions remain available. “Saved checklists” is also under “＋” › “Saved”.
- Choose “Add information” to put the current list and your additions into a draft update request. Send it through the existing chat flow, then long-press the complete updated reply and save it to the original checklist. There is no background overwrite or separate model call.
- “Changes and history” keeps the latest 10 versions, showing added/rewritten and removed/replaced nonempty text lines plus the saved source reply. These are text differences, not judgments about which business facts are correct. Manual edits also create versions.
- “Use next” combines your next instruction with the latest checklist in the composer. Existing drafts can be kept or replaced. The latest content can also be copied. Failed writes retain edits, and stale editors cannot overwrite newer versions.
- Up to 30 lists are stored locally with encryption, independently of conversations; titles allow 100 characters and content allows 12000. Deleting a conversation does not delete its lists. Deleting a checklist removes its history as well.

## Reusable multi-step tasks

- Open “＋” › “Saved” › “Multi-step tasks” to create a task with 2–8 named steps. Edit, reorder, duplicate, or delete templates and supply requirements for each run. A running task uses an immutable template snapshot.
- Steps use the existing phone task service in sequence, each in its own conversation. Each receives the run requirements and the previous step’s text result, with instructions to inspect the current screen before acting. Previous clicks are never replayed. Results should retain information needed downstream; attachments and workspace files are not automatically passed between steps in this first version.
- Progress includes each step’s result and conversation, where you can answer questions, take over, or stop. While it runs, you can get back to the progress page from “＋” › “Saved” › “Multi-step tasks”. “Pause after this step” finishes the current step before pausing; continuing retains completed work.
- Only a successful existing outcome judgment advances automatically. Failure, cancellation, an unknown judgment, or process interruption requires review. Inspect the conversation, supply an existing result, or explicitly retry that step. Retries keep prior attempts and use new execution IDs. Potentially completed messages are never automatically resent; model-based judgments cannot guarantee exactly-once actions in external apps.
- Final text results are saved in run history and can be copied or inserted into the composer, protecting existing drafts. Run again with different requirements. Templates and history are encrypted locally; deleting a template retains its run history.
- Limits: 30 templates, 50 runs, 10 attempts per step; titles 100 characters, step instructions 2000, run requirements 4000, and results 12000. At capacity, only the oldest completed run is pruned. Oversized results require editing before continuing. One multi-step task runs at a time, using existing queueing, phone permissions, and model settings.

## Mini apps

- Tell Mika "build me a mini app for tracking expenses" and it makes a small tool you can keep using, with its own data and its own page. Open, create or import them in Settings › Capabilities › Mini apps.
- Looking, tapping and filling in a mini app never calls a model. Mika can also record into it and look things up from the chat (for example "lunch 35" goes into the expense tracker), and what it records can be undone.
- Add data sources (scheduled, web condition, notification) to record things automatically. Every change makes a new version you can go back to; the change log shows who changed what.
- Add one to the home screen or pin it to the floating capsule. Export it as a file to share, without data by default; others can import it and use it. Actions written as scripts need the Linux sandbox and only work on arm64 phones.

## Operates any app without taking over your screen

Any app installed on your phone works, with no per-app integration: Mika looks at the screen, finds buttons, taps and types like a person would. If it can see it, it can operate it.

- Opens apps on a separate background screen and reads, taps, types and scrolls there while you keep using your phone. A small live view in the chat shows what it is doing; you can close it for the current task, leaving a small button at the bottom right that turns orange when Mika needs you.
- When two tasks need the same app, the later one can wait until the other is done with it (up to a few minutes; it shows “Waiting for another task to finish with …”). Two tasks waiting on each other are caught at once instead of hanging.
- Reads long lists and chat histories screen by screen, e.g. "summarize what my group chat talked about today".
- Works even with apps whose UI cannot be read directly (custom-drawn UI, unlabeled controls): Mika reads on-screen text with the text recognition bundled in the APK, and with a vision-capable model it can also find buttons and input fields from screenshots.
- Can share a piece of text straight into an app (to send a message or save a note); Mika still picks the recipient and taps send on that page itself.
- Recognizes the system asking "open with which app", a dual-installed app asking "which one", and one app opening another (e.g. jumping to a payment page). It carries on when it can, and stops to let you act on screen when you need to choose or handle it yourself.
- Things only you should do (logging in, verification codes, payment) trigger a notification asking you to take over: the app moves to your main screen, you finish and hand it back, and Mika re-checks before continuing.
- "Do this on this page …": Mika moves the app open on your screen onto the background screen and carries on from the page you were looking at, freeing your screen. When it is done it asks whether to put the app back on your screen. If the app cannot be moved, Mika opens the same app on the background screen as usual.
- When you open an app yourself and it shows a splash ad, Mika taps "Skip". Turn this on or off in Settings › Capabilities › Phone control › Skip splash ads; it is on by default and uses Mika's accessibility service.
- When a task is done, the apps Mika opened stay in the background on the page where it finished: you find them in recent apps, and the next time Mika opens one it continues from there. They never jump in front of what you are doing. An app that is playing sound or video at that moment is closed; say "keep the music playing" or "close it when you're done" and Mika does that instead.

## Read and write phone data directly

Without opening an app, Mika reads and writes SMS (verification codes included), call logs, contacts, calendar, health data, photos and files, notifications, the clipboard, location, screen time and system settings. It can turn Wi-Fi, Bluetooth, mobile data and Do Not Disturb on or off, manage apps (force stop, clear data, disable, uninstall), send SMS, and record the audio the phone is playing.

- Settings › Phone control › Phone data › "Grant all at once" has the built-in helper grant these permissions in one go. Sending SMS and deleting are done directly; uninstalling and clearing data ask you first.
- A permission that can't be granted doesn't break anything: Mika opens the matching app and works there as before. See [phone data](dev/phone-data.md).

## Built-in browser

- Opens any website in the background and operates the page with real clicks and keyboard input. Pages open in desktop mode by default.
- Reads the page text as well as the data the page itself receives; supports downloads and uploads.
- Logins persist. You can browse yourself from "Browser" (浏览器) in the side drawer, and sites you log into there are available to Mika too.
- Paces itself: consecutive page loads on the same site are spaced out, longer on sites that limit browsing speed. It recognizes anti-bot block pages and hands them to you instead of forcing through.

## Mika's own pages

- Mika can open its Settings, Browser, Memory, Scheduled tasks and other pages for you. It can also open a report, image or PDF from the workspace in Mika's built-in viewer, post a notification, or put a piece of text on the clipboard.
- After you approve it, it can also put a link or search results in your visible browser; for a site that needs a sign-in, it can open the "sign in for Mika" page so you can sign in yourself and then carry on.
- Mika never taps its own UI and cannot change its permissions, model or budget; it only opens the page, and you still do the operating.

## The screen you are looking at

- While you are in another app, a floating Mika capsule at the screen edge shows background task progress, things that need you, and results.
- **Tap the capsule** and an arc of shortcuts opens along the capsule's edge. From top to bottom:
  - "See progress" / "See result": only while a task is running or just finished. Tap it to open that task's card, where you can add a message, stop it or read the result. While a background page is running, or there are new reminders, it becomes "See background page" or "See reminders".
  - "Ask about this screen": tap it to attach the screen you are looking at to the card, add a line such as "how should I reply to this" or "note this down", and send. Long-press it to select a region first, optionally add mosaic, boxes, circles, arrows and text, then attach it; nothing is sent automatically. Long-pressing the camera in the typing card does the same region capture.
  - "Talk": tap to start listening; it sends when you stop talking. Not shown when voice input is off.
  - "Type": opens the card ready for typing.
  - "Saved tasks": lists your saved tasks. Tap one to send it right away; a task with blanks opens a form in the card so you fill them in first.
  - "Hide": turns the capsule off. Turn it back on in Settings › Floating capsule, or from the Quick Settings tile if you have turned on "Available in Quick Settings" and added the tile. An open card also has "Turn off capsule" at the bottom.
- Tap a blank spot in the arc, or where the capsule was, to close it; that tap does not reach the app underneath. While a task is running, Ask about this screen, Talk, Type and Saved tasks start a new chat instead of interrupting that task.
- When something needs you (a confirmation, an answer, taking over, or a quick step on the phone), the capsule turns into an orange one-line reminder. Tap it to go straight to that card, without the arc. When Mika hands the phone to you, the capsule is the bar at the top of the screen, and it does not open the arc either. If any of these happens while the arc is open, the arc closes.
- In Settings › Floating capsule › Capsule shortcuts, drag the middle four shortcuts to reorder them, or swap any of them for New chat, Voice call, Teach Mika, Open Mika or one of your saved tasks. The status shortcut at the top and Hide at the bottom are marked "Shows up on its own" and cannot be swapped or removed. The same page has the "Hold capsule to talk" switch.
- After dragging the capsule to an edge, it fades into a half circle while idle; tap to restore it, and tap again to open the arc. Add the Floating capsule tile in Android Quick Settings to switch it on or off. Settings › Floating capsule has optional fullscreen hiding. The expanded chat preview supports pinch resizing and size/reset buttons. See [capsule controls](dev/capsule-controls.md).

## AI phone calls

- "AI calls" in the side menu opens the calls page with three tabs, "Answer", "Dial" and "History". When a call comes in you can let Mika answer it, or turn on "Answer incoming calls automatically"; under "Dial", say what the call is for and Mika places it on the SIM you choose and talks for you; "History" has the transcript of every call.
- If the other side asks something only you can answer, Mika sends a notification, "The caller is waiting for your answer". Reply in the notification and Mika passes it on.
- The gear at the top right opens "Phone settings": call voice, setup checklist, phone call audio, default outgoing SIM, call summaries and recording, and turning AI calls off.
- Pick the call mode under Settings › Models › Voice › Call mode; in-app voice calls and AI phone calls share it, and phone calls can have their own under Phone settings › Call voice:
  - **Standard** (Recommended): listen → think → speak. The other side's words are transcribed, the chat model works out a reply, and it is spoken back; each reply takes a few seconds. For phone calls, "Listen" needs a provider's recognition model, or a voice pack fast enough for a call (SenseVoice, Dolphin), because the phone's built-in recognition can't hear call audio.
  - **Realtime (advanced)**: one realtime voice model listens and speaks. Faster and can be interrupted any time; only a few services have one. For example, once an OpenAI API key with Realtime access is added under Models, you can pick `gpt-realtime-2.1` directly as the "Realtime model"; the default voice is `marin`. Call audio goes to the service and may incur API usage charges.
- Under "When it answers" on the "Answer" tab there is "Call persona": turn on "Speak with a persona" and Mika speaks as the persona card in use; "What to call you" and "Your details" stay encrypted on this phone, only the details you switch on are given to the model, and only on calls you place yourself. Chinese-language calls only. With a persona on, two more switches: "Prepare lines ahead" (needs the decision service set up) makes a standard outgoing call with a task write the purpose and likely replies while dialing, so the decision service can pick a line to play as soon as the other side finishes; "Stay on topic" makes a standard call respond only to what is clearly said to Mika about this call. Asked seriously whether it is a robot, Mika says truthfully that it is an AI.
- For calls you make often, "Call templates" each save what the call is for, with an optional kind of call (restaurant, hair salon, hotel, …) and a saved number; they stay encrypted on this phone and there are no built-in templates. The "Template" row under the goal on the "Dial" tab creates, picks and manages them: pick one and its task fills in the goal, then adjust it for this call; you can also just ask Mika to call with a template. "Choose from contacts" next to the number opens the system contact picker and needs no contacts permission.
- Once "Answer incoming calls automatically" is on, Mika answers unknown numbers by default (numbers not saved in contacts; Mika needs permission to read contacts). Under "Who AI answers" you can switch to listed numbers only, all calls, or certain kinds of calls.
- No test call is needed first: after the first AI call ends, Mika asks once in a notification whether both sides could hear each other. Answer "No" and auto-answer turns off; try another route under "Phone call audio" and turn it back on.

## Follow up after an AI call

Turn on "Generate call summaries, tasks and message drafts" in the Records group of Phone settings. After an AI call, the selected main model summarizes the available transcript and drafts a short WeChat follow-up in the same request. Calls without a transcript do not trigger generation; small talk, a refusal to be contacted or no useful follow-up may produce no draft.

Open the call record to review, edit, save and copy the draft. It stays encrypted with the call history. This does not find contacts, open WeChat or send messages. Failed summaries can be retried from the call record; existing summaries without a draft offer “Write follow-up message” to compose one locally, without another model request. Review facts and commitments before using a draft.

## Scheduled and conditional tasks

- "Remind me at 9 tomorrow morning", "check the weather every morning and tell me only if it will rain", "do X every Friday".
- Conditions can compare with last time: "tell me when it drops by more than 50" compares with the price from the last time the condition started the task; "tell me every time it rains" speaks up on each rainy day; you can also say "at most once a day".
- Runs at the scheduled time in the original conversation and sends the result back. The scheduled tasks page lets you create, edit, pause, run now or delete, with a preview of the next three occurrences. A daily or weekly plan can use several local times (e.g. `08:00, 12:30, 20:00`) under one identity and pause switch; add, change or remove them with the pickers next to the times, or type them directly. For the first run, pick a date in the calendar and then a time on the wheels. In its original conversation, you can also ask to edit its content, condition, reminder or recurrence.
- Open a scheduled task's menu and select **Run history** to see the times and statuses of its last 10 recorded runs.
- Choose **Copy as new plan** from a plan's menu to reuse its content, condition, and recurrence. The copy starts paused by default and sends results to the same conversation.
- Under **Settings › Notifications**, turn on scheduled task quiet hours and choose start and end times. The window repeats daily in the device's local time and can span midnight. Tasks still run, results go back to the conversation, and scheduled results and reminders appear silently in the notification shade.

## Talk while it works: interrupt or stop anytime

- In the chat and in voice calls, just talk to Mika. What it can answer right away, it answers right away; anything that needs doing (opening an app, looking something up online, operating the phone, sending a message), Mika says so and gets on with it, and you can keep talking about something else meanwhile.
- What Mika is working on shows in the progress bar above the composer: one line when collapsed; expand it to see each step and how long it took, stop it, or open the full details.
- While Mika works, just say it: add to or correct your request, ask how it is going, answer a question Mika asked, or say to stop, and Mika does that. Progress answers come from what is really happening, never guessed. Mika works from your whole sentence as you said it, never reworded, and never starts, answers or stops anything on its own without you asking.
- When Mika needs you, a card shows in the conversation and you handle it right there: tap an option when it asks you to choose, "Allow this once" or "Refuse" when it needs your OK once (for the ones that don't spend money you can also tap "Allow for this task", and the same kind of action on the same target is not asked about again for the rest of the task), or "I’ll handle it" and then "Done" when it needs you on the phone.
- When something is done, the result is written in full in the conversation; when it did not work out, Mika says why and what you can do next.
- One message can start several things. Tasks that operate phone apps each use a background screen; beyond the limit in Settings › Preferences › Task running › "Phone tasks at once" they wait in line and start when the earlier ones finish. Chat and web-only tasks don't count toward the limit.
- When you leave the chat, results and the reasons things did not work out are still written back to the conversation; finishing, failing and needing you also send a notification.
- Choose the model Mika replies with under "Settings › Models › Voice › Call mode", in "Think"; chat and calls both follow it. Under "Model source" pick Own model, Use Main model or Use Light model; without a light model it uses the main model. An own model can have "Backup models" that take over in order if the primary fails; with the main or light model, turn on "Use failover chain too" to use the fallbacks set for it in Models.
- Tap "＋" in a chat: "Change model" picks a main model just for this chat, and "Thinking effort" sets its effort (only when the current main model has levels). It applies to the next task in this chat; a running task keeps its model.
- Typing in the full details of one thing adds to that thing directly: Mika reads it before its next step.
- Every step in the details can be opened to see exactly what it tapped or typed and how that turned out.
- "View process" works while Mika is still at it; new steps keep arriving as it goes.
- Long-press a message sent while Mika is working to withdraw or edit it before the model picks it up. Editing restores its quote too and is available when the composer has no draft; a message that carries a screen or text selected on a web page cannot be edited.
- When you press stop, Mika adds a short wrap-up: what it did, what it saw, how many times it sent something, and what is left. Say "continue" next time and it knows where to pick up.

## Hold to talk

- When you are not typing, hold the chat input to speak. When you let go the words land in the input for you to edit; nothing is sent by itself. While a task runs, sending it adds to the task. To send right away, slide up into the "Listening" card; when it turns green and says "Let go to send", let go and the words are sent together with anything already in the input. Slide further up past the card until it says "Let go to cancel" and let go to throw that take away.
- In other apps, long-press the floating capsule to speak and let go to send it straight to Mika (it adds to a running task, or answers when Mika is asking you). Let go on "Edit" to open the card with the words in its input. If you do not want hold-to-talk, turn off "Hold capsule to talk" in Settings › Floating capsule › Capsule shortcuts; holding the capsule then does nothing, and Talk in the arc still works.
- By default it uses the phone's built-in speech recognition, which shows words as you speak and costs nothing. If the phone has none, or it is not accurate enough, pick a provider's speech model under Settings › Models › Voice › Voice input. On the same page you can also download an offline voice pack, which turns speech into text without a network and keeps your voice on the phone. See [models and sign-in](models.en.md#speech-to-text).

## Read replies aloud

- Under Settings › Models › Voice › Read replies aloud, turn on "Allow Mika to speak" and pick the model and voice; then turn on "Read every answer aloud" and Mika reads each answer once it is written. Auto-read is off by default.

## Ask / Autonomous

- The default is **Ask**: only spending money (orders and payments that actually charge you), placing calls, and uninstalling or clearing app data are confirmed with you first; sending messages and SMS, submitting and deleting are done directly. You can switch to **Autonomous**, which does not ask even before paying. See [Ask and Autonomous](modes.en.md).

## Memory

- Remembers facts, preferences and ways of doing things that you state explicitly (ways of doing things need your approval). You can view, edit and delete them. It only learns from what you yourself say, and never stores passwords, verification codes, card numbers and the like. Memory is stored encrypted on the phone.

## Appearance

- Settings › Preferences › Language & appearance lets you follow the system or always use light or dark, change the accent color and pick a background image from your photos. You can also replace the Logo with your own picture: the floating capsule and the logo inside the app change, the home-screen icon does not.

## Pause Mika

- When you want Mika fully stopped for a while, tap "Pause Mika" on the Settings home page, then "Pause". Pausing stops every running and queued task, skips plans that come due, and turns away new tasks from chat, computers and message channels. It also turns off Mika's accessibility service and wireless debugging and stops the phone helper. Nothing is uninstalled or deleted and the wireless-debugging pairing stays saved; tapping "Resume" on the same page reconnects with it.

## Use it from WeChat, Telegram, Discord or Slack

- Under Settings › Capabilities › Messaging channels you can connect WeChat, Telegram, Discord or Slack, message Mika from any device and run tasks remotely; it does the work on the phone and sends text and image results back.
- Each channel connects directly with your own account or bot, with no shared relay server. By default only private chats from your paired account are accepted; Telegram, Discord and Slack can be opened up to groups step by step from the channel page (other people can chat, but can't use your phone unless you allow it).
- WeChat links by QR code; Telegram, Discord and Slack use a bot you create yourself, paired in a private chat after you enter its token. See [Messaging channels](channels.en.md) for each channel's setup.

## Read notifications: flag the ones worth a look

- Turn it on under Settings › Capabilities › Read notifications. Mika reads notifications from the apps you pick, sends them to the model you confirmed (the light model if you have one), and shows the few worth a look on the floating capsule. Tap them and they become one message from Mika in a conversation; just reply with the one you want handled. Off by default; it needs notification access (Mika's phone helper can grant it for you).
- Each app has one check: read or not. Checked apps are read and gathered from. The first time you turn it on, your default SMS app is picked for you, and apps that then post message notifications (recognised by Android's notification category and messaging style) are checked too, until you change the list yourself.
- "Tasks can ask about notifications" is on by default: Mika keeps the notification text from the chosen apps encrypted on the phone for up to 2 days and builds daily, weekly and monthly digests, so a task can ask "who messaged me today?". "Add today's messages to tasks automatically" is off by default; when on, each task you start gets today's and yesterday's digest and what Mika has noticed about you. Sensitive inferences (health, finances, religion, politics, sexuality, whether a contact is your partner) are not kept by default. Review and delete topics, contacts and digests under "What Mika has gathered".
- There is a daily token limit. Mika never speaks up unasked or replies for you. Turning it off stops reading and sending and deletes unhandled notifications and stored notification text; notification access itself stays until you revoke it in system settings.

## Model groups

- Put several models, from different providers if you like, into a group and pick the group like a single model for the main, vision or light role. Create one under Settings › Model › Model groups: give it a name, pick a strategy, add members and order them.
- The default strategy, "Switch in order", uses the next member only when the previous one fails (rate limits, errors, failed sign-in and so on); the same request is never sent to several providers in parallel. You can also pick "Rotate by conversation" or "Fastest recently". "Keep one model per conversation" is on by default, switching only on failure to avoid changing the prompt prefix.
- A main-model group can only hold models that can call tools; a vision group needs at least one model that can see images. If a member fails, that request (screenshots included) may go to another provider in the group. See [Models and sign-in](models.en.md#model-groups).

## Export a conversation

- In a chat, tap "⋯" at the top right, or long-press a conversation in the side panel, and choose "Export conversation". Tick the messages you want and choose Markdown, JSON, HTML or PDF (PDF opens Android's print screen; choose "Save as PDF" there).
- Choose whether to include tool steps, attachments, screenshots, times and model names. Secrets are always hidden, and you can also turn on "Also hide phone numbers, emails and paths". With attachments or screenshots the export is a zip. You can preview before exporting and save the file wherever you choose.

## Faster and steadier on familiar apps and websites

Even without any instructions, Mika can get things done by looking at the screen. For some apps and websites there is extra usage knowledge (where things are, common ways to do things, what to watch out for), which Mika looks up automatically when it needs it, so it takes fewer wrong turns. For example, in a chat app it already knows how to find a contact and scroll through chat history; on a job site it knows how to filter jobs and greet recruiters. There are also general how-to skills for a few kinds of tasks.

The apps and websites that already have usage knowledge are listed in the collapsed section under "What it can do" in the [README](../README.md) (anything not listed still works). The knowledge keeps growing and anyone can add to it: it is plain text under [`core/src/main/resources/knowledge/`](../core/src/main/resources/knowledge/) and [`core/src/main/resources/skills/`](../core/src/main/resources/skills/). [Contributions welcome](../.github/CONTRIBUTING.md).

## Skills

- A skill is Mika's write-up of how to do a kind of job. Under Settings › Capabilities › Skills you can view, enable or pause, edit the full text, share (as text or zip), restore the previous version and delete; skills that came from a source can check for updates.
- With "Learn from past tasks (skills and app notes)" on, Mika turns jobs it finished into new skill drafts under "To review"; once you accept one it goes on trial. A way of working you ask Mika to write down is saved as a skill too.
- Get skills › Import a skill: paste a GitHub link (owner/repo works too), a link to a SKILL.md or zip file, or the full text of a skill, or pick a local file or folder; it goes straight to trial. Skill market lets you pick skills from the "Skill source" you set.

## Plugins and environment variables

- Under Settings › Advanced › Extensions › Plugins, tap "Install plugin" and pick a plugin zip to add skills Mika can read. Each plugin can be enabled or disabled on its own, and you can see its skills and permissions; uninstalling a plugin leaves conversations and memory alone.
- A plugin that only brings skills is just text and cannot read your data. Some plugins also bring script tools or rewrite the system prompt: those scripts run on the phone as Mika (not inside the Linux sandbox), so they can read your conversations, memory and model keys, and change Mika's data and settings. For those, a dialog after installing says what the plugin can do and points this out, so only install ones you trust.
- Settings › Advanced › Plugins › Environment variables stores name = value pairs, such as an API key a plugin needs; plugin scripts and prompt hooks receive them when they run. Values are hidden on screen by default.

## Batch jobs

- Batch work (e.g. greeting or applying one by one) starts right away without asking you to confirm the list first. It waits a random interval between items, and stops and tells you when the site itself says you have hit a limit.

## Everything is traceable

- Answers list their sources (pages read, screenshots), and every task has a step-by-step record you can review.
- Each task ends with a one-line summary: total time, model round trips, tokens used, and time to first feedback. "Token usage" (Token 用量) in Settings breaks usage down by day, provider and model.

## Linux sandbox

- Each conversation gets a workspace that can run Python, Node and shell commands, process files you send, and save results to your phone's Download/Mika folder.
- To share PDFs, documents, audio clips, images or other files, select Mika in the Android share sheet. The files appear in a chat draft where you can add a message before sending. You can share up to 9 files at a time, up to 200 MiB each.
- Settings › Capabilities › Files collects attachments and exported files from all conversations. Filter by name, conversation, source and file type, then open, share or add a file to a conversation's draft. File types are determined by extension: images, PDFs, audio, video and other files. Select several files to add them to one conversation's draft at once, or share them to another app together. It opens filtered to the current conversation. The file library does not back up files; when the original is deleted or access is lost, it shows as unavailable.
- Long-press a conversation and choose "Terminal", or open Settings › Advanced › "Files & computing environment" tap a workspace row and choose "Open terminal", to run commands yourself in that conversation's workspace. It uses the same workspace and network setting as Mika's scripts; Mika cannot see what is in the terminal, and terminal commands do not go into the conversation or run records.
- Online by default; turn off "Allow scripts to go online" (允许脚本联网) under Settings › Advanced › "Files & computing environment" (文件与计算环境) if you don't need it. arm64 devices only; on other devices the app installs normally and the sandbox shows "not supported on this device".
- When it is online these commands also use **Settings › Advanced › Network proxy** (the same proxy Mika uses for model calls, updates and the in-app browser; see [Models and sign-in](models.en.md#network-proxy)).
- The same page shows how much space the sandbox uses and lets you clear a conversation's workspace files; conversations with a running task are skipped.

## AI tools on your computer can use it (CLI / MCP)

Computer AI tools can use **CLI + Skill or MCP** to hand Mika tasks, check progress and get results. Normally choose one; you don't need both, though you can use both to connect different clients. Both require the phone APK and use the same phone task service. For how to choose and connect, see [Use Mika from a computer](computer.en.md).

- **CLI + Skill** suits computer agents that support Skills and can run commands. The Skill includes its own CLI script, so you do not need a separate global CLI installation or MCP configuration. For terminal or script use alone, install just the CLI. See the [computer CLI / Skill guide](computer-install.en.md) for installation, updates and removal.
- **MCP** offers a quick USB connection (ADB forwarding with token authentication) direct Wi-Fi / private-network access, which must be enabled separately on the phone, and access from outside through a self-hosted remote gateway; see the [computer access guide](mcp.en.md). Confirmations such as payments still have to be handled on the phone.

### Let an AI agent on your computer install Mika

Connect the phone to your computer with a USB cable, turn on USB debugging on the phone (don't change other switches in Developer options unless the agent asks you to: some can erase the phone), and send this sentence to an AI agent on the computer that can run commands:

```
Follow https://github.com/wangzan101/Mika/blob/main/docs/install-with-agent.en.md to install Mika on the Android phone connected over USB.
```

It checks the phone, downloads and installs Mika, turns on the permissions it needs, and stops to tell you whenever something needs a tap on the phone. You enter your API key in Mika yourself; it never goes through the agent. If you also ask for computer access, the agent configures the access method you choose. The steps are in [Installing Mika with an AI agent](install-with-agent.en.md).

## Requirements

| Item | Requirement |
|---|---|
| Install, chat, web and sandbox tasks | Android 10 or later (sandbox requires arm64) |
| Phone app control | Android 12 or later; background work may affect main-screen focus on Android 12–13 |
| Recommended | Android 14 or later: the background screen has its own focus, so it does not interfere with your typing on the main screen; running tasks from different conversations at the same time also needs it |
| Linux sandbox | arm64 devices only; on other devices the app installs normally and the sandbox shows "not supported on this device" |
| Model | A model that supports tool calling, configured through a provider API, a local service or account sign-in; see [Models and sign-in](models.en.md) |

Phone app control needs wireless debugging paired once in the "Set up phone control" (设置手机操作) wizard (or the phone helper started from a computer over USB); every step is in the [phone control setup guide](setup-guide.en.md). You don't need to turn on accessibility by hand: once pairing succeeds, Mika turns it on by itself. For apps installed from GitHub rather than an app store, Android often blocks turning accessibility on manually ("Restricted setting"), and letting Mika do it avoids that.

## Try it

At the top of an empty conversation is a nebula of the apps you use; as the light moves to an app, the line under the greeting changes to an example for it. Tap the example or an icon in the nebula to put that sentence in the input, edit it and send. When you start typing, the nebula dims and pauses and the example steps aside, and nothing else shows above the input; they come back as soon as the keyboard closes. Or try something like:

- "Summarize what my WeChat group talked about today"
- "Open Xiaohongshu and summarize what this creator posted recently"
- "Set alarms for 9:40, 9:50 and 10:00 tomorrow morning"
- "Check the weather at 8 every morning and tell me only if it will rain"

## FAQ

The FAQ now has its own page: [FAQ](faq.en.md). For phone control, see [Troubleshooting](setup-guide.en.md#troubleshooting) in the setup guide.
