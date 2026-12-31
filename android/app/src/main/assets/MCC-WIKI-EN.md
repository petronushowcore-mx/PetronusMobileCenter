# Petronus Mobile Center user guide

The separate Termux service splits this file into pages under ~/mcc/wiki and writes wiki-index.json when a connected help service first needs it. A new source digest triggers a rebuild and moves old pages to ~/mcc/trash/wiki-<time>/. Page markers and second-level headings identify topics. Use the ASCII hyphen in headings.

<!-- page: about.md | Petronus Mobile Center -->
Capture tasks and ideas on your phone, sort tasks by priority, hand work to configured agents and review their replies. The Android app also contains self-contained projects. For example, open Sport to log a workout without a desktop connection. The app service and startup depend on the startup switch.

This edition accepts English input. It includes local resources and adapters. Command examples describe a compatible, separately installed MCC environment in Termux. Desktop exchange, cloud services and model files require additional configuration. Some commands may be unavailable in your environment.

## Programs and language

Tap **+** in the menu and select a program. The download includes only missing files. Keep the app open while it downloads. After installation, open the program from the menu, even offline. To free space, return home and use **+** to remove a program. This keeps your records and the files required by other programs. Add it again whenever you need it.

English is the default. To use an existing matching language ZIP, open **Settings → Language → Import language pack** and select it. You can switch back to English without a connection. Changing the language leaves stored records and command formats unchanged.

## Version

Android 0.8.39 (56). Open Settings to check the installed version. For a separate Termux installation use `bash ~/mcc/mcc-exec.sh version` and `bash ~/mcc/mcc-capture.sh --version`. The command reference describes the 3.1.19 series, including mcc_capture 1.11.4, mcc_voice 3.1.19, mcc_exec 1.4.1 and mcc_card 1.2.0. Confirm the bridge version on both sides before enabling it.

## Changes in 3.1.12-3.1.19

- 3.1.12 through 3.1.14 fixed coverage checks for append cards with an empty task list, preserved the supplied call kind and refreshed packaged help and vocabulary files.
- 3.1.15 added the log archive and app cleanup controls. Check the build number as well as the version label when comparing older applications.
- 3.1.16 made trash_period.json the common source of retention settings for the app, server and bridge. Each automatic cleanup action has its own setting.
- 3.1.17 restricted access to idea data, including capture and notes, from MCP and exports. Log transfer requires an explicit action in the app.
- 3.1.18 updated the release identifier and file checksums.
- 3.1.19 lets you answer a plan question from its notification. Expand the notification to see all available actions.
- Later revisions protect the input journal under ~/mcc/journal and distinguish restoring a record from merely dismissing its notification. Review the result after a restore.

## Changes in 3.1.11

- A recording produces one task card with its introduction, subtasks and completion criteria.
- Append to a task by number or title. Review the proposed revision before applying it. Revision history includes SHA-256 digests and an undo path.
- For speech without a call to an agent, choose what to do with the recording. Notes stay on the phone.
- Inspect errors in ~/mcc/errors/errors.jsonl and review a record's history. A watcher supplements the immediate error log.
- Models share a numbered list with local GGUF imports, search, licence details and a separate helper slot on port 8082.
- For cloud assistance the app holds the key. The server supplies a prompt with card-prompt and checks the response with card-ingest.
- File organisation starts with a plan. The file manager performs accepted changes. Help supports a read-only walk of the app map.
- A Ledger receipt without an outcome is NOT_COMMITTED. A missing fingerprint results in UNVERIFIED.

## Changes in 3.1.10

- Tasks can be removed from a list or from task details and restored from Trash.
- Agent roles and handoff templates come from the agent registry. A recording can contain up to 20 actions. Larger requests are flagged for review rather than silently truncated.
- Help can answer from the local guide. Context carries pinned and recent items across model changes.

## Principles

A model can suggest actions. The user decides which to accept. Local records normally pass through Trash, where the default retention period is 21 days. Permanent cleanup cannot be undone. Verify the journal with `bash ~/mcc/mcc-journal.sh verify`. A task waiting for the user has status waiting_user. Keep credentials, including ~/mcc/gh_token, out of help questions and reports.

<!-- page: install.md | Installation and update -->
## Installation and update 0.8.39

Follow the source kit README to verify a fresh checkout and build Android 0.8.39 (56). Use an empty test profile. The Termux 3.1.19 distribution is separate. Follow that distribution's instructions to verify SHA256SUMS, install its Python, shell, Markdown and JSON files in ~/mcc and run `bash ~/mcc/mcc-smoke.sh`.

## Android app

Check the installed and incoming APK signing certificates before attempting an update. A different key needs a recognised signing lineage. Removing the app can erase local records, including the vault. Check recovery options before removing an installation. The Termux interface uses mcc-exec.sh with JSON responses.

Audio capture uses mono Opus in Ogg at 16 kHz and 128 kbps. Before processing, recordings may be in Download/MCC. Once processed, idea recordings and transcripts belong in the app's encrypted vault. The bridge expects an English transcript and English status messages.

## Checks after installation

The external mcc-smoke.sh script checks files, tests and MCP exchange. mcc-status.sh reports battery, temperature, memory, storage and the active model. The optional mcc-live-all.sh checks voice, models and configured remote repositories on a device. These live checks can contact external services.

## Model

With local weights and the appropriate Termux runtime installed, use `bash ~/mcc/mcc-model.sh fast --bg` or `bash ~/mcc/mcc-model.sh medium --bg` on port 8080. The optional help model uses port 8081 and MCC_LIGHT_GGUF. Models are not downloaded automatically. Protect loopback access because other apps can connect to local ports. A compatible llama-server uses the private key file ~/mcc/state/llama-api-key with mode 600. Check support for --api-key-file before enabling the service. An older server may warn and continue without this protection.

<!-- page: commands-exec.md | mcc-exec.sh command reference -->
Petronus Mobile Center 0.8.39 includes the Android adapters. The commands below describe a separately installed Termux service. The source kit does not include the Termux service, its shell commands or remote agents.

Use `bash ~/mcc/mcc-exec.sh <command> [id] [options] --mode=exec [--json]`. The examples below use short forms. Include `--mode=exec` when running them manually. With `--json` the service returns one JSON line, as expected by the app. Exit code 0 means success, 1 means the service declined the request and 2 means the call was invalid. The bridge accepts `yes`, `no` and `cancel` in English.

## start
`mcc-exec.sh start [id]` starts a task or all ready tasks. The service picks a route based on the template and agent and creates a handoff. Use `--force` to choose the route again.

## status and list
`mcc-exec.sh status <id>` shows the execution state of one task. `mcc-exec.sh list` lists all tasks with an execution record.

## approve, reject, confirm, answer
- `approve <id> --plan <sha> --by user` corresponds to Yes. It runs only the plan with that hash. If the files have changed, the service prepares a new plan and asks again. If it can no longer carry out the plan, it explains why. In both cases it runs nothing.
- `reject <id> --plan <sha> --by user` corresponds to No. It rejects the plan without writing the proposed changes. An old notification with a different hash cannot change anything.
- `reject <id> --by user [--note] [--finding]` sends the result back for revision.
- `confirm <id> --by user [--basis-ledger] [--basis-witness]` confirms the result and sets the status to `confirmed`.
- `answer <id> --text "..." --by user` answers an agent's question.

## Postpone and rephrase
`postpone <id> --plan <sha> --until <YYYY-MM-DDTHH:MM:SSZ> --by user` records a reminder in the task and leaves its status unchanged. Choose a future UTC time before the question expires. The app can show up to three reminders. The notification question expires seven days after it was asked. The task then records that no answer was received. The plan stays in the task and you can still approve it there.

`rephrase <id> --plan <sha> --wording <N> --by user` takes the wording number you saw. The service uses fixed rules to rewrite the question about the same plan, without calling a model. It sends a new notification with the same buttons. The record keeps up to three wordings in all. Yes approves the original plan with the same hash.

To keep a file name on one line, the question shows control characters, direction markers, zero-width characters, line separators, fillers, whitespace other than ordinary spaces and Unicode default-ignorable characters such as variation selectors as codes like `\n` or `\u202e`. Backslashes are doubled. The formatter quotes names containing commas or Unicode punctuation named COMMA, arrows (`->`, characters named ARROW or a dash immediately followed by a greater-than sign), guillemets, a suffix resembling the count of additional items, or spaces at either end.

Some lookalikes can still be misleading. These include similar letters, quotation marks that resemble guillemets, a dash separated from a greater-than sign by a space and right-to-left letters that reorder nearby symbols. Check the operation count in the notification's brief summary.

When another operation occupies the service, for example while a task waits for a model, `approve`, `reject --plan`, `postpone` and `rephrase` wait only a few seconds. A `busy` response leaves the record and files unchanged. You can try again.

With `--json`, look for the `reason` field.

- Exit 1 covers `not_waiting` (already answered or no pending plan), `expired`, `repeat` (same answer), `no_more_wordings` and `busy`.
- Exit 2 covers `by_user_required` (supply `--by user`), `unknown_task`, `stale_plan` (old notification or different plan), `plan_tampered` (the stored plan changed), `plan_changed` (files changed and the service asked about a new plan or cannot carry out the plan) and `bad_until`.
- Other refusals have `reason` set to `null`. A manual call without `--mode=exec` returns `mode_required` and omits `reason`.

## outbox and pull
`mcc-exec.sh outbox` lists handoffs waiting for agents, including Agenda deletion requests. `mcc-exec.sh pull` retrieves agent replies.

## rule-set, rule-show, rule-close
The rule for closing a task without further user input is off by default. `rule-show` displays it. `rule-set --by user --enable|--disable` turns it on or off. `rule-close <id>` closes a qualifying task and records a receipt.

## Automatic review
Model review is off by default. Check it with `auto-review-show`, enable it with `auto-review-set --by user --enable --accept-responsibility` and submit a verdict with `auto-review-close <id> --verdict`.

## accept
`mcc-exec.sh accept <file>` imports a batch of agent replies from a file.

## priority
Use `mcc-exec.sh priority <id> --by user` with the priority components to set the task's priority score.

## fold
`mcc-exec.sh fold <id>` collapses or expands a task in the list.

## statuses
`mcc-exec.sh statuses` lists the status codes, names and meanings. See Task statuses.

## templates
`mcc-exec.sh templates` lists the templates for handing tasks to agents. See Handoff templates.

## retemplate
`retemplate <id> --template=<template> --by=user` changes the template before dispatch. Only the user can do this. The service keeps the previous handoff file alongside its replacement and skips it when sending. Once sent, the template cannot change. This command dates from service version 3.1.15.

## notifications
`mcc-exec.sh notifications` lists agent questions, results and tasks in `waiting_user`. A plan question has `kind` set to `question`, `question_type` set to `plan_approval` and a `question_id` starting with `pq-`. Its fields include `plan_sha` (16 characters of the plan hash), `wording` and `wordings_max` (wording N of 3), `brief` (what will happen), `summary`, `asked_utc`, `expires_utc` and `plan_generation`. The generation starts at 1 and increases even after `start --force`. It lets the app order questions for the same task issued within one second.

Actions carry IDs `yes`, `no`, `postpone` and `rephrase`. The app maps them to `approve`, `reject --plan`, `postpone` and `rephrase` itself. No command string is supplied. Termux notifications for questions have no action buttons. Unlock the phone and answer in the app.

## trash-list, trash-restore, trash-purge
The shared file trash is in `~/mcc/trash`. `trash-list` shows its contents. `trash-restore <id> [--dst]` restores an item. `trash-purge --yes` permanently removes only items past the retention period. The user sets this period, which defaults to 21 days.

## agenda
`mcc-exec.sh agenda [--filter all|today|week|q1|q2|q3|q4|waiting_user]` returns tasks for the Agenda view, ordered by quadrant and priority.

## version
`mcc-exec.sh version` reports service, bridge and format versions. `formats.plan_question = 1` indicates support for `postpone`, `rephrase` and `reject --plan` from notifications. Starting with service 3.1.19 this flag is informational. App versions from 0.8.9 use the service release number, starting at 3.1.19, to detect support.

## Time zone
`mcc-exec.sh tz` shows the display time zone. `tz-set <zone>` sets an IANA zone such as `Europe/Warsaw`. Stored times always use UTC.

## history
`mcc-exec.sh history <id>` shows every recorded change to a task with its date and time.

## passport-export, passport-preview, passport-diff, passport-apply
Export a vocabulary passport, preview it, compare it with your vocabulary and apply selected rows. See Passports.

## Vocabulary packs
`mcc-exec.sh lang-packs` lists available and active packs, the source of the selection (`source`) and whether the user chose it (`chosen`). This app uses English only. `mcc-exec.sh lang-packs-set --lang=en --by=user` activates the English pack and writes the selection to `~/mcc/packs/active`. If a valid pack is missing, the service names it and leaves the selection unchanged.

## Card commands
`card <capture_id>` returns an intent card (`mcc-card-1`). The `card_state` field shows whether the card is queued, being composed (stage and elapsed seconds) or waiting for a retry after an error. The `display_text` field contains the punctuated text.

- `card-answer <capture_id> --clar=c1 --option=N --by=user` answers a clarification. For a free-text answer, replace `--option=N` with `--text=...`.
- `card-compose <capture_id>` queues this capture and starts processing the queue. Add `--wait` to compose it now and wait for the result.
- `card-retry <capture_id>` retries after a model error.
- `card-run` composes due cards one at a time, oldest first. Retry delays are 30, 60, 120, 300 and 600 seconds. After five attempts, processing waits for you to select Retry.
- `card-queue` displays the queue. If the model does not respond, the app explains why the card is unavailable and offers Retry.

## rank-set
`mcc-exec.sh rank-set <id> ...` sets the manual order of tasks within a quadrant.

## task-delete, task-restore, task-trash
`task-delete <id> --by user [--note reason]` moves a task to the task trash. You can set the retention period, which defaults to 21 days. For an Agenda task, the service queues a deletion request for the reconciler in the outbox and hides the task with a deletion requested flag. `task-restore <id> --by user` restores a task or withdraws an Agenda deletion request. `task-trash` lists discarded tasks.

## agents, agent-set, agent-remove, agent-restore
The registry is at `~/mcc/agents.json`. `agents` lists entries. `agent-set --text '<agent JSON>' --by user` adds or edits one in the service. The Android adapter uses `--agent-json` for the record. `agent-remove <id> --by user` moves the entry to the agent trash. `agent-restore <id> --by user` restores it.

## cut and cut-ingest
`cut <capture_id> [agent]` sends a capture to an agent with the `cutter` role, together with the versioned cutter instructions and their SHA-256. `cut-ingest <file>` checks the reply against `mcc-card-1` and verifies word coverage. The service logs any rejection.

## wiki
`mcc-exec.sh wiki` returns the contents of `wiki-index.json`. Use `mcc-exec.sh wiki <section_id>` to read a section, for example `wiki commands-exec.md#ask`.

## ask
`mcc-exec.sh ask --text "show tasks"` requests live data. The light model answers questions about MCC using help excerpts and cites the relevant section. The main model handles other questions.

## suggest, suggest-set, suggestion-accept, suggestion-reject
`mcc-exec.sh suggest` shows the Suggest tasks setting, on by default. Change it with `suggest-set on|off --by user`. `suggestion-accept <capture_id> --suggestion s1 --by user` corresponds to Make task. It creates a new task record from a suggestion and logs the decision. `suggestion-reject <capture_id> --suggestion s1 --by user` marks it `rejected` without creating a task. The decision survives regeneration of the card for the same capture.

## context, context-propose, context-confirm, context-deny, context-switch
`context` shows the context stored in `~/mcc/state/context.json`. A model submits edits with `context-propose --text '<edit JSON>' --by <model>`. All edits go through proposals. Use `context-confirm <id> --by user` or `context-deny <id> --by user` to decide whether to unpin a pending item. `context-switch <model>` prepares context for the next model and logs the switch.

## Context controls
The following service controls date from 3.1.11.

- `context-mode` shows the current mode and estimates how much context space remains.
- `context-mode task|keep --by user` selects per-task or persistent context.
- `context-task <task_id>` starts a task. In per-task mode, the service archives the previous task's rolling context verbatim in the journal.
- `context-unload --by user` unloads the rolling context while keeping pinned items.
- `context-compress --by user` asks the model to summarize all rolling context in a single entry. The journal keeps the original text and pinned items remain in place. If no model is available, nothing changes. The app has supported this operation since 0.8.21.

## Appending to a card
These commands are available from service 3.1.11.

- `append-preview <#N|capture_id> --text '...'` previews additional subtasks without changing the task.
- `append-apply <#N|id> --text '...' --plan <preview_sha256> --by user` applies the preview as a revision (`r1`, `r2` and so on) with a SHA-256 and a link to the previous revision.
- `append-undo <#N|id> --rev r2 --by user` undoes a revision. A copy goes to the trash. The retention period defaults to 21 days and can be changed.
- `append-history <#N|id>` shows the revision history and verifies the chain.
- `append-mode [ask|auto] --by user` chooses whether to ask first or apply immediately.

If work is already in progress, the service marks the added subtasks as new and sends a notification.

## Notes without model calls
When a capture contains no request for action, `nocall-ask <capture_id>` shows a question and four choices. `nocall-choose <capture_id> --choice make_task|append|note|nothing [--target #N] --by user` records your choice. `nocall-tone [mixed|playful|straight] --by user` sets the tone of the question. These commands date from service 3.1.11.

The bridge always refuses `notes` under the idea vault rule. Notes belong to ideas. The bridge does not disclose them to anyone, including the app. The `~/mcc/notes` file stays on the phone.

## help-list, help-read, help-walk, help-import, help-check, help-cutter
The help map in service 3.1.11 contains screen help cards, intake documentation and references to external cutter components.

- `help-list` lists all help cards. `help-read <id>` displays one.
- `help-walk <id> [--depth N]` follows links in read-only mode for the light model. With no depth limit it visits every reachable card once. The app displays how many cards it can reach out of the total.
- `help-import --file help.json --by user` imports the map exported by the app. Each changed card becomes a revision.
- `help-check` checks for broken references and empty fields.
- `help-cutter --file help-cutter.json --by user` adds or updates the external cutter's help cards. Each change creates a revision in `help-revisions.jsonl`.

The component index covers `mcc.intake.card`, `mcc.intake.split`, `mcc.card_schema`, `mcc.cutter_instruction`, `mcc.terms`, `mcc.models`, `mcc.ports` and `mcc.cutter_changes`. The external `help-cutter.json` supplies ten `cutter.*` cards. A component can span several files, represented as `files [{file, sha256}]` or, for the cutter, `file` and `also_files[]`. Cutter references of the form `external:...` resolve to MCC intake components. For example, a reference to `mcc-capture.sh --card` can resolve to `mcc.intake.card` and `mcc.intake.split`. The original links remain in `external_links`.

`help-check` also compares component file hashes against the files on the device and reports `ok`, `changed` or `absent`. It flags `stale_ref` if a cutter card points to an old MCC file hash.

## Errors and history
From service 3.1.11, `errwatch` scans the queue and logs each previously unrecorded error state. `errors` shows the log at `~/mcc/errors/errors.jsonl`. `chain <capture_id>` shows and verifies the SHA-256 chain of task steps. `chain-export <capture_id>` exports it to `~/mcc/witness/chain`.

## card-prompt, card-ingest
For a cloud-generated card, `card-prompt <capture_id>` prepares a prompt. The app sends it using its own key and keeps the key out of the Termux service. `card-ingest <capture_id> --file reply.json --by user` checks the prompt hash and builds the card from the reply. Both commands date from service 3.1.11.

## models, models-search, model-install, model-slots
Service 3.1.11 provides `models [--online]` for a numbered list of models. Each entry gives the licence, whether the phone can run the model, any limitations and whether the assessment is estimated or measured. `models-search --text qwen` searches Hugging Face for GGUF files. `model-install --slot light|helper --file <gguf> [--sha256 ..] --by user` assigns your file to a slot without copying it. `model-slots` shows the current assignments.

## File plans
`files-plan --file files.json --dst <folder>` lists the proposed destination for each file and gives a reason for each choice. Service 3.1.11 asks the model when available and uses file metadata otherwise. This command moves no files. The app's file manager carries out the plan after you select Apply.

## start-check, cut-fetch
`start-check <capture_id>` explains whether execution can start and what to do if it cannot. `cut-fetch <capture_id> --by user` looks for the server cutter's response in incoming folders and Downloads.

<!-- page: commands-capture.md | mcc-capture.sh command reference -->
The separate Termux service captures tasks and ideas with `bash ~/mcc/mcc-capture.sh --mode=exec [options]`. With no input option, it starts the voice loop.

## Capture commands
Use `--text "..."` for a single text capture or `--keyboard` for a loop that reads phrases and answers one line at a time. `--source text|keyboard|voice-android|voice-whisper` records the input source. `--punct on|off` controls punctuation before parsing. `--llm <address>` sets the model address, which defaults to `127.0.0.1:8080`. `--no-autostart` prevents the service from starting an unresponsive model. `--speak` reads three lines about Q1 aloud.

Select execution mode before capture. For a voice or text capture in execution mode, PMC supplies `--mode=exec` automatically. For a manual capture in Termux, set the mode explicitly when calling `mcc-capture.sh` with text or microphone input. If the mode is missing, empty, unrecognized or set to `--mode=idea`, the service refuses the call before invoking a model, writing a file or sending anything. Ideas stay in the vault on the phone.

The app always supplies `--whitelist-sha=<sha>`, the hash of its allowlist. It is optional for manual calls. If the supplied value differs, processing stops before any remote, token or Git access.

`push --vault-alert --install <id> --seq <N> --at <ms>` reports a failed vault password attempt. The app sends only the installation ID (16 hexadecimal characters), event number and timestamp in milliseconds. It sends no idea text.

## Queue
`--list` shows the queue by quadrant. Include `--all` for cancelled tasks or `--full` for complete source text. `--ideas` lists ideas and notes locally. `--promote <id>` turns an idea into a task. `--ok <id>` confirms a task without a reply. `--history <id>` shows the capture history. `--reclassify` processes older captures that have not yet been classified.

## Splitting a capture and creating a card
`--split <file>` imports an `mcc-split-1` split. The usual range is 1 to 20 items. If there are more, all are kept and the capture receives a warning and the status `waiting_user`. `--card <file>` imports an `mcc-card-1` card. `--card-show <id>` displays a card and `--card-compose <id>` composes one. Use `--clarify <id> <clarification> <answer>` to answer a question.

## Vocabulary commands
`--vocab` shows the vocabulary. `--vocab-add HEARD=CORRECT` adds a correction. `--vocab-del WORD` moves an entry to the trash. `--whisper-prompt` shows the prompt for Whisper.

## Vocabulary passport
`--vocab-export-passport` exports a vocabulary passport. Options include `--with-people`, `--no-ngrams`, `--for codex|opus|other` and `--out`. Use `--vocab-import-passport <path>` with `--dry-run` to preview changes. To apply changes, use `--apply` with `--accept=ID,ID` or `--accept-clean`.

## Language, time and output
`--lang-packs` lists packs. `--lang-pack-check <folder>` checks a pack. Use `--lang en` for English. `--tz <zone>` sets the display time zone. `--json` requests a single JSON line. `--version` prints the version.

## Handoffs and synchronization
`--coura [id]` hands a task to Coura. `--ports` lists connection points for Ledger, Spectrum and Meta-Coura. The positional commands are `capture` to record input, `push` to send tasks to a configured private repository via `mcc-capture-push.sh` and `pull` to receive agent replies via `mcc-capture-pull.sh`. These commands do not need a background service or cron and do not print the token. Remote services and repository configuration are separate from the app.

<!-- page: commands-scripts.md | Companion scripts -->
## mcc-model.sh
These scripts belong to the separate Termux installation. `bash ~/mcc/mcc-model.sh fast|medium [--bg] [--force] [--dry-run]` starts the main model on port 8080. Use `stop` or `status` to stop it or check its state. Stopping the main model leaves the other models running.

- `light [--bg] [--force] [--dry-run]` starts the light help model on port 8081. Set `MCC_LIGHT_GGUF` to select its file. If `/proc/meminfo` shows insufficient memory, startup is refused unless you use `--force`. Use `light-stop` and `light-status` for this model.
- `helper [--bg] [--force] [--dry-run]` starts the 2B to 5B helper model on port 8082. Set `MCC_HELPER_GGUF` or choose the helper slot in the model manager. Use `helper-stop` and `helper-status` for this model. Service 3.1.11 introduced these commands.

The script does not start models automatically or download them. It pins each model at first launch using the file size and SHA-256 checks of the beginning and end of the file. If another app replaces the shared file, the script refuses to launch it and leaves any running model alone. If you replaced it yourself, use `bash ~/mcc/mcc-model.sh pin fast|medium|light|helper` for the relevant slot. If several files match a pattern, leave only one match or set the file explicitly, for example with `MCC_FAST_GGUF`. Assigning a model to a slot from the app clears the previous pin for that slot.

## Updating the separate Termux service
For manual updates, follow the instructions provided with your Termux service. See Installation and updates for the Android app.

## mcc-journal.sh
`verify` checks journal SHA-256 chains. `show [--today] [--date] [--intent]` displays entries. `diff` reports discrepancies.

## mcc-status.sh, mcc-smoke.sh, mcc-live-all.sh
`mcc-status.sh` reports phone status. `mcc-smoke.sh` runs automated checks. `mcc-live-all.sh` checks the running phone and supports options such as `--no-model-switch`, `--no-voice` and `--only-voice`.

## mcc-whisper-setup.sh
This script sets up local speech recognition with whisper.cpp. It supports `--size`, `--no-test` and `--check`.

## mcc-capture-push.sh and mcc-capture-pull.sh
These scripts send tasks to a configured private repository and retrieve agent replies. If the address or token is missing, they exit with code 0 without exchanging data.

<!-- page: agents.md | Agents -->
## Agent registry
The external service stores its registry in `~/mcc/agents.json` using the `mcc-agents-1` format. The initial entries are Codex, Claude and Grok Bot. Each entry has an `id`, `name`, `channel`, `roles` and `notes`. The channel can be `bus` for a message bus, `outbox` for repository push and pull, or `manual` for manual handoffs.

## Roles
A `cutter` turns a capture into an intent card. An `executor` carries out a task. A `reviewer` reviews it. A `witness` verifies the result. A `reconciler` handles Agenda deletion requests and reconciliation.

## Manage agents
In Settings, open Agents to add or edit an agent. Choose Remove and confirm to move an entry to the agent trash. To restore it, open the agent trash and select Restore. The Termux commands are `mcc-exec.sh agent-set`, `agent-remove` and `agent-restore`. You can change the retention period, which defaults to 21 days.

## Adding another agent
Role templates let any registered agent review work (`review_generic`), execute tasks (`agent_generic`), build cards (`cut_card`) or verify results (`witness_check`). Register the agent with the appropriate roles to make these templates available.

<!-- page: templates.md | Handoff templates -->
## Templates
- `codex_build` asks Codex to build or implement something. `codex_run` requests a run.
- `claude_review` asks Claude for a review. `claude_draft` requests a draft or specification. `claude_opus_deep` requests an in-depth analysis from Claude Opus.
- `grok_review` and `grok_task` ask Grok Bot to review or carry out work.
- `gpt_second_opinion` asks GPT for a second opinion.
- `research_request` requests research. `request_file` requests a file or data. `forward_result` forwards a file or result. `ask_status` asks for an update.
- `witness_check` requests independent verification. `review_generic` requests a review from any eligible agent.
- `cut_card` requests an intent card in `mcc-card-1` format. `agent_generic` hands over the task as written.
- `agenda_delete_request` and `agenda_delete_withdraw` send or withdraw an Agenda task deletion request through the reconciler.
- `answer_agent` replies to an agent.

## Template roles
Each template specifies a role such as `executor`, `reviewer`, `witness`, `cutter` or `reconciler`. Only agents with that role can receive the template. Run `mcc-exec.sh templates` to list them.

<!-- page: statuses.md | Statuses -->
## Task statuses
- `planned` means the task is scheduled.
- `working` means work is in progress.
- `paused` means work is on hold.
- `blocked` means an obstacle prevents progress.
- `waiting_user` means the user has a specific question to answer.
- `review` means the result has been submitted for review.
- `rework` means the result needs revision.
- `done_claimed` means the executor reports that the task is done.
- `confirmed` means the user or a rule the user enabled has confirmed the result.
- `cancelled` means the task has been cancelled.

Use `mcc-exec.sh statuses` to see the full list and definitions.

## Flags
A deletion requested flag hides an Agenda task from the task lists while its deletion request is pending. An item in the trash can be restored during the retention period, which defaults to 21 days and can be changed. A capture flagged for more than 20 items keeps every item found by the model or cutter and waits for user input (`waiting_user`).

<!-- page: schemas.md | Formats and schemas -->
## mcc-card-1
An intent card contains a summary, facts, tasks, clarifications and buckets. The usual range is 1 to 20 tasks. The service warns about larger sets and keeps all tasks. Intake checks word coverage with `words-2` and maps clarification kinds to the canonical list, preserving the original in `kind_given`. The `x_mccpipe` field is optional.

## mcc-split-1
Use `mcc-capture.sh --split` to import a capture split into tasks in the `after` field. The usual range is 1 to 20 items. When there are more, the service keeps them all, issues a warning and sets `waiting_user`.

## mcc-agents-1
The agent registry in `~/mcc/agents.json` uses this format. See Agent registry.

## mcc-task-trash-1
The deletion record includes who acted, when, the retention period and the state. `trashed` means the item is in the task trash. `delete_requested` means a deletion request has been addressed to the reconciler. You can set the retention period, which defaults to 21 days.

## mcc-wiki-index-1
The help index at `~/mcc/wiki/wiki-index.json` lists the release, source SHA-256, pages and sections.

## mcc-context-1
The context file at `~/mcc/state/context.json` contains `format`, `version`, `prev_sha256`, `sha256` and `model {current, since}`. The hash covers `prev_sha256` followed by the body. Entries in `pinned[]` and `sliding[]` have `id`, `text`, `by`, `at`, `sha256`, `tokens` and `kind` (`note` or `summary`). The `pending[]` array holds requests to unpin items in state `waiting_user`. The `warnings[]` array can include `context_pinned_over_cap` and `waiting_user`.

<!-- page: cutter.md | Cutter and instructions -->
## Cutter instructions
The cutter handoff includes the instructions and their SHA-256. The instructions and shared terminology belong to the separate cutter service.

The task card schema defines one task with subtasks named `t1.sN`, card kinds `task`, `no_call` and `append`, and questions of kind `ambiguous_ref` or `contradiction`. More than 20 subtasks trigger a question while retaining every subtask. The service still accepts the legacy `mcc-split-1` format and reads intent cards.

## Processing a capture
`mcc-exec.sh cut <capture_id>` hands the capture to an agent with the `cutter` role. Submit the reply with `mcc-exec.sh cut-ingest <file>`. The service validates the `mcc-card-1` card and checks word coverage. If either check fails, it logs the rejection and leaves the capture unchanged.

## Card decisions
The canonical clarification kinds take precedence. The service keeps the cutter's original name in `kind_given`. The `x_mccpipe` field is optional. If `gist_from` is missing, it defaults to `unknown`. The `mccpipe` component checks windows. MCC intake checks word coverage using `words-2`.

<!-- page: passports.md | Vocabulary passports -->
## Passports
A vocabulary passport is a file of terms, recognition errors and phrase frequencies. You can give it to an agent such as Codex or Opus to fill in and then import it again. Nothing is sent automatically.

## Export and import
Export with `mcc-capture.sh --vocab-export-passport` or `mcc-exec.sh passport-export`. Preview with `passport-preview` and compare with `passport-diff`. Use `passport-apply` to apply only the rows you select.

<!-- page: rules.md | What counts as a task -->
## Task rule
An explicit request to do something counts as a task. Examples include "write this down", "save this", "move this", "remind me", "delete it", "think about this" and "draft a plan". A question directed at the model also counts. The same applies to direct instructions such as "you need to..." and invitations such as "let's brainstorm", "let's write it down", "let's do it" and "let's take a look". Everything else provides context or facts. The parsing prompt and the default card composer use this rule.

## Natural speech
The parser treats slips of the tongue, fillers and immediate repetitions such as "three, three, three" as a single word. The coverage check counts a consecutive repetition as covered if any one instance is covered. The topic determines what "a lot" and "a little" mean.

## Number of items per capture
The usual range is 1 to 20. When there are more than 20, the service keeps every item, adds a warning and sets the capture status to `waiting_user`.

## Suggest tasks
Suggest tasks is on by default in Settings. You can also change it with `mcc-exec.sh suggest-set on|off --by user`. When disabled, the service sticks to explicit requests. The card must contain `suggest: off` and an empty list of suggestions. Intake rejects a nonempty list in this mode.

When enabled, the card can offer up to 24 suggestions, each with Make task and Reject actions. The cutter and model may only assign `suggested`. Only the user can set `accepted` or `rejected`, and the service records that decision in the journal. A suggestion does not count as a task, contribute to word coverage, enter Spectrum or `mcc-split-1`, or change any clarification.

The cutter uses the fields `id`, `text`, `from` (`g..`, `t..` or `b..` for a group, task or bucket on the card), `source_spans`, `status`, `suggested_by`, `origin_ids`, `also_from` and `because`.

<!-- page: delete.md | Deletion and Trash -->
## Delete a task

Choose Delete in Tasks, Agenda or the task card. Confirm the request in the dialog. You can mute this prompt for 24 hours. If you delete a task by mistake, tap Undo in the confirmation bar.

## Restore a deleted task

Removed tasks normally remain available for 21 days. To recover one, select Restore in Task trash or use `mcc-exec.sh task-restore <id> --by user` with the connected service. Check the restored record and its current status before using it again.

## Agenda tasks

For a task from Agenda, the phone queues a removal request in the outbox. The item is hidden and marked for deletion. Restore withdraws a pending request. Confirm the remote state before treating the operation as complete.

## Trash retention

In Settings, open Trash retention. Enter a whole number from 1 to 3650 days. Zero is invalid. The default is 21 days. A short period can permanently remove the evidence needed to compare a task with its result.

The app saves your choice and sends trash-days to a compatible service. Use Settings to shorten retention so the change appears in audit.log. Directly changing ~/mcc/state/trash.json does not authorise a shorter period. Check the expiry shown for each record. Listing, deleting and restoring files do not themselves clean up expired items.

## Trash cleanup

Choose the bin, set its retention period and save. Clear expired items permanently deletes entries older than that period. It skips newer entries and those without a usable deletion date.

Automatic cleanup is off by default. Each supported bin has a separate switch. Check every switch after using Automate all. When a switch is off, expired entries wait for your decision. You can clear them manually or leave them in place. The server checks enabled server bins on startup. The app checks enabled local bins when it starts. The app reports missing storage access if it cannot clean file trash.

| Bin | Location or marker | Age determined by |
| --- | --- | --- |
| mcc | ~/mcc/trash | Trash metadata |
| exec | ~/mcc/exec-trash/<id>/meta.json | trashed_utc |
| task | ~/mcc/capture/queue/*.json and task_trash | Task trash record |
| app | readback_by=app_trash | trashed_at |
| revisions | ~/mcc/trash/revisions/*.json | trashed_at |
| agents | ~/mcc/agents-trash/*.json | at |
| vocab | ~/mcc/trash/vocab/ | Date in the filename |
| ideas | Encrypted files/ideas/<id>.jsonl | App deletion record |
| files | /storage/emulated/0/.MCC-Trash | deletedAt in info |

## trash-kinds, trash-clean

Use `trash-kinds` to see per-bin settings and expired counts in mcc-trash-kinds-1 format. Use `trash-kinds N --kind=K --by=user` to select the number of days for K, or trash-days for the mcc bin. The cleanup command `trash-clean --kind=K --by=user` permanently removes expired items in that bin. Selecting all applies the action across bins. Changes require the user flag.

For mcc, exec, task and app, `trash-auto --kind=K on --by=user` enables startup cleanup. Use off to disable it. See the auto field in trash-kinds. Server switches are stored in ~/mcc/state/trash-kinds.json. Ideas and files use app settings.

## MCP tools

The optional file server works within directories explicitly configured in MCC_MCP_ROOTS. Changes require file management mode. Review a plan before confirming a destructive operation.

- Inspect files with list_dir, read_text, sha256, compare_files and file_info. Text reads are size limited. File comparison returns the first difference and both sizes if the files differ.
- Use device_status for available space and roots. With --phone-status, phone_status also reports battery, memory, storage and the model.
- write_report creates a file in ~/mcc/reports without overwriting an existing one. mkdir creates a directory. copy requests a decision on name conflicts. move, rename and delete require a plan and confirmation. delete moves files to Trash.
- list_trash shows remaining days. restore returns a file to its previous location. purge_trash and purge_expired permanently erase the selected or expired entries after confirmation. set_trash_days changes retention.
- offload_remotes, offload_space and offload_list provide read-only remote information. offload_copy, offload_move, offload_check, offload_status and offload_cancel manage rclone jobs. These require the separate service, --offload and explicit user consent.
- The service rejects Google Drive targets, including wrapped targets. Other destinations need explicit permission through --allow-remote or MCC_OFFLOAD_ALLOW_REMOTES. A redacted configuration is used to check the chain of remotes. Unknown destinations, unsupported types and cycles fail closed.

## External transfers

Tasks, results and trash stay on the phone by default. Check the destination and who can access it before enabling an external service. Once data is copied, MCC cannot withdraw other people's copies.

The external service lists switches with `python3 ~/mcc/mcc_gates.py`. The user can enable offload with `python3 ~/mcc/mcc_gates.py offload on --by=user` or replace on with off to disable it. Model access, speech services, cloud logs and remote HTTP MCP have separate controls. A Termux logs_upload switch alone cannot send logs.

## Logs

The optional `bash ~/mcc/mcc-logs.sh` command builds a local archive of the last hour under ~/mcc/logs-out. It excludes logcat, captured ideas, notes and credential files. It filters tokens and secrets and limits diagnostic fields to operational details such as timestamps, stages, IDs and counts. Model server logs contribute counts instead of raw text. Review the archive before sharing.

Command-line log upload is disabled. The --upload option returns code 3 before collecting an archive. To send logs, connect your own GitHub repository and use Send logs in the app. Check access to the logs branch. The app can create its own archive even when Termux is unavailable. Check Download/MCC, the app logs directory or the internal logs-out path shown in the result. If creation fails, review the path and reported cause.

## Shared file trash

The external service provides `mcc-exec.sh trash-list` and trash-restore for ~/mcc/trash. The `trash-purge --yes` operation permanently removes expired files. Check their retention period and restore any files you still need first.

<!-- page: help.md | Help and the lightweight model -->
## Ask a question

Open Help, choose Wiki and enter a question. With a compatible external service you can also run `bash ~/mcc/mcc-exec.sh ask --text "How do I delete a task?"`.

## Where answers come from

A supported request for current tasks reads the queue directly. For MCC questions the service searches this guide with BM25. It supplies the highest-ranking sections to the lightweight model on port 8081 or to the main model if the first is unavailable. Look for a citation naming the section. Without a model, the service can display a matching passage verbatim. Questions outside the guide may be passed to the main model and are marked accordingly.

## Lightweight model

With a compatible installation, set MCC_LIGHT_GGUF to your local model file and run `bash ~/mcc/mcc-model.sh light --bg`. The help service uses port 8081 and a 4096-token context. It checks available memory in /proc/meminfo and refuses to start if space is insufficient. Supply the model yourself.

<!-- page: context.md | Switching models -->
## Context storage

The external service stores versioned mcc-context-1 records in ~/mcc/state/context.json. PINNED entries persist. SLIDING entries share a limit set by MCC_CTX_SLIDING_TOKENS. The eviction log ~/mcc/state/context-evicted.jsonl keeps original text and SHA-256 digests.

## Proposed changes

A model can submit a proposal with `mcc-exec.sh context-propose --text '{"op":"add","text":"..."}' --by <model>`. The add operation appends to SLIDING. pin fixes text or an existing entry by ID. unpin waits for user confirmation. drop moves the original sliding entry to the eviction journal.

Inspect ~/mcc/state/context-journal.jsonl for proposals. If direct edits invalidate the digest chain, MCC places the changed file in ~/mcc/trash and recovers the last valid copy from ~/mcc/state/context-versions/. Review waiting_user requests on the Context screen and approve or reject each one.

## Switch models

With `mcc-exec.sh context-switch <model>` the service records the previous model and time, includes all pinned items, then fits the newest sliding items into MCC_CTX_SWITCH_TOKENS. The default is the sliding limit. Each switch is logged.

## Thresholds

At 60 percent the oldest sliding entries begin to move to the journal. At 75 percent the service reduces the sliding window to its limit. If pinned text alone exceeds the budget, the service raises a waiting_user warning and retains the pinned entries.

## Context compression

The interim-llm-v0 compressor labels summaries and includes source IDs, SHA-256 digests and an audit record. With MCC_CTX_COMPRESS=off or no model, ordinary eviction keeps the original text in the journal. MCC_CTX_COMPRESSOR selects another registered compressor. The Compress context action summarises all sliding entries in one record and journals the originals. It leaves pinned entries intact. This manual action requires a model and leaves context unchanged when none is available.

<!-- page: screens.md | App screens and controls -->
If an action cannot run, check the message beside it.

<!-- screens:begin -->
## Task trash
- **Execution** - Opens execution details.
- **Refresh task trash** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Restore and withdraw the request** - Withdraws a pending deletion request if it can still be cancelled.
- **Restore** - Restores the item or explains why it cannot be restored.
- **Back** - Returns to the previous screen.

## Execution trash
- **Execution** - Opens execution details.
- **Refresh trash** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Restore** - Restores the item or explains why it cannot be restored.
- **Back** - Returns to the previous screen.

## Storage
- **Folder or file row** - Opens the selected folder in this pane.

## Profile
- **General** - Opens general settings.
- **Service** - Shows service settings.
- **Cloud** - Opens provider and consent settings.
- **Modes** - Opens behaviour settings.
- **Errors** - Opens the error log.
- **Phone check** - Checks the phone setup.
- **Back** - Returns to the previous screen.

## Help and wiki
- **Wiki** - Opens the wiki.
- **Map** - Opens the app map.
- **Refresh help** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Question** - Enter your question here.
- **Ask** - Unavailable until you enter text.
- **Open section** - Opens the selected help topic when the service is available.
- **Close section** - Returns to the table of contents.
- **Installation and updates** - Opens the selected section through `wiki-section <id>` when the service is available.
- **mcc-exec.sh commands for the app bridge** - Opens the selected section through `wiki-section <id>` when the service is available.
- **mcc-capture.sh recording commands** - Opens the selected section through `wiki-section <id>` when the service is available.
- **Service scripts** - Opens the selected section through `wiki-section <id>` when the service is available.
- **Agents** - Opens the selected section through `wiki-section <id>` when the service is available.
- **Handoff templates** - Opens the selected section through `wiki-section <id>` when the service is available.
- **Statuses** - Opens the selected section through `wiki-section <id>` when the service is available.
- **Formats and schemas** - Opens the selected section through `wiki-section <id>` when the service is available.
- **Task splitting and instructions** - Opens the selected section through `wiki-section <id>` when the service is available.
- **Vocabulary passports** - Opens the selected section through `wiki-section <id>` when the service is available.
- **What counts as a task** - Opens the selected section through `wiki-section <id>` when the service is available.
- **Deletion and Trash** - Opens the selected section through `wiki-section <id>` when the service is available.
- **Help and the lightweight model** - Opens the selected section through `wiki-section <id>` when the service is available.
- **Context when switching models** - Opens the selected section through `wiki-section <id>` when the service is available.
- **App screens and controls** - Opens the selected section through `wiki-section <id>` when the service is available.
- **Back** - Returns to the previous screen.

## Context
- **Wiki** - Opens the wiki.
- **Map** - Opens the app map.
- **Refresh context** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Confirm** - Accepts the proposed context change.
- **Reject** - Declines the proposed context change.
- **Show rolling context** - Expands the list of recent entries and summaries.
- **Back** - Returns to the previous screen.

## About
- **Wiki** - Opens the wiki.
- **Map** - Opens the app map.
- **Task row** - Opens the full task.
- **Hide licence text** - Shows or hides the complete MIT text.
- **Back** - Returns to the previous screen.

## Capture
- **Refresh** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **New task** - Opens or collapses the input panel. Mode buttons appear above the voice rings, with text input below. The panel stays open while recording or processing.
- **Start recording** - Tap to begin and tap again to finish.
- **Enter text** - Opens keyboard input at the bottom of the New task panel.
- **Show** - Reveals more details.
- **Recording or task text** - Shows the selected entry.
- **Start all** - Checks the bridge, Whisper and the service version. Installs missing components where supported, updates the bridge if needed and starts the configured model. Review the result for each component.
- **Auto-start** - Controls whether components start after reboot.
- **Show queue** - Shows the current recording and the number waiting.
- **Vault or Execution** - Choose before recording. Vault saves text or an audio recording without a transcript. Execution sends typed text, recognised text or recorded audio to a configured service. A green check marks the selection. Tap ? for details.

## Tasks
- **Refresh** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Task row** - Opens the full task.
- **Recording or task text** - Shows the selected entry.
- **Back** - Returns to the previous screen.
- **Tasks** - Opens the task list.
- **Filter** - Shows or hides filters.
- **Expanded task row** - Collapses the task to one line.
- **Open** - Opens the full recording or, for an Agenda-only task, the intent card.
- **Down** - Lowers the task rank through `rank-set` or explains why it cannot move.
- **Up** - Raises the task rank through `rank-set` or explains why it cannot move.
- **Collapsed task row** - Expands the row to show deadline, status, any pending answer, a short description and the Open, Up and Down controls.

## Task details
- **Your answer** - Enter a reply for the assignee.
- **Reply** - Unavailable until you enter text.
- **Start execution** - Runs preflight checks before execution.
- **Refresh status** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Paste receipt JSON** - Paste the receipt for inspection.
- **Verify receipt** - Checks the available receipt fields.
- **Load server analysis** - Opens a file containing an analysis.
- **Refresh history** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Back** - Returns to the previous screen.
- **Confirm** - Submits `approve --plan --by=user` and displays the result.
- **Reject** - Submits `reject --by=user` and displays the result.
- **Do not ask for 24 hours** - Suppresses the deletion confirmation dialog for 24 hours.
- **Cancel** - Closes the dialog without deleting anything.
- **Delete in the dialog** - Runs `task-delete` to move the task to Trash or queue a request in the outbox. The default retention period is 21 days. Without Termux, the app explains why the command cannot run.
- **Done** - Sends `confirm --by=user` and shows the result.
- **Yes** - Confirms the proposed action.
- **No** - Declines the proposed action.

## Agenda
- **Refresh Agenda** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Waiting for you** - Shows tasks that need your input.
- **With agents** - Shows tasks waiting for an agent.
- **In progress** - Shows work in progress.
- **Stuck over 24 hours** - Shows tasks that have been stalled for more than a day.
- **Filters** - The count next to each filter reflects the current task list. Tap to show or hide the filters.
- **Task row** - Opens task details.
- **Recording or task text** - Shows the selected entry.
- **Back** - Returns to the previous screen.
- **Tasks** - Opens the task list.
- **Open** - Opens the full task.
- **Intent card unavailable** - The task has no card to display.
- **Down** - Lowers the task rank through `rank-set` or explains why it cannot move.
- **Intent card** - Opens the intent card.
- **Up** - Raises the task rank through `rank-set` or explains why it cannot move.
- **Collapsed task row** - Expands the row to show details and the Open, Up and Down controls.

## Desktop board in Agenda

A task card shows all outstanding questions. Answer one in the open dialog or follow the link to the original chat. Submitted replies stay visible until confirmed. The card also shows incomplete fields, follow-up dates, reasons for a pause, who can resume work and witness findings.
The app opens on the shared desktop board. The board arrives through a configured Termux connection or an app file. The snapshot shows when it was built and last checked. An unchanged snapshot displays a status message. Below the questions, controls and request row, a two-by-two grid groups tasks by importance and urgency. Automation, Unclassified and Paused follow the grid.
- **Summary** - Total, Waiting for you and Unclassified jump to their sections. In progress opens tasks actively held by assignees. Paused opens a separate list. Use Back to return.
- **Refresh shared Agenda** - The arrow requests a new snapshot and reports any problem.
- **Execution** - Shows task execution stages in Agenda.
- **Chat questions** - The first question appears as a full card. Choose an option to send your reply. Tap another row or All to open Decisions.
- **Actions you need to take** - Below chat questions, review up to three requests showing the chat and action, plus counts of remaining and completed requests. The summary includes these requests under Waiting for you. Tap a row or All for details.
- **Filters or Filters · N** - Search tasks, group by product or chat or leave ungrouped. Filter by product, chat or items waiting for you. Show · N applies the selection. Reset clears filters.
- **Sort · N** - Reviews unclassified tasks one by one.
- **Task** - Opens the single-line task editor. Create sends a request to Agenda under Requests from phone.
- **Quadrant** - Up to six recent tasks appear below group headings. Tap to open a full-screen list. Back returns to the board.
- **Task row** - Opens board task details. Items with hidden content or no permanent name show a read-only summary.
- **Deadline** - Open the task tile or choose New deadline in Requests. Use a preset, enter a custom date and time or remove the deadline. The confirmation shows the time left and warns if the assignee may miss the deadline.
- **Close item** - Choose this under More, then confirm to mark the task done.
- **Undo** - A move, deadline, closure, new task, pause, edit, step or plan change, message or response to a request stays on the phone for ten seconds. Undo cancels it before it leaves.
- **Agenda requests** - Discrepancies and In transit show request times and the freshness threshold. Each discrepancy shows its age and reason. Retry repeats a decision against a fresh snapshot. Edit and send changes the quadrant, manual or automatic mode, deadline or task. Open task shows details. Dismiss removes the discrepancy. For a missed or infeasible deadline, set a new deadline, remove it or close the item. Withdraw works only before the request leaves the phone.
- **Automation** - Shows counts, task checkboxes, Dispatch and Save settings. Unsupported settings are labelled.
- **Paused** - Tap the count to see paused tasks. Restore ends a pause early. Otherwise the task returns to Unclassified automatically when the pause ends.
- **Decisions** - Review Now, Automatic replies and My answers. Always answer this way opens the automatic reply editor with a draft rule.
- **Automatic replies** - Off by default. Create and save rules for the computer or inspect the reply log. Questions under Always ask me are exempt from these rules.
- **Batch sorting** - Assign a quadrant, pause for a day or week or until a date, delete, keep, edit or close. After deletion you have ten seconds to restore the task.
- **Edit task** - Change the text, details, product, deadline or chat. Save submits only modified fields. Cancel goes back without sending.
- **Task** - Review status, lead chat, assignee, creation date, work period, deadline and step counts. Choose a personal colour under Label. Open the current step from Now. Plan, Progress, Thread and Materials show steps, events, correspondence, published results and attachment details. The connected computer determines which changes and closure actions are available.
- **Subtask** - Return to the task or parent step. Check status, assignee, series, passport, deadline, plan position, attempts, materials, progress and substeps. Reply, acceptance, editing and withdrawal depend on the step state and source capabilities.
- **Manual actions** - Pending and History show requests from chats. Review the complete command before copying it. Mark the action done, decline it or open its task. You can undo your reply for ten seconds.
- **Changed during work** - The conditions changed after the assignee started. Open the board task to inspect the changes.
- **Refresh interval** - While the screen is open, Agenda checks for updates at the interval in Settings. The default is five seconds. Choose Manual to check only on entry or when you tap Refresh.
- Unsupported actions stay disabled and carry an explanation.
- For setup instructions, see Agenda protocol.
- **?** - Opens the help card for this screen or dialog.

## Ideas
- **Refresh** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Write idea** - Opens the text editor. Your idea stays in Vault.
- **Dictate** - Saves an idea directly to Vault using on-device recognition. No audio goes online. Tap Done to save.
- **Task row** - Opens the selected idea.
- **Recording or task text** - Shows the selected entry.
- **Back** - Returns to the previous screen.

## Idea details
- **Analysis** - Expands or collapses the quadrant, horizon and type controls.
- **Quick implementation** - Toggles the short horizon label.
- **Long horizon** - Toggles the long horizon label.
- **Strategic** - Toggles the strategic label.
- **Tactical** - Toggles the tactical label.
- **Product** - Toggles the product label.
- **Back to list** - Returns to the list of ideas.
- **Back** - Returns to the previous screen.

## Vocabulary
- **Refresh** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Search with spelling tolerance** - Finds terms even with small spelling differences.
- **Create passport** - Exports or loads a vocabulary passport and shows changes or a failure reason.
- **Load passport** - Exports or loads a vocabulary passport and shows changes or a failure reason.
- **Share** - Opens sharing options for the selected item.
- **Update packages** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Back** - Returns to the previous screen.

## Transfers
- **Refresh outgoing** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Check token** - Checks whether `/mcc/gh_token` exists without reading its contents.
- **Send** - Calls `mcc-capture-push.sh` if configured and shows the result.
- **Fetch replies** - Requests replies through the configured channel.
- **Task row** - Opens the full task.
- **Back** - Returns to the previous screen.
- **Tasks** - Opens the task list.

## Files
- **Folder or file row** - Opens the selected folder in this pane.
- **Downloads** - Opens Downloads in this pane.
- **Storage** - Opens the root of internal storage.
- **Termux** - Opens the saved Termux folder or the system folder picker for `com.termux.documents`. If Termux is missing, the app shows setup instructions.
- **Folder (SAF)** - Uses `OPEN_DOCUMENT_TREE` to choose a folder and remembers access.
- **File trash** - Shows deleted files with adjustable retention, initially 21 days.
- **Connect Termux** - Shows or hides Termux setup guidance for SAF, F-Droid and `termux-setup-storage`.
- **Storage/Download as source (active)** - Opens the root of internal storage.
- **Up one level** - Opens the parent folder.
- **Select a file or folder** - Toggles selection and updates the count.
- **Storage as destination** - Opens the root of internal storage.
- **Show hidden files** - Shows or hides hidden files.
- **Back to panes** - Returns to the two-pane view.
- **Grant access** - Opens the Android All files access setting (`MANAGE_EXTERNAL_STORAGE`).
- **Use SAF** - Opens the system folder picker for scoped access.
- **Copy** - Choose a source and destination, then review any name conflicts.
- **Move** - Choose a source and destination, then review any name conflicts.
- **Name** - Enter a new name. Existing items are preserved.
- **Move to Trash** - Confirm to move the selected items to the app’s file trash.
- **Folder** - Opens the new folder dialog.

## Settings
- **General** - Opens general settings.
- **Service** - Shows service settings.
- **Cloud** - Opens provider and consent settings.
- **Modes** - Opens behaviour settings.
- **Errors** - Opens the error log.
- **Refresh** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Check again** - Repeats the current check.
- **Diagnostics** - Shows current service and device checks.
- **Allow notifications** - Opens the notification permission prompt.
- **Android** - Selects the available Android speech recogniser.
- **Whisper** - Selects Whisper in Termux if installed.
- **Recording or task text** - Shows the selected entry.
- **Check recognizer** - Checks on-device English speech support.
- **Install model** - Starts setup for the selected model.
- **Start** - Starts the configured model.
- **Start all** - Checks the bridge, Whisper and the service version. Installs missing components where supported, updates the bridge if needed and starts the configured model. Review the result for each component.
- **Check service** - Reads the time zone with `tz` or explains why the command failed.
- **Threshold in hours or interval in minutes** - Sets the stuck-task threshold or refresh interval.
- **Custom** - Enter hours and minutes for a custom stuck-task threshold. Invalid values produce an explanation.
- **Read replies aloud (en-US)** - Enables spoken replies if speech output is available.
- **Off** - Disables the recording timer. Tap Stop to finish recording. The 60-minute safety limit still applies.
- **User only (default)** - Only you can close a task by default.
- **Refresh mode** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Suggest tasks** - Sends `suggest on` or `suggest off` and shows the result.
- **Refresh agents** - Requests `agents` and reports any problem.
- **Agent trash** - Shows or hides removed agents. Retention defaults to 21 days.
- **Back** - Returns to the previous screen.
- **Cancel** - Closes the dialog without deleting anything.
- **Delete in the dialog** - Moves the description to agent trash with `agent-remove --by=user`. Retention defaults to 21 days.
- **Hide agent trash** - Shows or hides removed agents. Retention defaults to 21 days.
- **Restore** - Uses `agent-restore` to recover a removed agent or explains why it cannot.
- **Model** - Enter the provider model name.
- **Save address and model** - Saves the selected model and endpoint.
- **API key** - Enter your provider credential.
- **Save key** - Stores the key using Android Keystore protection.
- **Delete key** - Removes the saved key.
- **Test connection** - Sends a short test prompt if consent and setup are complete.
- **Check for new entries** - Checks for recent errors.
- **Full log** - Opens the complete log.
- **Send logs** - Creates a local log archive. Upload requires your own connected GitHub repository and an enabled log delivery setting.
- **GitHub token** - Configure your GitHub token in Connectors. The token stays hidden after entry.
- **Mixed** - Alternates clarification styles.
- **Playful** - Uses playful clarification prompts.
- **Straightforward** - Keeps prompts direct.
- **One context per task** - Logs rolling context when a new task starts.
- **Keep context** - Retains rolling context across tasks.
- **Unload context** - Archives rolling entries without summarising.
- **Compress context** - Reports token counts before and after compression. Requires an available model.
- **Ask first** - Requests confirmation before appending.
- **Without asking** - Appends without an additional confirmation.
- **Days in Trash** - Enter a retention period of 1 to 3650 days.
- **Save** - Applies the selected value.
- **Default** - Restores the default retention period shown below the control.
- **Service trash retention in days (~/mcc/trash)** - Sets a separate retention period within the general limit.
- **Save period** - Saves this category’s retention period.
- **Clear expired** - Permanently removes expired entries in the selected category.
- **Agent trash retention in days (~/mcc/agents-trash)** - Shows the retention period for removed agents. The default is 21 days.
- **Language** - This edition uses English.
- **Remove fingerprint** - Removes a previously saved Ledger fingerprint. The button only appears if one is stored. Signature verification is unavailable.
- **Auto-start** - Controls whether components start after reboot.
- **Start service** - Starts the foreground service.
- **Stop service** - Stops the foreground service.

## Intent card
- **Refresh card** - Requests `card <id>` and shows the result.
- **Answer option** - Submits the selected response through `card-answer --option --by=user`.
- **Custom answer** - Focuses the custom answer field.
- **Reply** - Unavailable until you type a custom answer.
- **Edit answer** - Reopens the choices and answer field.
- **Make a task** - Creates a task only after your acceptance through `suggestion-accept --suggestion=sN --by=user`.
- **Reject** - Uses `suggestion-reject --suggestion=sN --by=user` to dismiss the suggestion without creating a task.
- **Show original text** - Shows or hides the raw and punctuated transcript.
- **Show history** - Shows or hides the card history.
- **Compose again** - Requests a new draft with `card-compose`.
- **Ask what to do** - Requests clarification about a recording without an explicit request.
- **Compose in the cloud** - Requests cloud card drafting only when the stage is enabled and you have consented.

## Trash
- **Execution** - Opens execution details.
- **Refresh** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Undo latest plan** - Returns unchanged files to their previous locations. Review the report for any skipped files.
- **Back** - Returns to the previous screen.
- **Refresh task trash** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Refresh trash** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Restore** - Restores the item or explains why it cannot be restored.

## Models
- **Refresh list** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Check online** - Checks availability online.
- **Search query, for example qwen 1.5b gguf** - Enter a model name or format.
- **Search** - Searches Hugging Face when online.
- **Find local files** - Looks for GGUF files in the download folders.
- **Slots** - Shows model assignments.
- **Ollama models** - Lists models if an Ollama endpoint is configured.
- **Back** - Returns to the previous screen.

## Help
- **Wiki** - Opens the wiki.
- **Map** - Opens the app map.
- **Refresh help** - Refreshes the list. If the operation fails, the message identifies it and explains why.
- **Question** - Enter your question here.
- **Ask** - Unavailable until you enter text.
- **Back** - Returns to the previous screen.
- **Export map to service** - Sends the help map to the configured service.
- **Check service** - Uses `help-check` to check the map through the service.
- **Walk from menu** - Uses `help-walk` to traverse the map from the menu.
- **Task row** - Opens the full task.
- **Hide licence text** - Shows or hides the complete MIT text.

On all screens, Menu opens the side panel and the bottom bar switches sections. If Termux is unavailable, the app explains why a command cannot run.
<!-- screens:end -->

<!-- page: sufficiency.md | Preflight checks -->
## Preflight checks
Before starting a task, the app checks the assignee, tools and access, inputs, working directory and deadline. Tap Start execution, fill in the requirements and tap Check. If something is missing, supply it and check again, change the assignee, move the deadline, leave the task blocked or cancel it.

Passing the checks puts the task in Assigned, waiting to start. Evidence of a start can be a new file in the working directory, a reply with a matching file SHA-256 or a process started by the app. A manual In progress mark carries a warning if evidence is missing. Without evidence after 30 minutes the task is blocked again. See `sufficiency.json` for the default thresholds.

Automate all applies available reversible fixes without prompting. If a fix is unavailable, the task remains blocked and the app records the outcome and notifies you. The checks use availability, size, SHA-256 and timestamps. They do not inspect the text of tasks or ideas.

## Checking the assignee
The app checks for a registered assignee who responded within the last ten minutes and a separate reviewer. With Automate all enabled, the app may substitute another responsive agent from the registry. Otherwise correct the field and tap Check again.

## Checking tools and access
The app looks for the key alias in Android Keystore without reading its value. It also checks the list of connected tools. Only you can provide missing access. Correct the field and tap Check again.

## Checking input files
Each input must exist, be readable and contain data. The check records its size and SHA-256. Files in the Ideas vault are unavailable. Provide a suitable input and tap Check again. Inputs cannot be supplied automatically.

## Checking the working directory
The directory must exist, support writing and deleting a test file and have at least 50 MB free. Automate all can create a directory inside the app workspace. Otherwise correct the path and tap Check again.

## Checking the deadline
Allow at least 15 minutes plus the assignee’s queue time. The deadline must be in the future. Automate all can move a flexible deadline. To change it yourself, edit the field and tap Check again.

## Server checks with sufficiency and sufficiency-watch

On a configured server, `start` and `retemplate` trigger five checks before handoff. The server reads `task.needs` fields `executor` (defaults to the template agent), `reviewer`, `tools`, `inputs`, `workdir`, `deadline_ms` and `estimate_min`. For tools, `key:NAME` checks the presence of an environment variable without reading its value. `mcp:NAME` checks membership in `MCC_MCP_CONNECTED`.

A missing requirement or a failed check sets `blocked_insufficient`. No handoff is written. A notification offers another check. An unmeasured condition such as no agent history or missing deadline stays unknown. The working directory is mandatory. The server never reads or hashes the Ideas vault at `~/mcc/capture` and `~/mcc/notes`. An input or working directory inside the vault, or containing it, blocks the task.

For the server’s reviewer check, assigning the same person to execution and review blocks the task. An empty reviewer field triggers a warning.

Handoff sets `assigned_pending_start`. The `working` state requires an acknowledgement in the agent reply log plus evidence of a start. Evidence can be an artefact in the working directory, a verified SHA-256 in a `status` reply or a process launched by the service. When `start_timeout_min` expires, the task returns to a blocked state with a single notification. The default timeout is 30 minutes.

- `bash ~/mcc/mcc-exec.sh sufficiency <id> --json` checks current metadata and start status without changing the task.
- `bash ~/mcc/mcc-exec.sh sufficiency-watch --json` runs one watchdog pass. Use `--interval=60` to check every 60 seconds and `--rounds=N` to limit the number of passes. Each `pull` also runs a pass.
- With `MCC_AUTOMATE_ALL=1`, the server reports a block without asking a question. It does not apply automatic fixes.
- The external verdict service returns `READY`, `BLOCKED` or `UNKNOWN`. Any missing requirement means `BLOCKED`. Otherwise an unmeasured check, including an agent with no availability data, means `UNKNOWN`.
- Name one specific assignee. A lane, group, mention, comma-separated list or generic selection such as anyone or everyone is insufficient. This includes `lane:`, `group:` and `@`.
- The watchdog and polling can reserve a task in `assigned_pending_start`. Only an assignee acknowledgement plus evidence of work sets `working`.
- The server publishes `eta_utc` only when the verdict is `READY` and `estimate_min` is available.
- The default acknowledgement timeout is 15 minutes. Its default is `mcc_verdict.ACK_TIMEOUT_MIN_DEFAULT`. Override it with `MCC_ACK_TIMEOUT_MIN`. Missing acknowledgement at expiry causes `blocked_insufficient`.
- The watchdog reports `checked` for all assignments waiting to start, `own` for service or local routes, `external` for external agents and `overdue` for overdue assignments in this pass. A deliberately overdue record outside the queue checks detection. If missed, the watchdog sets `blind=true` and raises an alert.
- Silence beyond `executor_alive_min` means `BLOCKED` with `executor_silent`. No response history (`executor_no_data`) or unreadable availability data (`executor_unreachable`) means the agent is offline and the verdict is `UNKNOWN`.
- `input_sha256` covers requirements, the original text digest and input file digests. If the watchdog detects a change, it clears the acknowledgement and ETA, sets `UNKNOWN` and returns the task to `assigned_pending_start`. A fresh acknowledgement is required.
- An assignee may have one task in `assigned_pending_start` or `working`. A second task fails the capacity check with `executor_busy` and the first task ID. Finishing, failing, cancelling or blocking the first task frees the assignee.

<!-- page: app-nav.md | App navigation -->
## Menu and navigation
In version 0.8.39 the bottom bar opens Capture, Agenda, Vault, Connectors and Settings. Tap the top-left menu for these sections, Vocabulary, Models, Trash and Help. DoT and Files stay in the menu. Tap **+** to add Digital Plate and other programs. To close the menu, tap the header arrow or Android Back. Vault uses one password and contains Ideas. Open Vocabulary from the menu.

Agenda has tabs for Agenda, Tasks and Transfers. On deeper screens, such as task details or task trash, the top Back button appears when there is a previous screen. Android Back is always available. Tap ? for the current help card. If the screen has no card, the app shows menu help. Read the Digital Plate card in Help when using full-screen mode.

- **DoT** keeps a dot visible on a black or white background. Choose 5, 10, 15, 20, 30, 45 or 60 minutes, or let it run indefinitely. Tap the screen to show the size slider on the right, Pause, Back and Start recording. Recording uses the mode selected on Capture. Tap again to hide the controls. With vibration enabled, the timer ends with two gentle vibrations five seconds apart.

## Digital Plate
Open Digital Plate from the side menu. Take a photo or choose one from the gallery. If recognition is unavailable, enter the dish and portion manually. Check the values before saving. The diary entry appears on your phone.

## Connectors
Each supported external service has its own tab. Use the GitHub connector to configure log delivery.
- **Add connector** lists integrations supported by this edition. Choose one to open its tab.
- **Log repository** accepts your repository in `owner/repo` format.
- **Connect your GitHub** saves the repository and token on your phone.
- **Send logs to my GitHub** opens the responsibility notice. Choose Enable or Cancel.

## Service and startup
Automatic startup is off by default. Start the configured service and model manually. The auto-start checkbox beside Start all and in Settings enables `MccService` to keep components running after a reboot or app update. Clear the checkbox to stop the service. The Termux backend installs no service or cron job of its own.

## App map
The ? buttons use 147 screen and section cards bundled in `help.json`. Each card includes an app version, a link to a wiki section, related topics and a SHA-256 digest of its content.

Open Help > Map. Export sends the map to a configured service. Check runs `help-check` and lists problems, changed section files and outdated references (`stale_ref`). Walk runs `help-walk` from Menu and reports how many cards it can reach. Server-side `help-check` checks links and fields.

<!-- page: agenda-protocol.md | Agenda protocol -->

Agenda stores tasks in a single file on a computer. The Agenda screen on the phone groups tasks into quadrants and sends requests to move, reschedule, close, create, edit, pause or delete a task. The computer alone writes to the file. It applies each request or rejects it and returns a receipt. This page describes the protocol for a compatible desktop service.

## Set up Agenda
1. **Capture repository.** Use a private Git repository with a `main` branch. Set the trusted source in `mcc_agenda_board.py` as described under Limits and configure `capture-repo.conf` on the MCC server to use the same repository. The phone needs a token with write access in `~/mcc/gh_token` in Termux. The computer needs read and write access. Keep the repository private because the board contains your tasks.
2. **Agenda file.** Create the file on the computer as described under Agenda file. Configure the exporter and request handler to use the same path.
3. **Board export.** After each edit, the computer builds the board and pushes `board/agenda.json` to `main` in the capture repository. Commit only when the items or source change. A new build timestamp alone does not count as a change.
4. **Request processing.** At regular intervals, for example once a minute, the computer reads new `board/events/<event_id>.json` files, validates each request, applies or rejects it and writes `board/receipts/<event_id>.json` as described under Receipts. The computer compares `device` with its list of known devices and rejects requests from unknown devices.
5. **Phone.** Configure the MCC server in Termux. The app installs the board bridge. Open Agenda and tap Refresh. Choose a board refresh interval or Manual in Settings. The default is five seconds.
6. **Check the connection.** Move an item to another quadrant. Track its status in Requests. When the computer accepts the change, the Agenda file records the new quadrant and the phone shows the item there on the updated board.

On the computer, use a compatible service to publish the board, validate requests against the current task list and return receipts. If you connect a chat, configure it to deliver questions and route replies to the originating conversation. Check the connection on a sample task before using your own data.

## Agenda file
- Use UTF-8 text. The board reads tasks under three level-two headings, `## Reminders`, `## Planned` and `## TODO`. It ignores tasks before the first level-two heading or under other level-two headings. Group items within a section using `### ` headings.
- Write each task on one line, for example `- [ ] Task text <!-- anchor -->`. Use `[ ]` for open and `[x]` for done. An optional `TODO` and date can precede the text, as in `- [ ] TODO 2026-11-11 - Task text`.
- The anchor `<!-- name -->` uses lowercase Latin letters, digits and hyphens and starts with a letter or digit. Give each task a unique anchor so the computer and phone can identify it. The phone displays items with missing or duplicate anchors as read-only.
- Use `<!-- kind: user -->` for a user task or `<!-- kind: auto -->` for automation.
- The computer writes the quadrant marker, for example `<!-- quadrant: Q2; by: user; at: 2026-11-11T20:00:00Z; carrier: <carrier>; event: <event_id> -->`. Q1 is important and urgent, Q2 important and less urgent, Q3 urgent and less important, Q4 neither important nor urgent. Unmarked tasks appear under Unclassified.
- The computer stores the deadline and priority in JSON on the line below the task, `  <!-- agenda-policy: {...} -->`.
- When you close a task on the phone, the computer marks it `[x]` and adds the date and event ID on the next line.
- Tasks created on the phone go into `### From phone` at the start of `## TODO`. Existing tasks follow under `### General list`. The new item has kind `user` and an anchor of the form `agenda-phone-<YYYYMMDD>-<first 8 characters of event_id>`.

A sample file fragment follows.

    ## TODO
    ### From phone
    - [ ] TODO 2026-11-11 - Call the bank <!-- agenda-phone-20261111-0f1e2d3c --> <!-- kind: user -->
    ### General list
    - [ ] TODO 2026-11-10 - Prepare the report <!-- report-q4 --> <!-- kind: user -->

## Board
- Since 0.8.29, `created_at` can carry the creation time and `claimed_at` the time of the current claim. Both use a time zone when the computer supplies a timestamp. In progress counts active claims using `claim_active`. If only a calendar date is available, the phone displays that date.
- The first page of a verified snapshot may carry `row_changes`. `base_sha256` and `target_sha256` identify the complete JSON bytes before and after the change. `target_sha256` matches the page’s `sha256`. The `rows` list gives only the addresses of changed visible rows, using `anchor` and, for steps, `step_id`. The phone checks the base and downloads the full snapshot.
- The computer can publish `board/notice.json` in advance using `mcc-agenda-notice-1` with `notice_id`, `base_sha256` and `rows`. Notice IDs and SHA-256 digests each consist of 64 lowercase hexadecimal characters. The entire document fits in 4096 bytes with up to 64 unique addresses. The early commit announces changes to rows already visible on the previous board. The bridge returns `row_notice` on its first page. When the computer publishes the full replacement, it adds `target_sha256` to the notice in the same commit. If the changes match all announced addresses, `row_changes` returns the same `notice_id`. The bridge skips expired notices and unverified version sequences. The full snapshot remains available without a notice.
- A duration in hours and minutes produces a single precise `deadline.at`. Requests in `mcc-agenda-deadline-1` accept `from` and `to`, including UTC timestamps ending in `Z`. The event ID prevents duplicate writes. At the deadline, an open item receives `feasibility.verdict = overdue`.
- On the phone, Answer here groups questions you can answer in the app. Check in chat shows links to the original chats where available. Waiting for you counts the first group. A change indicator identifies the affected card or step while the phone retrieves and verifies the full snapshot.
- Since 0.8.28, the computer supplies `current_step` (step ID) and `next_action` for claimed items with unique anchors. `missing` lists the stable IDs of unfilled fields. `revisit_at` maps those IDs to UTC times. The computer checks each field again when its time comes.
- For `blocked` and `impossible`, the computer supplies `reason` and `unblocker`. Each entry in `witness_findings` includes `id`, `witness`, `optics`, `subject`, `summary`, `evidence_ref` and `observed_at`. `evidence_ref` identifies the evidence without revealing its path or contents. The responsible system may set `verdict` to `confirmed`, `dismissed` or `partial` after review. The computer omits empty optional parts. The export budget is 512 KiB.
- `board/agenda.json` is a JSON object up to 4 MiB. It contains `format = agenda-export-1`, `projection_format = mcc-phone-board-1`, an `items` list and its `count`. Other fields include `generated_at` (build time), `source_commit` (40-character Agenda commit ID), `source_sha256`, `source_dirty`, `scope`, `unreadable_rows` and the board settings `quadrant_names`, `urgent_within_hours`, `quadrant_order` and `quadrant_order_source`.
- Each item includes `anchor`, `title`, `status`, `kind`, `quadrant`, `deadline` and other fields. The computer uses `item_sha256`, the task line fingerprint, to check whether the item has changed since the phone last saw it.
- The exporter hides items that contain secrets such as passwords, keys, addresses or email addresses. The phone shows a hidden row with no anchor.
- Four optional fields extend the item format. `details` is a string up to 1000 characters or `null`. `paused_until` is a timestamp with a time zone or `null`. `seal` records the agreed conditions and `journal` records progress. The phone can still read older boards without these fields.
- An item stays paused until `paused_until` according to the phone’s clock. While paused, it appears outside the quadrants and Unclassified. When the pause expires it returns to Unclassified without waiting for a new snapshot.
- `seal` is `null` or an object containing `fingerprint` (64 characters), `sealed_at` (timestamp with time zone), `by` (assignee chat name) and `state` (`ok` or `changed`). For `changed`, `was` and `now` hold the affected fields as strings or `null`. Optional `covered` lists up to 20 event IDs already covered by the seal, so a delayed duplicate does not break it. Optional `frontier` is the 40- or 64-character Agenda file commit ID at the time of sealing.
- The seal fingerprint is the SHA-256 digest of the task conditions as canonical JSON. Sort the keys `anchor`, `chat`, `deadline`, `details`, `product` and `title` alphabetically, omit whitespace between elements, encode in UTF-8 and append a newline. The computer computes the digest when an assignee claims the task. It stores the field values alongside the digest to show changes and allow restoration. A quadrant move leaves the seal intact because the quadrant is outside the conditions.
- `journal` contains up to 12 entries, oldest first. Each records `at` (timestamp with time zone), `kind`, `by` (actor) and `note` (up to 200 characters). Allowed kinds are `taken`, `edited`, `canary`, `paused`, `reading`, `resumed`, `reverted`, `stopped` and `released`. The phone rejects other kinds. Optional `event` contains a phone request UUID or a computer-generated ID. IDs use up to 64 lowercase Latin letters, digits and hyphens, beginning with a letter or digit. The same rules apply to `covered`. Optional `affected` lists up to five distinct fields from `title`, `details`, `product`, `chat` and `deadline`. Only `canary` entries may include `strength`. Its values are `change` (a change alone implies no violation), `suspicion` and `violation` (verified). The reference computer currently writes only `change`.
- Optional top-level `chats` lists up to 40 eligible chat names and `products` up to 60 product names. The phone derives missing lists from board items.
- Top-level `formats` lists up to 40 request formats the computer supports, such as `mcc-agenda-pause-1`. If absent, the phone assumes the six operations from 0.8.23 only, covering moves, kind changes, dispatch, deadlines, closure and creation. A missing format disables the corresponding button and displays a compatibility message. The phone sends no such request.
- `automation` may contain `settings` with the computer’s current configuration, following the keys and rules of `mcc-automation-settings-1`, and `enforced`, a list of keys that dispatch applies. The phone labels other keys as inactive.
- The phone validates these fields strictly. An invalid type, oversized string or list, unknown enumerated value or timestamp without a time zone causes it to reject the whole board.
- Since 0.8.25, four optional item fields describe ongoing work. `pulse` reports current activity, `plan` gives the plan and its steps, `thread` contains messages with the assignee and `trimmed = true` indicates that the full content is available in chat. The task `journal` remains separate. Plan and thread events stay in their own fields.
- A malformed `pulse`, `plan` or `thread` affects only that part of one item. The phone shows the item without the unreadable part and explains why. Within these parts the phone ignores unknown keys. An unknown enumerated state, status or kind makes that part unreadable.
- Times in these parts must be valid dates in the current century, in UTC with second precision and a trailing `Z`, such as `2026-11-19T13:38:00Z`. Flags `withheld`, `evidence`, `more` and `hidden_note` may be absent, `true` or `false`. A string is a trimmed, nonempty single line. Text follows the same rules but allows internal LF line breaks. `executor`, `by`, `revised_by` and `given_to` carry chat names up to 80 characters or the value `user` or `agenda`. Never substitute a session ID for a chat name.
- `pulse` includes `state`, `measured_at`, nullable times `taken_at`, `item_event_at` (latest item event), `chat_seen_at` and `until`, and `note` (up to 200 characters or `null`). Allowed states are `working`, `busy_elsewhere` (working on another task), `silent`, `limit` (quota exhausted), `waiting_user`, `waiting_peer` (waiting for another chat) and `run_failed`. `sources` lists up to six checks from `session`, `events`, `mail`, `limits`, `alarms` and `decisions`. Unless the state is `working`, the phone computes idle time from `item_event_at` to now. It reports only checks in `sources`. For example, `silent` without `limits` indicates that the quota was not checked.
- `plan` includes `revision` (integer starting at 1), `state` (`proposed` awaits user approval, `active` is approved), `revised_at`, `revised_by`, `steps` (up to 60 steps in plan order) and `history` (up to 12 entries with `at`, `by` and a `note` up to 200 characters). Adding, removing or reordering steps increments the revision. A status change alone leaves it unchanged.
- A plan step has the following fields.
  - `id` is unique within the plan. Use `s3` for a top-level step or `s3/s2` for its second substep. Allow up to eight levels with numbers from 1 through 999. Include the parent of every nested step.
  - `title` is a string up to 300 characters. `status` is one of `planned`, `working`, `paused`, `blocked`, `waiting_user`, `submitted`, `rework`, `done_claimed`, `confirmed` or `cancelled`. Time fields are `status_at`, `started_at`, `finished_at` and `deadline`, with `null` for missing times.
  - `executor` holds a name as for tasks or `null`. `source` is `chat` for the assignee’s task list, `user` for a user step or `agenda` for a proposed plan.
  - `verdict` is `works`, `fails`, `partial`, `unknown` or `null`. `evidence` indicates whether supporting evidence exists. Without it, the phone marks the assignee’s claim as unverified. `attempts` holds `series` from 1 through 99 and `attempt` from 1 through 3. `question` describes a question or blocker in up to 500 characters.
  - `passport` records the conditions. Its `goal`, `method`, `inputs`, `expected` and `accept` each allow up to 1000 characters. `words` preserves the user’s original wording in up to 2000 characters. `human_accept` indicates whether human acceptance is required. `passport_sha256` records the conditions fingerprint.
  - `attachments` carries metadata for up to 10 attachments. Files stay outside the board. `results` contains up to five results with `title`, `kind` (`report`, `file`, `commit` or `link`) and `ref`. `log` holds up to six records with `at`, `kind` (`attempt`, `started`, `submitted`, `question`, `answer`, `rework` or `note`) and `note`.
- An unstarted step in the chat task list maps to `planned`, one in progress to `working` and a completed one to `done_claimed`. The last state means that the assignee reported completion and verification is pending. Only user acceptance sets `confirmed`.
- Compute the step fingerprint using SHA-256 over canonical JSON with exactly nine keys, `accept`, `deadline`, `executor`, `expected`, `goal`, `human_accept`, `inputs`, `method` and `title`. Use `null` for missing values. Use the same byte representation as for requests, with alphabetically sorted keys, compact JSON, UTF-8 without Unicode escaping and a final newline. The fingerprint excludes `words`, status and the step log.
- `thread` holds the latest 12 messages at most, oldest first. Fields are `id` (event ID), `at`, `from` (`user`, `executor` or `agenda`), `by`, `text` (up to 1000 characters), `step` (step ID or `null`), `intent` for user messages (`none`, `nudge`, `where` or `show_result`) and `delivered_at` for delivery to the chat. `more = true` means the reply continues in chat.
- The item filter also checks every text field in these parts. It hides only the affected content. A filtered step retains `{id, status, withheld: true}`, a message `{id, at, from, withheld: true}` and a history or log entry `{at, withheld: true}`. A filtered pulse note becomes `note = null` with `hidden_note = true`.
- The reference computer caps the export at 512 KiB. Only claimed items or items with an event in the last seven days carry `plan`, `pulse` and `thread`. If the export exceeds the budget, the exporter trims the thread first, then step logs, then step conditions and sets `trimmed = true` on the item.
- Since 0.8.25, the optional top-level `chat_registry` holds up to 200 entries. Each `id` is a stable chat key of up to 32 lowercase Latin letters, digits and hyphens. Keep session IDs out of this field. `name` is the user-assigned chat name up to 80 characters and `former` lists up to 10 previous names. Use the current `name` in every chat field on the board and in the decisions file. The phone displays only `name` and updates saved filters that use an earlier name. A registry error leaves the rest of the board readable.

## Decisions
- Since 0.8.28, a question can include the task `anchor`, `source_chat` (original chat name) and `answer_in` (`mcc` or `source`). All three fields are optional. The phone displays all open questions sharing an `anchor`, each with its own `qid`. After `expires_at`, answer in the original chat. `answer_state = recorded` means the phone submitted the reply and confirmation is pending. An answer or explicit withdrawal affects only that `qid`. `withheld` hides the question content.
- A chat on the computer can ask you a multiple-choice question. If you are away from the computer, you can answer eligible questions on the phone.
- `board/decisions.json` contains `format = mcc-decisions-1`, `generated_at`, `count`, `withheld_count` and `items`. Each item has `qid` (question ID), `client` (`claude` or `codex`), `chat` (name), `asked_at`, `expires_at` and `questions`. Each question has `question`, `header`, `multiSelect` and `options` with a `label` and `description` for each option.
- The service replaces paths, addresses and email addresses in questions with `‹…›`, then applies the board filter. A filtered item keeps only `qid`, `client`, `asked_at`, `expires_at` and `withheld = true`. Answer it in the original chat.
- Replies use `mcc-decision-answer-1` as described under Requests from the phone. Send the indices of selected options because the phone sees filtered text.
- The chat waits for your reply. When you return to the computer or the question expires, the usual selection dialog appears in chat and the question leaves the decisions board.
- Optional `history` lists up to 50 closed questions. Each record contains `qid`, `client`, `chat`, `closed_at` (timestamp with time zone), `by` (`user-phone`, `user-chat`, `auto` or `expired`), `summary` (filtered text of the first question, up to 200 characters or `null`), `choice` (list of filtered labels selected or `null`) and `rule` (automatic reply rule name or `null`).
- Automatic replies are off by default. You choose answers yourself unless you enable this feature with `mcc-decision-rules-1` from your phone. You are responsible for automatic replies. The chat identifies each one as automatic and includes the rule and its date.
- The fixed Always ask me list takes precedence over every rule. It covers production deployments, pushes to public repositories, data or file deletion, money, purchases, payments, secrets, keys, access rights, publications, patents and outgoing mail or messages. Code classifies the words in the question, options and descriptions without a model. Questions hidden by the board filter also require a human reply.
- `auto` in the decisions file reflects the computer’s automatic reply settings. Only `supported` is required. Times include a time zone. Numeric values are nonnegative.
  - `supported` and `enabled` indicate availability and current state. `kinds` lists supported question types. `rules` follows `mcc-decision-rules-1`. `rules_set_at` and `rules_event` identify when the rules were set and by which request. `never` lists fixed exclusions by `id` and `label`.
  - `answered_today` counts automatic replies today. `last` holds either the latest reply timestamp or a record with `at`, `qid` and `rule`.
  - `signature` records `scheme`, `key_id` and `policy_revision` (a nonnegative number or a single-line name up to 200 characters). `ledger` records `scheme`, `version` and `capacity_left` (remaining reply capacity). `note` provides an explanation.
- In a configured desktop service, Ledger decides whether an automatic reply is permitted. It issues a single-use authorization for one question and choice, refers fixed exclusions to the user and denies other unauthorized requests. Meta-Coura signs the reply through a delegate under the user’s rule. A replay has no additional effect. Ledger records an execution receipt and a chain event. Delivery follows the same route as a phone reply. The phone receives the history through the decisions file. If any layer refuses, the question waits for a person.
- `formats` in the decisions file lists the supported formats `mcc-decision-answer-1` and `mcc-decision-rules-1`. If absent, the phone assumes support for answers only.
- Since 0.8.25, a chat can request a manual action such as running a command, possibly as administrator, connecting a drive or signing in. The decisions file lists up to 30 such requests in `hands`. Each contains `hid` (request ID), `client`, `chat` (name), `kind` (`command` or `action`), `title` (up to 200 characters), `command` (up to 2000 characters or `null`, required for `kind = command`), `shell` (`powershell`, `cmd`, `bash`, `wsl` or `null`), `admin` (`true` requires administrator rights), `where` (machine name up to 80 characters or `null`), `why` (up to 500 characters or `null`), `asked_at` (UTC with `Z`) and `anchor` (Agenda task anchor or `null`). A filtered request keeps `hid`, `client`, `chat`, `kind`, `asked_at` and `withheld = true` so you can still identify the requesting chat.
- `hands_history` holds up to 20 closed requests with `hid`, `chat`, `title` (or `null`), `closed_at`, `outcome` (`done`, `declined` by the user, `withdrawn` by the chat or `expired`) and `by` (`user`, `chat` or `agenda`). An error in `hands` or `hands_history` leaves chat questions visible. The phone reports that it could not read the manual requests.
- A chat can close a request once it sees the result. You can also close it with `mcc-hands-answer-1`, described under Requests from the phone.

## Requests from the phone
- Store each request in its own immutable file, `board/events/<event_id>.json`. Reusing an `event_id` with different bytes creates a conflict.
- The common fields are `format`, `event_id` (UUID), `by = user`, `at` (timestamp with time zone), `device` and `seen_source_commit` (commit of the board the phone saw). The phone adds its capture record using `carrier` and `capture_intent`.
- `mcc-agenda-quadrant-move-1` moves an item using `anchor`, `seen_item_sha256`, `from` and `to`. Allowed quadrants are `none`, `Q1`, `Q2`, `Q3` and `Q4`.
- `mcc-agenda-kind-change-1` switches between manual and automatic handling using `anchor`, `seen_item_sha256`, `from` (`null`, `none`, `user` or `auto`) and `to` (`user` or `auto`).
- `mcc-automation-dispatch-1` dispatches automation with `scope = auto` and `seen_count`, the number of automatic items the phone saw.
- `mcc-agenda-deadline-1` changes a deadline using `anchor`, `seen_item_sha256`, `from` and `to`. The last two values must differ. Each is `none` or a timestamp with a time zone.
- `mcc-agenda-close-1` closes an item using `anchor`, `seen_item_sha256`, `from = open` and `to = done`.
- `mcc-agenda-create-1` creates a task with `title` (one line up to 300 characters without `<!--` or `-->`) and `quadrant` (`none`, `Q1`, `Q2`, `Q3` or `Q4`).
- `mcc-decision-answer-1` answers a chat question. Its fields are `format`, `event_id`, `by = user`, `at`, `device`, `qid`, `choices` and `seen_decisions_sha256` (SHA-256 of the decisions file the phone saw). It omits `seen_source_commit`. For each question, `choices` gives a list of zero-based option indices. A single-choice question requires exactly one index.
- `mcc-agenda-pause-1` uses `anchor`, `seen_item_sha256`, `from` and `to`. The last two must differ and each is `none` or a timestamp with a time zone. A `to` timestamp must be later than `at`. `to = none` ends a pause. Pausing clears the quadrant, so the task returns to Unclassified when the pause ends.
- `mcc-agenda-delete-1` uses `anchor`, `seen_item_sha256`, `from = open` and `to = deleted`. The computer removes the task from open items and archives its original line with the event ID.
- `mcc-agenda-edit-1` uses `anchor`, `seen_item_sha256` and a `set` object with one to five fields from `title`, `details`, `product`, `chat` and `deadline`. The creation rules apply to `title`. `details` takes one line up to 1000 characters. An empty string clears it. `product` and `chat` accept `none` or a single line of up to 60 and 80 characters respectively. `deadline` accepts `none` or a timestamp with a time zone. Text must have no leading or trailing whitespace and contain neither `<!--` nor `-->`. Include the deadline in the same edit request to avoid a `conflict` on a second request.
- `mcc-agenda-seal-1` responds to changed conditions using `anchor`, `seen_item_sha256` and `action`. Use `resume` to reseal and continue with the new version, `revert` to restore the sealed conditions or `stop` to release the assignee.
- `mcc-automation-dispatch-2` dispatches selected items only. It uses `scope = auto`, `seen_count` and `anchors` (1 to 50 distinct anchors).
- `mcc-automation-settings-1` sends the entire `settings` object. It contains `mode` (`executor` or `exec_chat`), `exec_chat` (trimmed single-line chat name up to 80 characters or `null`), `how` (`batch` or `single`), `plan_first` (boolean), `allow` (five booleans named `take`, `move`, `close`, `delete` and `write`) and `limit` (integer from 1 to 20).
- `mcc-decision-rules-1` uses `format`, `event_id`, `by = user`, `at`, `device`, `seen_decisions_sha256`, `enabled` (boolean) and `rules` (the complete set of up to 16 rules). It omits `seen_source_commit`. Each rule has an `id` unique in the set (up to 32 lowercase Latin letters, digits and hyphens), `client` (`any` or a chat client in the data), `chat` (`any` or a trimmed single-line name up to 80 characters), `kind` (`yes_no` or `recommended`), `answer` (`yes` or `recommended`) and `after_s` (integer from 0 to 3600, with 0 for immediate replies).
- Since 0.8.25, plan requests identify the revision seen by the phone with `seen_plan_revision`, an integer from 0 to 1000000. Zero means no plan exists yet. If the plan has advanced, the receipt reports `conflict`. Steps are identified by `id`.
- `mcc-agenda-step-create-1` proposes a new step. The computer adds it to the plan. Supply `anchor`, `seen_plan_revision`, `parent` (`none` or a step ID no deeper than level seven), `place` (`current` for immediately after the current step, `end` for last, `before` for before `ref`, `urgent` for first with a message to the assignee), `ref` (a step ID for `before`, otherwise `none`), `title` (up to 300 characters), `passport` (optionally empty, with fields from `goal`, `method`, `inputs`, `expected`, `accept` of up to 1000 characters each and `human_accept`), `executor` (`none` or a name up to 80 characters) and `deadline` (`none` or a timestamp with a time zone).
- `mcc-agenda-step-edit-1` changes step conditions using `anchor`, `step`, `seen_passport_sha256` (the fingerprint the phone saw) and `set` with one to nine fields from `title`, `goal`, `method`, `inputs`, `expected`, `accept`, `human_accept`, `executor` and `deadline`. An empty string clears text. `none` clears the assignee or deadline.
- `mcc-agenda-step-cancel-1` withdraws a step using `anchor`, `step`, `seen_plan_revision` and `mode`. Use `finish_current` to finish the current step and stop, `hand_in` to submit existing work or `stop_now` to set `cancelled` and notify the assignee.
- `mcc-agenda-plan-order-1` reorders steps using `anchor`, `seen_plan_revision`, `parent` (`none` or a step ID) and `order` (2 to 60 distinct IDs of direct children of `parent`, in the new order).
- `mcc-agenda-plan-propose-1` asks the computer to request a plan from the lead chat. It carries `anchor`, `seen_item_sha256` and `hint` (a string up to 500 characters, possibly empty). The reply arrives in `plan` with `state = proposed`.
- `mcc-agenda-plan-accept-1` responds to a proposed plan using `anchor`, `seen_plan_revision` (at least 1) and `action` (`accept` or `reject`).
- `mcc-agenda-step-verdict-1` reviews a step using `anchor`, `step`, `seen_status` (`submitted` or `done_claimed` as seen by the phone), `action` (`accept` or `rework`) and `note` (up to 500 characters, required for `rework`, possibly empty for `accept`).
- `mcc-agenda-message-1` sends the assignee a message with `anchor`, `step` (`none` or a step ID), `intent` (`none`, `nudge`, `where` for a status check or `show_result` to request the result) and `text` (up to 1000 characters, required for `intent = none`).
- `mcc-hands-answer-1` responds to a manual action request with `hid`, `action` (`done` or `declined`), `note` (up to 500 characters, possibly empty) and `seen_decisions_sha256` in place of `seen_source_commit`.
- Withdraw has no request format. You can withdraw a request only while it remains in the phone queue.
- Encode requests as compact JSON with alphabetically sorted keys, no spaces between elements, UTF-8 without Unicode escaping and a final newline.
- Count characters as Unicode code points. A character outside the basic multilingual plane counts as one.
- A single-line value must exclude line separators and control characters. Reject U+0000 through U+001F except tab, plus U+007F, U+0085, U+2028 and U+2029. Apply this check to `title`, `details`, `product`, `chat`, `exec_chat` and each rule’s `chat`. A line separator within a name can split an Agenda record and make the file unreadable.

## Receipts
- `board/receipts/<event_id>.json` contains `format = mcc-agenda-receipt-1`, `event_id`, `event_sha256`, `status` and `reason`. Compute `event_sha256` over the exact canonical request bytes sent by the phone, including the final LF. A copy with CRLF line endings, such as a Windows checkout, produces a different digest.
- `status` can be `accepted` (received and accepted), `applied` (change applied), `conflict` (the item changed after the phone saw it and `seen_item_sha256` no longer matches) or `rejected` (refused).
- For a chat reply, `applied` means the answer was accepted for delivery to the chat. `conflict` means the question is already closed. The reason indicates whether someone answered in chat, the question expired or the user returned to the computer.
- If the computer lacks support for a request or cannot apply it yet, it returns `rejected` and a reason. The phone displays the reason in Requests.
- Until a receipt arrives, the request remains pending. It may already be in the capture repository or waiting for connectivity in the phone queue.
- Optional `received_at` and `applied_at` use the computer’s clock and include a time zone. The phone uses these values in the request timeline or falls back to the time it received the receipt. It rejects a receipt containing a timestamp without a time zone.

## Rules
- Only the computer writes to the Agenda file. The phone reads the board and submits requests.
- Restrict write access to the private capture repository to the phone and computer. The computer trusts this repository and does not check the original phone capture log through a separate channel.
- An item request can be applied only while the item remains unchanged since the phone saw it. On `conflict`, review the fresh board and make the decision again.
- Repeating the same request has no additional effect.
- Creating and closing tasks are user decisions. The computer records each with a date and event ID.
- For every request, the computer checks the item fingerprint against the current file at the moment it applies the action. It cannot rely on a cached response. The freshness threshold adds no further check. The phone shows the snapshot, request and response times and flags requests over the threshold.
- Delivery time is an estimate based on the last five completed requests from this phone. The phone displays the usual delivery time and explains that it cannot guarantee it. Unknown durations stay unknown.
- When the board and decisions files advertise `formats`, the phone sends only those formats. Otherwise it uses the 0.8.23 baseline described above.
- The computer applies pauses, deletion and edits to the Agenda file and logs the event, just as it does for deadlines and closure.
- The computer seals a task when an assignee claims it. While the claim is active, each export checks the fingerprint. A match sets `state = ok`. A mismatch sets `state = changed`, adds a `canary` entry to the task journal and asks the assignee to pause, read the journal and await instructions. The assignee records `paused` and `reading`. From the phone, `resume` reseals the conditions and asks the assignee to continue with the new version, `revert` restores the sealed values and `stop` releases the assignee.
- The computer saves automation settings and returns them in `automation.settings`. `automation.enforced` lists the settings applied during dispatch.
- The computer writes the plan. It takes active work steps from the assignee chat’s task list. Request processing supplies user steps and proposed plans. Plans stay separate from the Agenda file. Accepting a step leaves its task open.
- The chat receives a user message by mail with the device, event ID and request fingerprint so it can check the board event. A mail delivery acknowledgement confirms transport only. It gives the message no authority as a direct instruction in the chat.
- Activity reports require observations from session records, task events, mail, alarm logs or chat questions. When no observation is available, report `silent` without guessing.
- The chat must register a manual action when it asks you to run a command. An unregistered request stays in the chat and will not reach you on the phone. The chat can close it when it sees the result.
- Use the chat name assigned by the user in its app. The computer stores the chat key and resolves the name at export. Registry updates propagate renames while preserving earlier names in the record.

## Limits
- The phone bridge `mcc_agenda_board.py` accepts one trusted capture repository on `main`. This distribution sets `REMOTE = None` and stops before exchanging data. Configure the trusted repository in the bridge code and use the same repository in your capture configuration. Changing an app setting alone is insufficient.
- Delivery uses Git. While offline, requests wait in the phone queue and the last board remains visible.
- Configure the computer separately as described in Set up Agenda.
- The bridge accepts up to 16000 Base64 characters per request, about 12000 bytes.
- A `canary` asks the assignee to pause through a message and a rule. It places no lock on edits.
- The automatic reply system receives selection dialogs only. The bridge does not carry command permission prompts.
- Each authorization record supports a finite number of automatic replies. When `auto.ledger.capacity_left` reaches zero, replies stop until the user renews the authorization.
- An automatic reply rule arrives from a known device through the private repository like any board request. This does not prove a person created it. Automatic replies offer no protection against a compromised phone.
- The automatic reply signature has no dedicated answer request type. By agreement, the signed record carries the question and selected option in its text.
- The computer cannot interrupt a chat turn in progress. An `urgent` step goes first in the plan. `stop_now` sets a withdrawn step to `cancelled`. The assignee sees the change at its next step.
- The board lists step attachment metadata only. It does not transfer files.
- Phone messages have no command to authorize continuation. No verified route gives a message from the phone the same authority as a direct user instruction in the chat.
- The phone receives filtered command text for manual requests. Paths and addresses appear as `‹…›`. Review and run the complete command from the chat that requested it.
