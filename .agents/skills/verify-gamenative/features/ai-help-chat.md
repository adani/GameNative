# Local AI Help chat

Local AI Help chat lets a user set up an AI backend (BYO server or built-in mock agent), start a local conversation, exchange messages and inspect structured action cards (`Suggested settings`, `Game file patch`, `Component build`, outcome prompt), persist chats on-device, and delete conversations.

## Sub-features

- `ai-help-setup-gate` displays `Set up your AI server` with `Configure AI Server` and `Try built-in mock agent` when neither a server URL nor the built-in mock is configured.
- `ai-help-new-chat` creates a titled local conversation from `New chat` and opens the chat view.
- `ai-help-send-reply` sends a user message to the configured BYO mock server (`POST /v1/handoff`) and renders the `GameNative AI` response and structured cards.
- `ai-help-outcome` records user feedback via `Did this fix the problem?` (`It worked` / `Still broken`).
- `ai-help-persist-delete` persists conversations as JSON under `files/ai_help/conversations/` across reopening `AI Help`, and deletes a conversation via `Delete conversation`.

## How to get to it (user POV)

- From the library, tap `Menu` (`contentDesc: "Menu"`) and choose `AI Help`.
- From a game's options panel (`GameOptionsPanel`), choose `Get AI help` (requires an installed game in the library).

## Driving it with control-gamenative

Preconditions:

- GameNative is running in the library after `Skip login` with clean app data.
- Start the local mock server in sync mode: `control-gamenative mock-server start --port 8787 --mode sync --scenario auto` (add `--reverse-device "$DEVICE"` for a USB device).

- **Verify unconfigured setup screen.** Open `System` -> `AI Help`. Run `control-gamenative tap --device "$DEVICE" --label "Menu"` and `control-gamenative tap --device "$DEVICE" --label "AI Help"`. `Set up your AI server`, `Configure AI Server`, and `Try built-in mock agent` appear.
- **Configure BYO mock server from setup gate.** Tap `Configure AI Server`, set the URL (`Use emulator URL (10.0.2.2:8787)` on an emulator or `http://127.0.0.1:8787` with `adb reverse`), and tap `Save`. Run `control-gamenative tap --device "$DEVICE" --label "Configure AI Server"`, `control-gamenative tap --device "$DEVICE" --label "Use emulator URL (10.0.2.2:8787)"`, and `control-gamenative tap --device "$DEVICE" --label "Save"`. The empty conversation list appears showing `No conversations yet`, `New chat`, and the server host subtitle (`10.0.2.2:8787`).
- **Start a new chat.** Tap `New chat`, enter `Smoke Test Game`, and confirm `New chat`. Run `control-gamenative tap --device "$DEVICE" --label "New chat"`, `control-gamenative tap --device "$DEVICE" --label "Topic or game name"`, `control-gamenative type --device "$DEVICE" --text "Smoke Test Game"`, and `control-gamenative tap --device "$DEVICE" --label "New chat"`. The chat opens with header `Smoke Test Game` and composer placeholder `Write a reply`.
- **Send message and verify AI reply.** Focus the composer, type `Please send a patch for crash`, and tap `Send`. Run `control-gamenative tap --device "$DEVICE" --label "Write a reply"`, `control-gamenative type --device "$DEVICE" --text "Please send a patch for crash"`, and `control-gamenative tap --device "$DEVICE" --label "Send"`. Wait until `control-gamenative layout --device "$DEVICE" --find "GameNative AI"` succeeds. The chat renders the user message, a `GameNative AI` response, a `Game file patch` card, and the `Did this fix the problem?` prompt.
- **Capture chat and side-effect proof.** Run `control-gamenative evidence --device "$DEVICE" --feature ai-help-chat --step 01-chat-reply`. The screenshot and layout JSON show `Smoke Test Game`, `GameNative AI`, and `Game file patch`; `01-chat-reply.mock-server.log` shows `POST /v1/handoff HTTP/1.1" 200`; `01-chat-reply.app-files.txt` lists a `.json` conversation file under `files/ai_help/conversations/`.
- **Confirm persistence from list view.** Return to the `AI Help` list and reopen the conversation. Run `control-gamenative tap --device "$DEVICE" --label "Back"` and `control-gamenative layout --device "$DEVICE" --find "Smoke Test Game"`. Reopen it with `control-gamenative tap --device "$DEVICE" --label "Smoke Test Game"`. The saved messages and `Game file patch` card are still displayed.
- **Delete conversation.** Tap `Delete conversation` (`contentDesc: "Delete conversation"`) and confirm `Ok`. Run `control-gamenative tap --device "$DEVICE" --label "Delete conversation"`, `control-gamenative tap --device "$DEVICE" --label "Ok"`, and capture final proof with `control-gamenative evidence --device "$DEVICE" --feature ai-help-chat --step 02-deleted`. `No conversations yet` returns and `02-deleted.app-files.txt` shows no conversation JSON files.

## Gotchas

- `Send logs`, `New debug run`, and `Ask for a custom fix` require a conversation attached to an installed game (`appId != null`). Standalone chats created via `New chat` have those game-bound buttons disabled; do not claim `Send logs` or `Apply patch` on-game execution was verified without an installed game.
- When running `tools/ai-agent-mock-server/server.py` with `--mode async` (its default), the chat enters `Waiting for a reply` / analysing state and polls `GET /v1/jobs/<id>` every few seconds; use `--mode sync` for deterministic fast runs or wait for `GameNative AI` to appear in `layout` when verifying async polling.
- Keywords in `--scenario auto` control which structured card the mock server returns: `patch` or `registry` -> `Game file patch`, `component` -> `Component build`, `files` or `list` -> folder/files request card, `error` or `fail` -> retryable failure card, default -> `Suggested settings` (`DXVK_HUD=fps`).
- The confirm button in the delete dialog is labeled `Ok` (title case, not `OK`).
