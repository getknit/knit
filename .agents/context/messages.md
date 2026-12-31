# Messages, the composer and attachments — which decision governs which symbol

The symbol → ADR routing for what a message carries and how the chat shows it: link previews, location, drafts,
formatting, quoted replies, saved files, search, picture and video attachments, offline translation, and the chat's
blob-size subscription.

Each entry names the symbols that trigger it and the ADRs to read (`.agents/memory/decisions.md` maps an id to its
file, amendments included). An entry is an index into its ADRs, not a substitute: where they disagree, the ADR wins
and the entry is fixed. `grep` this file for every symbol you touch; `AGENTS.md` routes here instead of carrying these
lines.

## Entries

- **When touching typing cues — `MeshManager.sendTyping`, `InboundPipeline.handleTyping`, `TypingTracker`,
  `ChatViewModel.onUserTyping` / its typing combine, or `SettingsStore.typingIndicatorsEnabled`:** READ ADR
  2026-10.97vs. A cue goes over the radios and, for a DM or group, as a spool sig beside them (spec §7.8); the
  Typing indicators switch (on by default) stops both and hides cues already showing, and a cue from a blocked
  sender or in a message request is never shown, whatever plane carried it.
- **When touching read receipts on the screens — `ChatViewModel.onRowsSeen` / the screen's `READ_DWELL_MS` visibility
  collector, `NotificationActionReceiver.handleMarkRead`'s read report, `DeliveryStatus.Read`, `deliveryTint`,
  `KnitIcons.ReadTick`, `ChatRow.read` / `readCount`, `ChatListViewModel.withReadTicks`,
  `MessageDetailsUiState.readAt` / `readBy`, `MessageReceiptRepository.observeReadCounts` / `readersOf`, or
  `SettingsStore.readReceiptsEnabled`:** READ ADR 2026-11.z6jw (and ADR 036 for the delivery split it extends). A row
  counts as read once half its bubble has stayed on screen in the foreground chat for 600 ms, or Mark read clears it;
  the UI only reports seen ids (`MeshController.onMessagesRead`), and the mesh decides whom it tells. The switch is
  reciprocal: off, nothing shows read anywhere, though incoming reads are still recorded. A group shows read only once
  every current member has; a DM once its peer has. The wire, `ReadSync` and LoRa halves are in
  `.agents/context/crypto.md` and `.agents/context/lora-bridge.md`.
- **When touching the bridged board rooms — `Conversations.MESHCORE_PUBLIC` / `isBridgedRoom`, `ConversationKind.MESHCORE` /
  `isBridged`, `InboundPipeline.deliverMeshcorePost` / `heardPostLock`, `MeshPostSink.onMeshcorePostHeard`, `MeshcorePost`,
  `MeshPostOrigin.MESHCORE_NODE`, `meshcoreSpeakerKey`, `FrameId.forMeshcorePost`, `MeshController.sendPublicPost`'s room,
  `PublicChannelAnswer`, `PublicPostEnd`, `MeshManager.markPublicPostEnded`, `MessageRepository.markPublicPostEnded`,
  `BridgedRoomQueries`,
  `DeliveryStatus.NotSent` / `Unconfirmed`, `bridgedBoardOf` / `roomFactsFor`, `meshcoreRoomClashKeys` / `meshcoreNameClashes`,
  `meshcoreAuthorLine`, `MessageDetailsViewModel`'s sender, `MeshOrigin.meshcore` /
  `nameClash`, `NotificationChannels.MESHCORE`, `SettingsStore.meshcorePostConsented` / `meshcorePostConsentPosition` /
  `setMeshcoreRoomEnabled`, `ChatViewModel`'s `meshcoreSharesPosition`, the room's replies and mentions
  (`MeshcoreMentions`, `MeshcorePost.mentionedAs`, `ui/chat/meshcoreReplyPrefix`), its quoted replies (`MeshcoreQuotes`,
  `InboundPipeline.meshcoreQuote`, `rebuiltQuote` / `QuoteVerifier.rebuilt`, `PublicPostReply`, `quoteViewFor`'s
  `meshcoreAuthor` / `meshcoreQuoteView`), or a
  reader that turns `originNode` into a label:** READ ADR 2026-11.gsqu's Stage 6 amendment (part 6b), its 2026-11-19
  amendment and its 2026-12-05 amendment, then "The Meshtastic
  room" and "MeshCore's Public channel" in `lora-bridge.md`. Every rule both rooms share reads the one predicate. A MeshCore
  room post is always a stranger's: the fixed sentinel `originNode`, never resolved, never `!hex`, named by its own claim or
  "Unnamed", moderated with its name, marked when the name reads as someone the user knows, keyed `mc:`+SHA-256 in the
  shade; its row id is the post's stamp and raw text, ordered by arrival; both rooms deliver under one lock and count heard
  rows as strangers' in the room sweep. Every MeshCore author is marked on a single-line surface (`chat_meshcore_name_claimed`
  in the previews, the pinned bar, the details screen and the shade), whatever it matches; the bubble draws the name with
  a "Same name as someone you know" line when it reads, by `NameKey`, as "You", ours, our board's or any name the screens
  render for a person. The details screen reads `writtenBy`. No Knit frame's reaction lands in either bridged room. The MeshCore room takes MeshCore One's reaction text (ADR 2026-11.gsqu's 2026-11-21 amendment: `MeshcoreReactions`, `messages.meshcoreTag`, `InboundPipeline.deliverMeshcoreReaction`, `ReactionRepository.applyMeshcore`, `MeshManager.sendMeshcoreReaction`, `ChatViewModel.reactMeshcore`): it lands on the one post its tag names, under reactor `mc:` + the claimed name, bounded per post and per phone, and is drawn by `ReactionDao`'s `meshcoreRoom` clause and named by `ui/reactorLine`, inert and marked. Each room is gated and titled by its own kind's facts (`perKind`), posts by room
  through its own kind's board and consent, and an own MeshCore post that ended without airing reads "Not sent" or "May
  not have gone out" off its row, never resent. A MeshCore reply posts MeshCore's own `@[name] ` ahead of the words,
  counted and screened with them, while our row keeps the words and the quote for its card (only when the prefix aired);
  a `@[name]` token naming the user's board, by `NameKey`, is bound to us and
  notified on the Mentions channel under the speaker; no other token draws as a mention. A heard quoted reply (MeshCore
  One's `@[Name]\n>start..\nwords`, mc-webui's `@[Name] >quote\nwords`) stores its words as the body and its quote in the
  `replyTo*` columns: rebuilt from the one held post it fits (by `NameKey` and the quoted start, within
  `PLACE_WINDOW`), else kept as written, cleaned and screened alone under an empty `replyToId` that jumps nowhere; its
  card names a stranger by `meshcoreAuthorLine`, "Unnamed" while the row is hidden. Regression: `MeshcoreMentionsTest`, `MeshcoreQuotesTest`, `ConversationsKindTest`, `MeshcorePostIdTest`,
  `InboundPipelineTest`'s MeshCore block, `MeshManagerTest`'s MeshCore posts, `MessageDaoTest`'s sentinel and ended cases,
  `MessageRetentionTest`, `ChatViewModelTest`'s and `ChatMeshRoomTest`'s MeshCore room, `ChatListViewModelTest`,
  `LoraReachTest`, `DeliveryStatusTest`, the notification tests, `LoraRadioViewModelTest`, `LoraPlaneWiringTest`.
- **When touching what a message request fetches — `Conversations.isAccepted` as read by `AcceptanceSnapshot`,
  `InboundPipeline.notifyPendingRequests`, or any attachment want in a conversation nobody accepted:** READ ADR 009
  and ADR 2026-11.qu98. A request's row is stored and acked, but its attachment is not fetched, echoed or pulled off
  the spool until the conversation is accepted (or a row naming the same hash is ours, tapped or accepted); Accept
  re-arms at once. Symbols: `.agents/context/blobs.md`.
- **When touching `linkpreview/`, `net/`, `mesh/protocol/LinkPreviewBlob`, or anything that opens an
  Internet socket outside the spool plane:** READ ADR 2026-09.n752 (and 2026-09.7x8k: a send holds up to 5 s
  for the card its link is fetching, or the share sheet never carries one; a LoRa thread takes a card exactly
  as it takes a photo — no `loraCarry` gate on the fetch). A link preview is a card the
  **sender** fetches and sends as an ordinary attachment under its own MIME (no wire field, no DB change); the receiver
  never fetches, both ends screen the card's picture and text into one verdict, and the fetch is gated on
  `net/InternetGate` (a validated route, never the NAN link), bound to that `Network`, https-only, with a
  private-address DNS guard. `okhttp3` stays confined to the three files `rules/mesh.md` names.
  Anything new that can open an Internet socket, or a default that turns one on, must keep
  `scripts/egress-check.sh` green: a fresh install with default settings sends no byte over IP (the "Egress
  check" section of `.agents/context/testing.md`).
- **When touching which words of a message are a tappable link — `findUrls` / `UrlSpan` (`ui/chat/MentionText.kt`),
  the links `annotateMessageBody` draws, `ChatMediaViewModel.linkItems`, `statusLinks` / `annotateStatus`, or any new
  surface that links a peer's words:** READ GitLab #385. `findUrls` is the one rule, and every surface reads it, never
  a pattern of its own (link previews pick from it, `linkCardFor` matches against it, `VerbatimSpans` protects it). A
  link ends at any control, Unicode space or separator, format character or blank-drawing letter, or at `<` / `>`,
  named by general category so the desktop JDK and ART agree. A link stays plain text when its authority holds `@`,
  `\` or anything outside printable ASCII (so an internationalised host is neither tappable nor previewed), or when a
  directional embedding, override or isolate comes earlier in its paragraph. A profile status adds only its own rule
  on top: `https://` alone, the scheme lowercased. knit-ios's `LinkText.swift` mirrors `findUrls` and owes the same
  rules. Tests: `MentionTextTest`, `StatusLinksTest`, `LinkPreviewPolicyTest`, `ChatMediaViewModelTest`, and on ART
  (ICU folds case and reads `\s` its own way) the instrumented `text.ArtLinkRulesTest`.
- **When touching how a long link is drawn — `ui/chat/ShownBody.kt` (`shortenLinks`, `ShownBody.start` / `end`,
  `MAX_WHOLE_LINK`, `SHORT_LINK_LENGTH`), or anything that indexes the text `annotateMessageBody` returns:** a bubble
  shortens a link over 60 characters, so a tracking link under a tall picture (ADR 2026-12.k5bq's narrowed bubble) takes
  a few lines, not a screenful. Drawing only: a tap, Copy, search and the wire read the whole body, and a link in a
  monospace span is drawn as written. The host is never cut (one that starts with neither a letter nor a digit, as in
  `https:///evil.example`, leaves the link whole), `http://` always shows, and `https://` is dropped only after a plain
  break and where the rest cannot be reordered in a right-to-left message (#385). The ellipsis carries a left-to-right
  mark, which keeps it at the link's end there. Mentions and styles index the written body and go
  through `ShownBody.start` / `end`. Message details draws the body whole, with no line limit, since it is where the full
  link can be read. Tests: `ShownBodyTest`, `MessageDetailsScreenContentTest`, the `MessageBubblePhotoLongLink`
  screenshot.
- **When touching `translate/`, `ui/translate/`, `di/TranslateWiring`, `BuildConfig.TRANSLATE`, the `translate-native`
  pin, `TranslateDirections.kt`, `MessageDao.setTranslation` / `recentOwnSends`, `SettingsStore.translateTarget`,
  `MessageEntity.draftTranslatedFrom`, `LanguageRegistry` / `DeclaredLangs`, a frame's `lang` / `reads`,
  `SettingsStore.translationEnabled` or `scripts/translate-*`:** READ ADR 2026-10.t2h6
  (offline translation) and its 2026-10-23, 2026-10-29, 2026-11-01, 2026-11-02, 2026-11-04 and 2026-11-08 amendments,
  and ADR 2026-11.tj49 (`Resolution.contested`, `TranslateTarget.forReader`): sure words and a contrary declared language
  each stand for the reader they give somewhere to go, the words first; a declaration that overrules them is guessed. It is on
  in every build since 2.11.0 and off in the slim APK or under `-Ptranslate=false`. The runtime, slimt and CLD2
  behind `TranslateJni`, is the `app.getknit:translate-native` AAR that the separate knit-translate-native
  repository builds reproducibly and publishes to Maven Central: `:app` compiles against it everywhere and packages
  it only under the flag, so no build here compiles native code. Upstream pins and our patches to them live in that
  repository; `-Pknit.translateNative=<checkout>` builds it from source in place of the artifact. Languages are
  registry codes (`TranslateLang`); the directions are generated (`scripts/translate-model.py --write`, never
  hand-edited, which checks each model's decoder depth against its weights), every one to or from English with no
  pivot: en, es, fr, uk, de, pt (one model for pt-BR and pt-PT; uk-en is "tiny", 2 decoder layers). `LanguagePolicy`
  treats a sure CLD2 read the text's own letters contradict (English over ñ or ¿, Serbian over Ukrainian's і) as
  unsure, never as the language the letters suggest. A translation is the reader's, on tap, into the reader's
  language (`TranslateTarget`, `ReaderLanguages`: Settings, then the system list unless its language is English, then
  what they write, a composer-translated send counted by its draft's language, never the app's language: the
  2026-11-02 amendment, DB v31), kept on the row (DB v27, `setTranslation` only; the chat list previews it behind
  `PreviewMark.Translated`), never on the wire and never logged; it is screened by `ScopedTextModerator` in the
  message's scope. The author's own declaration (`lang` / `reads`, `LanguageRegistry`
  indices, append-only wire law) is the one thing carried: a label for the resolver and the composer's hint, never a
  trust input. Settings › Chats › Translation (`translationEnabled`, on by default) gates all of it: off, nothing is
  offered or drawn and nothing is declared on the wire. The composer may also translate the sender's own draft (`ComposePolicy`, `translateNow`, the ADR's
  amendment): one tap replaces the draft, which the person reads and may edit before sending, never automatically.
  Each loaded model lives on a thread of its own that ends with it (`SlimtEngine`): slimt caches ruy's packed weights
  per thread by address and never clears them, so a reload on a reused thread reads the old model's packs.
- **When touching `TranslateDirection.pin` / `ofPin`, `ModelArchive`, `ModelBundleSink`, `TranslateTransferModels`,
  `TranslateModelStore.bundle` / `receiver` / its `incoming/` sweep, `SttModelInstaller.adopt`, or the chat's
  `DirectSendSheet` / `TranslationModelsBody`:** READ ADR 2026-11.ejn8 (models sent to a contact over Direct Send).
  The bundle is a deterministic tar the receiver writes from its own pins and compares against, never parses; staging
  is named locally; a models offer is never answered automatically; there is no capability bit, so a build without
  translation takes the archive as a file. See also `context/direct-transfer.md`.
- **When touching `location/`, the chat overflow's "Send location" item, or anything that reads the device's
  position:** READ ADR 2026-09.tss4. A shared position is a `geo:` line in the message body (no wire field,
  no capability bit); it is read only between the pin tap and the send, by `ChatViewModel.startLocation`,
  the one collector of `LocationSource.fixes`, and `location/AndroidLocationSource` is the one
  `android.location` importer (detekt-enforced). Never ask for the grant at onboarding.
- **When touching quoted replies — `ReplyRef`, the `replyTo*` / `replyCheck` / `replyToFlagged` columns,
  `data/message/QuoteCheck.kt`, `data/QuoteVerifier`, `InboundPipeline.deliverChat`'s quote path, `MessageDao.depthOf`,
  or `ChatViewModel.quoteViewFor` / `ChatScreen`'s `QuotedMessage`:** READ ADR 2026-10.gpa3. A quote is the sender's
  claim: the receiver judges it against the original it holds (same id, same thread, same author), rebuilds it from that
  original by the composer's own `quoteSnippet`, and stores the verdict, judged on whichever of the two lands second,
  through a once-only conditional update — never a whole-row upsert. A quote of words an edited original no longer has
  keeps the reply's own snapshot instead, screened on arrival, under `REPLY_CLAIMED` (ADR 2026-12.awwd), and an edit
  rewrites no settled quote. A reply quoting words flagged on this phone is
  hidden like a flagged body (`hiddenByFilter`, non-transitive). The author is always the reader's own label for the
  id, never `ReplyRef.author`; our own replies are never rewritten. `quoteViewFor` names each `geo:` token in a quote
  by `GeoUri.describe` and never prints it, as every other line that names a message does (#373). Regression:
  `QuoteCheckTest`, `QuoteVerifierTest`, `mesh/lab/QuoteLabTest`,
  `ChatViewModelTest.aReceivedQuoteNamesAPositionAndShowsNoneOfItsQuery`.
- **When touching message edits — `data/message/EditRules.kt`, `MessageContent.ed` / `MessageContentV2` label 22,
  `MessageEntity.editSeq` / `editSentAt` / `editedAt` / `editId` / `editAcked` / `editSent`, `MessageDao.applyEdit` /
  `applyOwnEdit` / `rewriteUnsent`, `pending_edits` / `PendingEditRepository`, `edit_seen` / `EditSeenRepository`,
  `MeshController.editMessage` / `EditOutcome`, `MessageEntity.REPLY_CLAIMED` / `claimedQuote` / `QuoteState.BeforeEdit`,
  `Notifier.reviseMessage` / `messageNotificationKey`, `ChatRow.editedAt` / `editable`, `QuoteView.edited`,
  `EditingMessage` / `EditPreview` / `ChatViewModel.saveEdit`, `MessageDetailsUiState.editedAt`, or
  `BuildConfig.MESSAGE_EDITS`:** READ ADR 2026-12.awwd. An edit is an ordinary sealed `chat` frame (DMs and groups
  only) that replies to the original and carries `ed`, the author's edit number: a build with this change applies it
  in place, an older one stores it as a reply quoting the original, and no capability bit gates it. Every phone keeps
  the edit `EditRules.wins` names, compared on the author's raw stamps (the ADR's one exception to ADR 2026-09.gdhp),
  and admits one only from the original's author in its thread, inside the arrival bound on its own clock. An edit is
  applied inside the door's own commit, held in `pending_edits` when it beats its original, acked by its id, and
  re-sent by the sender while unacked; `sealedContent` never sets `ed`. The new words are screened again, the stored
  translation goes, a reveal is keyed on the edit, no quote is rewritten (a quote judged after the edit keeps the words it
  answered under `REPLY_CLAIMED` when the original no longer has them), and a notification line is rewritten or
  withdrawn, never added. The edit in progress, the reply and the mention bindings are saved with the field's words
  (`ComposerSession` / `rememberComposerSession`, `rememberComposerMentions`), so a rotation, a screen opened over the
  chat or process death never hands the edit's words to the draft row or to Send; while an edit holds the field
  (`ComposerSession.holdsDraft`) neither the draft nor a typing cue sees them, the draft's translation is put aside
  (`DraftTranslationMark`, `ChatViewModel.abandonDraftTranslation`), Reply is not offered, and the draft put back as
  it ends sends no cue (`ChatViewModel.onDraftPutBack`). An edit ends by itself when its stored row is deleted or can
  no longer be edited (`ChatViewModel.canStillEdit`, never the loaded window) and when its save lands (`editDone`,
  buffered for a screen being recreated, keyed on the message). A stored draft is never put into an edit
  (`ComposerSession.putBackStoredDraft`), and a send that lands during one clears the edit's stash, not its words
  (`ComposerSession.onDraftSent`). Sending sits behind `-PmessageEdits` (on in every
  build from 2.15.0); receiving is never gated. Tests: `EditRulesTest`, `MessageEditDaoTest`, `PendingEditRepositoryTest`,
  `MessageNotifierTest`'s edit cases, `MessageBubbleMenuTest`, `ChatScreenContentTest`'s edit and recreation cases,
  `MessageDetailsScreenContentTest`, `InboundPipelineTest`'s and `MeshManagerTest`'s edit blocks,
  `EditLabTest`.
- **When touching `data/draft/`, what the composer keeps between visits, or the chat list's `Draft: …`
  preview:** READ ADR 2026-09.qtg9. An unsent draft is a row in the encrypted DB (never the DataStore —
  it is message text), written debounced on the *application* scope, and handed to the composer exactly
  once by `consumeRestoredDraft()`; nothing is persisted before that hand-over, because the field reports
  itself empty the moment it composes. The list shows it in place of the preview only while
  `updatedAt` beats the newest message, and never touches the row's time or sort. Text and its style ranges only
  (the 2026-10-24 amendment): the staged attachment, the reply quote and the mention bindings stay draft-local to the
  screen.
- **When adding a control to a chat, or a button or row that opens one (`rememberChatSettled`, `noTapsUntil`):** a chat
  sits out taps until half a second after it is on screen with its draft back. The second tap of a double tap on what
  opened it lands in it: on Start chat it sent the waiting draft or opened the photo picker, in the share picker it sent
  the share, and on a row it can reach a card's Join or Decline (#418). `noTapsUntil` covers the thread and the notices
  above it, where a drag still scrolls. Beside the field, the round button, the paperclip, the mic and Translate each take
  `settled`, and a new one that sends, leaves the chat or opens the microphone takes it too. The field and the top bar
  never wait. The wait counts from the draft's hand-over, since that turns Attach into Send. The camera, the review and
  the photo editor replace `ChatScreenContent`, so it starts again on the way back. An instrumented test that taps in a
  chat it has just opened waits for `chat_send` to be enabled (`awaitEnabled`, `requireEnabledTag`). Tests:
  `ChatSettledTest`, `ChatScreenContentTest`.
- **When touching message formatting — `mesh/protocol/StyleSpans` (`BodyStyle`, `StyleSpan`, `StyleRunsSerializer`),
  `ChatContent.styles` / `MessageContent.styles` (key `"s"`), `MessageContentV2` label 17, `messages.styles` /
  `drafts.styles` / `StyleStore`, `ui/chat/ComposerStyles`, or the styles `annotateMessageBody` draws:** READ ADR
  2026-10.p95v. Formatting is UTF-16 style ranges beside a plain body, carried as one CBOR byte string of LEB128
  varints whose type is frozen. An unformatted message costs zero bytes, and a test pins it. The receiver normalises
  once, in `deliverChat`, against the clamped body, and takes a sealed message's styles only from its plaintext.
  Only the bubble draws them; every other surface reads the plain body. Markdown-lite (deferred) is a composer input
  method, so receivers never parse markdown. There is no capability bit; a spoiler (code 4, reserved) would need one.
- **When touching which mentions a bubble styles — `vouchedMentions`, `ChatRow.styledMentions`,
  `PeerLabelIndex.mentionTexts` / `PeerDirectory.mentionTexts`, the mentions `annotateMessageBody` is handed, or any new
  surface that styles a mention:** READ ADR 2026-11.p6dk (and ADR 058 for the label, ADR 2026-10.6h2g for `@everyone`).
  A received entry is styled only under the reader's own label for its id, or that label grown by the id's own alias
  tokens; `@everyone` only in a group, for a roster member or us; our own rows and the MeshCore room keep every entry.
  The name rule reads at most `MAX_VOUCHED_IDS` distinct ids a row and no name past `MAX_VOUCHED_NAME`, and runs only in
  a thread's newest `MENTION_WINDOW` counted rows (`mentionWindowEdge`, `MentionWindowQueries.observeMentionWindowEdge`,
  over every stored row, never the loaded page; ours and blocked senders' never count), so a crafted list or a flood
  stays cheap to draw. The edge query's whole-thread scan is #361.
  It runs in `ChatViewModel`'s fold, never at receive time; `ChatRow.mentions` keeps every entry for translation's
  protected spans, and notifications and "mentions me" read the node id alone. knit-ios mirrors it:
  `vectors/mention-vouch-v1.json` (`MentionVouchVectorTest`) pins the cases and the labels. Regression:
  `MentionTextTest`, `PeerLabelsTest`, `ChatViewModelTest`.
- **When touching the bubble long-press menu (`ReactionPicker`, `pickerPosition`), the "+" emoji sheet
  (`EmojiPickerSheet`), the Delete confirmation or anything else a long-press opens, or `ui/chat/MessageMenuOverlay`
  (`MessageMenuHost`, `MessageMenu`, `InWindowSheet`, `InWindowAlertDialog`):** READ ADR 2026-11.pk9u. They draw in the
  chat's own window so the soft keyboard stays up and the chat does not reflow; a `Popup`, `ModalBottomSheet` or
  `AlertDialog` there is a window of its own and closes the keyboard. The host draws a menu's content apart from the
  bubble, so a value that arrives after it opens (the Translate offer) is read inside the content, never captured: a
  capture that changes in the frame the layer first composes is lost. Anything tappable inside the bubble takes the
  press from the bubble's own long press, a link in the text included: give it an `onLongClick`, or where it has no such
  parameter (a link, a `TextButton`) put `longPressOverTaps` (`ui/components/`) around it, never both. Tests: `ChatScreenContentTest` (one root,
  composer still focused), `MessageBubbleMenuTest` (a late Translate offer).
- **When touching the per-chat mute — `ChatMute` (`silences`, `personalMention`, `active`, `labelStyle`), `MuteFor`,
  `ChatMutes` / `ChatMuteStore` (the `chat_muted_until` key), `SettingsStore.chatMutes`,
  `InboundSettings.chatMutedUntil`, `ChatMuteHandle`, `InboundPipeline.muted`, `ui/components/MuteChoices.kt`, or a
  `canMute` / `mutedUntil` on a screen:** READ ADR 2026-11.sp7k. A mute gates only the notification post, in the
  pipeline's two funnels (`notifyWithBody`, `notifyMention`): the post is still stored, acked, counted unread and
  read-receipted, and calls, file offers, update asks and the request heads-up are untouched. A personal mention gets
  through a muted group or commons only (`@everyone` and a bridged room's `@[Name]` never). Every surface reads a
  deadline through `ChatMute.activeUntil` / `active`, so a lapsed entry is no mute; `Long.MAX_VALUE` is Always. In
  the settings DataStore and carried by a backup; a contact removal, a group leave and a commons leave clear it, a
  thread delete does not. Tests: `ChatMuteTest`, `ChatMuteStoreTest`, the mute block of `InboundPipelineTest`,
  `ConversationListItemMuteTest`, `MuteNotificationsRowTest`.
- **When touching `data/pin/` (`PinEntity`, `PinDao`), `PinRepository`, `ChatViewModel.pinned` / `setPinned`,
  `senderName` or `ChatScreen`'s `PinnedBar`:** READ ADR 2026-10.2r7e. Pins are local to this phone: nothing is
  framed or enters custody, and the bar jumps through the quote-jump path. A row exists only while its message is
  pinned (an unpin deletes it), keyed by message id with no foreign key, at most `PinRepository.MAX_PER_CHAT` a
  thread. Callers pass the state they want, never a toggle; a new stamp is at least one past the thread's newest;
  blocking a sender unpins what they sent; `MeshManager` sweeps orphans at startup. Carried in a backup. Shared pins
  are deferred — CHECK `.agents/memory/roadmap.md`. Tests: `PinDaoTest`, `PinRepositoryTest`, `ChatPinnedBarTest`.
- **When touching `saved_files` / `data/blob/SavedFileEntity`, `ChatViewModel.openAttachment` /
  `saveAttachmentTo`, `AttachmentExport.savedCopy` / `writeTo`, `FileOpener`, or what a file bubble's tap does:** READ
  ADR 2026-09.7ad3 (and ADR 2026-11.dgvf for the shared opener). A received file opens from the
  copy the user saved it to (a persisted read grant on the picker's document, recorded by blob hash) and never
  from the blob store (ADR 029); a copy that is gone is forgotten and the picker comes back. A risky file is
  only ever saved. The table is device-local — never in a backup — and goes with its blob in the GC.
- **When touching a voice note's save — `AttachmentExport.saveVoice` / `voiceFileName`, `GallerySaver.saveVoice` /
  `VoiceSave` / `voiceInRecordings` / `voiceFolder`, `AttachmentExport.voiceSaveType`, `ChatViewModel.saveVoice`, or
  `ReactionPicker`'s `onSave`:** READ
  ADR 034's 2026-11-23 amendment (and ADR 029). Offered only while the bytes are held; written as held, never
  transcoded, under a type and extension from `voiceSaveType`'s fixed list (the sender's MIME never picks them, and
  any other `audio/*` is refused), to `Recordings/Knit` (`Music/Knit` before Android 12) through MediaStore with no permission. The name is
  the note's time and its hash's first eight hex, never the sender's name, and holds only digits and hex whatever the
  peer sent; a row of ours by that name already in the folder is "Already saved" and nothing is written. The picture
  and video saves share its insert. Tests: `VoiceFileNameTest`, `VoiceSaveTypeTest`, `ChatViewModelTest`'s voice-save
  cases, `VoiceNoteSaveMenuTest`; on an emulator `GallerySaverInstrumentedTest`.
- **When touching `data/search/`, `messages_fts` / `MessageFtsEntity`, `ui/search/`, the chat route's
  `messageId` argument, or the shared list rules in `ui/ConversationTitles.kt` / `ui/contacts/ContactUniverse.kt`:**
  READ ADR 2026-09.wdfz (the FTS4 index: one bounded `MATCH` read, the `term*` builder, the rowid and
  no-VACUUM invariants) and ADR 2026-09.wnh6 (one screen over the chat list's own universe — its
  membership, titles, speaker and contacts rules live in those two shared files so search cannot drift
  from the list; a hit opens the thread through `chat/{id}?messageId=` and the quote-jump machinery,
  never a second thread view).
  **When touching the `search?in=` route, `Routes.SEARCH_HIT` (which "Media, links and files" hands its Show in chat
  through too, ADR 2026-11.dgvf), `SearchViewModel.inConversation`, ChatScreen's `handedJumpId` or the overflow's
  Search item:** READ ADR 2026-10.4cyt — "Search in this chat" is the same screen
  scoped to one thread (Messages only, still inside the list's universe); a hit is handed back through the previous
  entry's `savedStateHandle` and popped, never `navigate(chat(id, messageId))`, and the hand-back is cleared as it is
  taken rather than guarded by `consumedJump`, so the same message found twice jumps twice.
- **When touching "Media, links and files" — `ui/media/` (`ChatMediaScreen`, `ChatMediaViewModel`, `MediaTab`,
  `MonthSection`, `displayUrl`), `ThreadMediaQueries` (`observeMediaIn` / `observeFilesIn` / `observeLinkRowsIn`, its
  `MEDIA_ROW` / `LINK_CARD_ROW`), `ThreadMediaRepository`, `Routes.CHAT_MEDIA`, the overflow's `chat_media` item, or
  the pieces it shares with the chat — `AttachmentExport`, `FileOpener` / `rememberFileOpener` / `FileOpenerDialog`,
  `FullscreenImageViewer`'s and `FullscreenVideoPlayer`'s `onShowInChat`, `linkCardFor`:** READ ADR 2026-11.dgvf. One
  read per tab, only the open tab's running, each its own window up to `ChatWindow.MAX`, the blobs table asked only
  for the open tab's hashes (ADR 2026-09.fjcw); the SQL kinds are `attachmentKindOf`'s and must change with it
  (`MessageMediaDaoTest`). Screened as the chat screens: pictures by their own verdict, links by the text's. Show in
  chat is ADR 2026-10.4cyt's `SEARCH_HIT` hand-back. A held attachment leaves only through `AttachmentExport` (ADR 029,
  ADR 2026-09.7ad3), whichever screen asked. Tests: `ChatMediaViewModelTest`, `ChatMediaScreenContentTest`,
  `MessageMediaDaoTest`, `MonthSectionTest`, `ChatScreenContentTest`'s menu cases.
- **Before touching `OutsideUris`, `ChatViewModel.attach` / `attachShared` / `attachFile` / `offerTransfer`, or adding
  anything that takes a URI from another app (an intent filter, a content receiver, a picker):** READ ADR
  2026-11.vdx4 — a URI from outside is read only when it is `content://` on someone else's provider (the authority
  taken past the last `@`), because the read runs with Knit's permissions; the gate comes before the first read,
  `getType` and `isVideo` included, and a refusal says what an unreadable URI says. A clip is read for its text
  only, never through `ClipData.Item.coerceToText` (Add contact's `clipText`). Tests: `OutsideUrisTest`,
  `OutsideUrisOfTest`, `ClipTextTest`, `ChatViewModelTest`'s #284 cases.
  **When touching `OwnFile`, `SharedContent.ownFile` / `fileOnly`, `ChatViewModel.attachOwnFile`,
  `AttachmentStore.ingestFileBytes` / `storeFile`, or `shareTargets`:** READ ADR 2026-11.vdx4's 2026-11-02
  amendment — Knit's own field log and crash reports reach a chat as in-process bytes from Diagnostics' Send to a
  chat, never as a URI; `ownFile` is the one `SharedContent` field no intent fills, and the bytes meet a picked
  file's refusals and ingest. A file-only share lists only DMs and groups.
- **Before touching `LaunchRequest`, or reading anything off `MainActivity`'s intent (a new extra, a new handler, a
  library given the activity's intent):** READ GitLab #379. The activity is exported, so its extras are any app's,
  and one of a class Knit lacks throws on reading (every value at the first read on API 29–32; on 33+ a read that
  deserializes it, such as the stream's `Uri`) in the process the mesh runs in. `LaunchRequest.read` is the one read, at the top of `onCreate` and of
  `onNewIntent`. It reads only the keys Knit uses, never the whole bundle. A throw is a plain launch, with the extras
  dropped from the intent, because `Activity.finish()` and Navigation read the intent later outside any catch. A new
  extra goes into `LaunchRequest`, never a `get*Extra` in the activity. The route extra passes `RouteInbox.fromOutside`, an
  exact list of the shapes Knit sends itself (ADR 2026-10.jbsa's amendment): a notification to a new screen adds its own. What a share becomes (which field its stream
  rides, and that a contact link or relay invite is no draft) is `sharedContentFrom`'s, beside `ShareInbox`; it never
  judges or opens the stream's URI. Tests: `LaunchRequestTest`, `SharedContentFromTest`,
  `UnreadableExtrasInstrumentedTest` (a real unreadable bundle through `system_server`).
- **When touching `data/ImageStrip` or `AttachmentStore.passThrough`:** READ ADR 2026-10.unqn — a picture already
  bounded, upright and no sharper than the q85 re-encode goes out as its own bytes with the metadata stripped, so the
  "no GPS leaves the phone" invariant rests on the strip's allow-list: anything it does not fully understand answers
  null (the long way), and a segment is kept only if a decoder needs it. Tests: `ImageStripTest`,
  `AttachmentStoreIngestTest`; on an emulator `ImagePipelineInstrumentedTest` (camera JPEG and HEIC, the pass-through).
  **Before touching `ImageStrip.animatedWebp`, `AttachmentStore.animated`, `data/webp/AnimatedFrames` or
  `WebpTranscode.shrinkAnimated`:** READ ADR 2026-10.8hmx — the bytes, not the provider's type, pick the door; an
  animated WebP within 512 px / 200 frames / 1 MiB goes out stripped under the same allow-list rule, anything past
  it and every APNG (Android cannot play one) is composited at the output size into an animated WebP, and
  `identityFor` prefers an animated row so a send flattened before #133 is not reused. Tests: `AnimatedFramesTest`; on
  an emulator `WebpTranscodeInstrumentedTest`.
  **Before touching `WebpTranscode.shrink` / `gifPastBounds`, `AnimatedImage.gifShape` or the GIF branch of
  `AttachmentStore.door`:** READ GitLab #404. `Movie` (giflib's `DGifSlurp`) holds every frame's raster at once, a
  byte a pixel of each descriptor's rectangle, and every extension sub-block, and draws through screen-sized bitmaps, so
  a GIF reaches it only within `MAX_CANVAS` a side, `MAX_GIF_SCREEN_PIXELS`, `MAX_SOURCE_FRAMES` frames,
  `MAX_GIF_RASTER_PIXELS` of summed rectangles and `MAX_GIF_EXTENSION_BLOCKS`, read off the block stream. One past them
  fails the attach as unreadable, never goes out verbatim, and a GIF-typed source past `MAX_BYTES` fails as too large
  after one bounded read: the GIF door transcodes held bytes only. Tests: `AnimatedImageTest`,
  `AttachmentStoreIngestTest`, `AttachmentStoreProviderTest`.
- **When touching the app's Coil loader — `ui/image/KnitImageComponents.kt` (`knitImageComponents`),
  `PeerBoundDecoder` / `PastBoundPicture`, `KnitApplication.newImageLoader`, or adding a Coil `Fetcher`, `Keyer`,
  `Decoder` or model type:** READ ADR 051 and the `BitmapFactory` rule in `.agents/rules/coding.md`. Every picture any
  surface draws passes `PeerBoundDecoder` first, whatever its source (blob, card, pack sticker, inline poster bytes),
  and a header past `PEER_MAX_DECLARED_PIXELS`, or one that will not read, fails the request before a decoder runs
  (#401). The content-filter setting does not lift it: it is a memory bound, not a judgment of content. A new decoder
  goes after it. A new source needs nothing of its own as long as its fetcher returns a `SourceFetchResult`: a
  fetcher that decodes peer bytes itself and returns an `ImageFetchResult` skips every decoder, and a request that sets
  `ImageRequest.decoderFactory` puts that factory ahead of this one. So no fetcher decodes, and no request sets a
  decoder. Tests: `PeerBoundDecoderTest`.
- **When touching stickers — `StickerShape`, `messages.attachmentSticker` / `MessageDao.markAttachmentSticker`,
  `Ingested.sticker`, `InboundPipeline.deriveImageShape`, `ChatRow.showsAsSticker` / `stickerPlainHash` / `asSticker`,
  `ui/chat/StickerMessage.kt` / `StickerTray.kt` (`StickerUi`, `StickerActions`, `StickerTraySheet`), the `stickers`
  table (`data/sticker/StickerEntity`, `StickerDao`), `StickerRepository`, or `ChatViewModel.sendSticker` /
  `saveSticker` / `refusalOf`, `StickerShape.isStickerSource` / `AttachmentStore.isStickerSource`, or `ReceivedImage`:**
  READ ADR 2026-11.rk6d. A sticker is read off its bytes on both ends (a WebP with
  alpha, at most 640 px), never a wire field; one with nothing beside it is drawn without a bubble and opens no viewer.
  A saved sticker names the blob it came in, never a copy of its bytes (a key-less copy of a sealed one is ADR
  2026-10.mptm's oracle), and the blob collection counts the row: `orphanHashes`, `pinnedOutsideMessages`,
  `dropRefusedGroupPhoto`, `requestBlobCandidates` and `carrierOnlyBlobBytes` change together. Recents are read off this phone's own sends. A
  tray send goes through `ingestPicked` and `refusalOf`, as a pick does, with no face review; so does a sticker the
  keyboard inserted, and only when both the keyboard (`ReceivedImage.fromKeyboard`) and the source's bytes
  (`isStickerSource`) say so (the ADR's 640 px amendment). In a dark theme a sticker
  gets a light outline (`stickerOutline`, the ADR's 2026-11-23 amendment): two layers, never one tint toggled. Tests: `StickerShapeTest`,
  `StickerRepositoryTest`, `AttachmentStoreIngestTest`'s sticker cases, `InboundPipelineTest`'s, `ChatViewModelTest`'s
  tray cases, `ChatScreenContentTest`'s sticker cases, `StickerTrayTest` (nothing drawn until all three lists land).
- **When touching a bubble's late-arrival time line — `ui/chat/LateArrivalStamp.kt` (`LateArrivalStamp.arrival` / `form`
  / `of`, `LateArrivalForm`, `StampWords`, `DeviceStampWords`), `ChatRow.arrivedAt`, `BubbleMeta`'s
  `rememberLateArrivalStamp`, or the `chat_time_arrived_late*` strings:** READ the session-set contract §6 (revisions 68,
  80 and 81) and the re-send entry in `.agents/context/crypto.md`. Under someone else's DM filed at its written time from
  a later copy (`MessageContent.ot`, which leaves `MessageEntity.frameSentAt` apart from `sentAt`), the time line says
  when it arrived by our clock (`MessageEntity.arrivedAt`) beside when it was sent, once that is a minute or more later:
  the time alone the same day, the weekday within the past six days, else the day and month; TalkBack reads both times
  in words. Never on our own rows. Each bubble draws its own time line, so knit-ios's rule that a run shares one stamp
  only when the arrivals share a minute has nothing to split here. knit-ios's `LateArrivalStamp` is the same rule.
  Tests: `LateArrivalStampTest`, `LateArrivalWordsTest`, `ChatViewModelTest`'s written-time arrival case.
- **When touching how media sits in a bubble — `ui/chat/BubbleMedia.kt` (`MEDIA_WIDTH`, `mediaSlot`, `pictureSlot`,
  `narrowCaptionWidth`, `captionWidens`, `widenedSlot`, `PICTURE_WIDEN_BELOW`, `BubbleArm` / `bubbleArmOf`,
  `bubbleMediaLayout`, `Modifier.bleedHorizontal`, `onMediaReadTint`, `BubbleMetaStyle`), `ui/chat/BubbleMeta.kt`,
  `ui/image/PictureBackdrop.kt` (`backdropRequest`), `MessageBubble`'s padding and attachment `when`,
  `AttachmentImage`'s slot, `VideoBubble`'s `videoSize`, or `LinkPreviewCard`'s band (`LINK_BAND_LIFT`):** READ ADR
  2026-12.k5bq. A photo, a video and a link card's picture run edge to edge in one fixed-width slot. A picture is
  drawn whole (`pictureSlot`, `ContentScale.Fit`; the 2026-12-09 and 2026-12-11 amendments): a tall one (a portrait
  screenshot) narrows the slot to `PICTURE_MAX_HEIGHT` and the bubble's width cap follows it (`MessageBubble`'s
  `pictureRatio`), unless a caption of more than two lines would take fewer at the full width (`captionWidens`, the
  2026-12-30 amendment): then the picture stands whole over a blurred copy of itself (`PictureBackdrop`, a ThumbHash,
  since `Modifier.blur` does nothing before Android 12). A video's poster is cropped into `mediaSlot`. They meet the
  top only with nothing above them and the bottom only with nothing below, and then the time and ticks ride on the
  picture in `MEDIA_PILL`. `bubbleArmOf` is the one dispatch: the layout and the drawing both read it, so a new
  attachment arm is added there, never as a branch of its own. A bubble with flush media is capped at its slot's
  width, so a caption wraps to the picture. Previews of loaded media wrap in `PreviewMedia` (a Coil preview handler),
  and the picture's spinner starts settled under `LocalInspectionMode`. Tests: `BubbleMediaTest`,
  `BorderlessMediaBubbleTest`, `PictureBackdropTest`, the `MessageBubblePhoto*` (`MessageBubblePhotoScreenshot` among
  them) / `MessageBubbleVideo` / `MessageBubbleLinkCard` screenshots; `PreviewMedia` draws a picture at the shape its
  hash names (`preview-shot@216x485`).
- **When touching photo albums — `ui/chat/AlbumBubble.kt` (`AlbumGrid`), `ui/chat/AlbumLayout.kt` (`albumGrid`,
  `ALBUM_MAX_TILES`), `AlbumItem` / `threadItems`' album fold, `BubbleArm.Album`, `MessageBubble`'s `album`, `ChatRow.album`,
  `FullscreenImage.pages` / `FullscreenImageViewer`'s pager, `ChatViewModel.attachMany` / `pendingAlbum` / `stageInAlbum` /
  `removeFromAlbum` / `clearAlbum` / `routeAlbum`, `PhotoReview.Purpose.AlbumAttach`, the composer's `StagedAlbumStrip`,
  `InboundPipeline.firstOfAlbum`, `NotificationLabels.album`, `R.plurals.chat_list_preview_album`, or
  `BuildConfig.PHOTO_ALBUMS` / `-PphotoAlbums`:** READ ADR 2026-12.tpnz (the wire half is in `.agents/context/crypto.md`).
  Several photos picked at once (up to `Album.MAX_PICK`, 10) go as one message per picture under one random album id, in
  order; the caption, mentions, styles, languages and reply ride on the last. Videos are never tiles: a multiple pick
  leaves them out, with a word. With Cover faces on, each still is reviewed in turn before it joins. The thread folds a
  sender's adjacent rows sharing an id into one `AlbumItem`, keyed by sender and id and emitted once; the grid is shaped by
  the album's count, not by what has landed, and stands on its last row (the caption's): its menu, reactions, quote and
  time are that row's, and Delete removes every picture. Tiles are cropped, the one exception to ADR 2026-12.k5bq's whole
  picture; the viewer swipes the held pictures whole. A jump, a highlight and read receipts treat the grid as every row in
  it. One notification per album (its first picture to land says how many; a later one only for its caption), and the
  chat list names a body-less album row "📷 N photos". Past four, the last tile's "+N" stands for the pictures without a
  tile (`albumMoreTap`): it downloads those waiting for a tap, then opens the viewer on the first it may show. The viewer
  draws only `FullscreenImage.pages`, never a start outside them, and closes on none: "+N" over a hidden picture once
  showed it past the filter. The pictures go on the application scope (`ChatViewModel`'s `appScope`), so Back after Send
  cannot cut an album short, and the room's filter reads the caption before the first goes
  (`MeshController.refusesRoomText`). Sending sits behind `-PphotoAlbums` (on in every build from 2.15.0);
  receiving and drawing are never gated. Tests: `ThreadItemsTest`'s album block, `AlbumLayoutTest`, `BubbleMediaTest`,
  `AlbumGridTest`, `AlbumMoreTapTest`, `FullscreenImageViewerTest`, `ChatViewModelTest`'s album block,
  `InboundPipelineTest.anAlbumNotifiesOnceAndItsCaptionOnce`.
- **When touching the sticker-pack import — `data/sticker/StickerPackContract`, `StickerPackImporter`
  (`StickerPackCaller.lineage`), `StickerPackRepository` (`StickerPackSource`, `StickerPackStore`, `Replaced`,
  `HeldStickerPack`, `PackStickerItem`), `StickerPackEntities.kt` (`sticker_packs`, `sticker_pack_items`),
  `ContentStickerReader`, `AttachmentStore.stickerBytes` / `door`, `ui/stickers/` (`StickerPackImportActivity` with
  `ownedBy` / `callerOf`, its view model and screen, `StickerPacksScreen`), `StickerTab` / `PackGrid` in
  `ui/chat/StickerTray.kt`, `ui/image/PackStickerImage.kt`, `ChatViewModel.sendPackSticker` / `sendStickerBytes` /
  `stickerPackTabs`, `STICKER_PACKS_WIRED` / `stickerPackModule` / `-PstickerPacks` / `src/stickerPacks/`, or
  `docs/STICKER_PACKS.md`:** READ ADR 2026-12.xhy9 and the public contract in `docs/STICKER_PACKS.md`. The whole
  feature is behind `-PstickerPacks` (`BuildConfig.STICKER_PACKS`, read once as `STICKER_PACKS_WIRED` in
  `di/StickerPackWiring`): on in every build from 2.15.0; off (`-PstickerPacks=false`), the import activity is not in
  the manifest and no tab, row or route shows; the tables are in every build. Any app may offer a pack (`ADD_STICKER_PACK`); the person's
  consent is the gate, the caller is the package Android names (never the request's word), every sticker URI must be on
  a provider that package owns, a stored pack is pinned to the certificate the caller signs with now, and an update
  must come from a caller whose rotation history holds that pin. Nothing is read from the provider before Add, and the
  held-pack check runs again inside the write's transaction. Each sticker is kept as the bytes the sticker door makes of it
  (`stickerBytes`), so every send passes them through unchanged and reuses its identity; one sticker that is not a
  sticker refuses the pack. Pack bytes live in their own rows, never in `blobs` (a blob is served to any asker). Knit's
  code names no sticker app: that keeps the universal APK free of F-Droid's `NonFreeAdd`. Sent as bytes, no wire field.
  Tests: `StickerPackContractTest`, `StickerPackImporterTest`, `StickerPackRepositoryTest`, `ContentStickerReaderTest`,
  `StickerPackImportTest`, `StickerPackImportViewModelTest`, `StickerPacksViewModelTest`, `AttachmentStoreIngestTest`'s
  door cases, `ChatViewModelTest`'s and `ChatScreenContentTest`'s pack cases.
- **When touching picture previews — `data/image/ThumbHash.kt` / `ThumbFrom.kt` / `PreviewThumbs.kt`,
  `mesh/protocol/Thumb.kt` (`Thumb`, `ThumbSerializer`), `Ingested.thumb`, `MessageContent.thumb` / `ChatContent.thumb`
  (`th`, `MessageContentV2` label 21), `MessageEntity.sealedContent(thumb)`, `compactCopyOf`'s thumb shed,
  `ChatRow.thumb`, `ui/image/ThumbImage.kt` or `ChatScreen`'s `ThumbPlaceholder`:** READ ADR 2026-11.sv25
  (experimental, `exp/super-upscaler`). A picture's message carries the ThumbHash of the exact bytes sent (≤ 25 B, one
  byte string forever); the receiver keeps it in memory only, keyed by **sender and message id** and read under the
  row's own sender, written after its row commits, and draws it until the bytes land. None is drawn in an unaccepted
  request thread, a filtered row, or on the tap-to-download card; a room's or commons' is drawn whatever the content
  filter says (the ADR's 2026-11-25 amendment).
  Tests: `ThumbHashTest` (known answers from the upstream reference), `MessageContentV2Test`, `CompactCopyTest`,
  `InboundPipelineTest`'s thumb cases, `ChatViewModelTest`'s, the `*Thumb` wire vectors.
- **When touching `redact/` (`YuNetFaceDetector`, `YuNetDecoder`, `FaceBox`, `FaceDetector`, `Redaction`, `Cover`,
  `FaceRedaction`), `ui/redact/` (`RedactReviewScreenContent`, `ViewTransform`, `FaceSearch`, `PhotoReview`),
  `SettingsStore.coverFacesEnabled`, `AttachmentStore.pictureOf` / `displayName`, `ChatViewModel.pendingReview` / `review` /
  `offerCovered`, `decodeWholeOriented`, `CoveredCopies`, `TransferFiles.release`, `ModelLoadGuard.FACES`,
  `PHOTO_JPEG_QUALITY` / `PHOTO_MAX_DIMENSION`, `FACE_REDACTION_WIRED` / `faceRedactionModule` / `-PfaceRedaction`,
  `src/faceRedaction/assets/redact/` or `scripts/face-model.py`:** READ ADR 2026-10.whkk (shipped from 2.13.0, its
  2026-11-19 amendment). The whole feature is behind `-PfaceRedaction` (`BuildConfig.FACE_REDACTION`, read once as
  `di/FACE_REDACTION_WIRED`): ON in every build type, OFF in the slim APK. `coverFacesEnabled` is off by default and on in
  Privacy-first (`PresetSetting.COVER_FACES`, ADR 2026-11.j8pf). The model's weight is checked by `checkModerationModels`.
  Off, the model is not
  packaged (it lives in `src/faceRedaction/assets`, added per variant), no detector is wired, the Settings › Chats row is
  hidden and every photo door skips the review whatever `coverFacesEnabled` holds, so R8 drops `redact/` and `ui/redact/`.
  Faces are found on the phone by YuNet at the photo's own size, then half and a quarter of it, at
  threshold 0.3, merged by `YuNetDecoder.merge`'s rules against false covers (a large box must score above 0.5, the
  quarter pass reports nothing under 40 px, no reduced pass under 320 px, a box inside a larger one goes); the redaction they feed is an opaque fill, done in memory before `AttachmentStore.ingest`, never inside
  it, so the pass-through, `fitted` and `reused` doors only ever see the redacted picture. The model is generated:
  `scripts/face-model.py build` rebuilds it byte for byte and the bare script checks the pin. `detect` answers null when
  no detector ran, never an empty list. A cover is one opaque colour on a copy, the average of what it hides (`Cover.fillColor`), encoded at `AttachmentStore`'s own
  q85 so it passes through; the review screen draws what will be sent. With Cover faces on, every door a still photo
  comes through opens the review first, a direct transfer's included (sent as a covered copy in the cache, at the chat
  photo's size), except a sticker sent from the tray or inserted by the keyboard (ADR 2026-11.rk6d), and a photo that will not decode, or is cut short (`decodeWholeOriented`), is dropped, never sent
  uncovered. Tests: `ImageDecodeWholeTest`, `YuNetDecoderTest`, `RedactionTest`,
  `ViewTransformTest`, `FaceRedactionTest`, `RedactReviewScreenContentTest`, `PhotoReviewTest`, `ChatViewModelTest`'s
  cover-faces cases; on an emulator
  `YuNetFaceDetectorInstrumentedTest` (not in CI's instrumented packages yet).
- **When touching `edit/` (`ImageEdit`, `EditHistory`, `Mark`, `EditGeometry`, `EditRender`), `ui/edit/` (`PhotoEditor`,
  `PhotoEditorScreenContent`), `encodeSentPhoto`, `ChatViewModel.editStaged` / `pendingEdit` / `finishEdit` /
  `replaceStaged` / `saveEditCopy`, `AttachmentExport.saveEditedPicture` or `BuildConfig.IMAGE_EDITOR` / `-PimageEditor`:**
  READ ADR 2026-12.aubq. The editor opens a staged still picture from its staged blob's bytes, never the picked source,
  so with Cover faces on it only ever draws over, crops or turns what the review covered. The screen and the export both
  draw through `EditRender.draw`: never preview an edit any other way. Done ingests the edit like any photo (screening
  and the relay fit included) into the old photo's slot or album index, the editor held open and busy until the swap so the
  unedited photo is never sendable meanwhile (`send` refuses while an edit is open); an unchanged edit stages nothing. Save a
  copy runs on `appScope`, so leaving the chat while it is encoded still writes it. Sending is
  behind `-PimageEditor` (on in every build from 2.15.0); each entry point asks the flag so R8 drops `edit/` and
  `ui/edit/` from a build made with it off. Tests: `ImageEditTest`, `EditGeometryTest`, `EditRenderTest`, `PhotoEditorTest`,
  `PhotoEditorScreenContentTest`, `ChatViewModelTest`'s photo editor block.
- **When touching `data/video/` (`VideoEncodePolicy`, `VideoEncoderChoice`, `VideoTranscoder`, `MemoryMp4Muxer`,
  `MemoryMuxerOutput`, `VideoFrames`), `AttachmentStore.ingestVideo`, `VideoInfo` / `ChatContent.attachmentSize`, the
  `messages.video*` columns, `ImageScreeningService.isVideoExplicit` / `screenVideo` / `isPosterExplicit`, or
  `ui/chat/VideoBubbles`:** READ ADR 2026-10.hmfe. A picked video is re-encoded to 480p, 30 fps, about 400 kbps and 61
  s by Media3 Transformer into memory (never a file, never passed through), in **CBR** (the platform's VBR quality
  floor raised a 490 kbps ask to 1.23 Mbps), chosen with the codec for the encoders Media3 will run
  (`VideoEncoderChoice`: CBR before VBR, hardware before software, HEVC before H.264, over the encoders that take 480p
  rounded to their own alignment, handed to Media3 as its encoder selector — asking for CBR that only a software
  encoder offered left Media3 nothing on two phones; an overshoot in either mode is retried once as a smaller picture
  at the same rate, since neither the VBR floor nor a CBR encoder that will not hold the rate yields to a lower one,
  and an export that overruns the 8 MiB in-memory cap (`MemoryMuxerOutput.overflowed`) is such an overshoot, never a
  failure; the 2026-11-20 amendment, #353), **not streamable** (a `free` pad was 16 % of the file), with the source's
  metadata dropped except the orientation. Its description and poster ride inside the message; a room post declares
  its size so js2p holds it. A video is its description on a video MIME, tested ahead of the name; a video picked with
  either button is re-encoded, and only an undescribed `.mp4` that arrives (an older build's) stays a file (the
  amendment). A pick past 61 s asks "Send the first 61 seconds?" before any encode (`AttachmentStore.videoDurationMs`,
  `VideoEncodePolicy.cuts`, `ChatViewModel.longVideo`; the 2026-10-31 amendment): the question and the cut read one
  rule, and there is no notice after the encode. The NSFW screen reads the exact frame at a random instant in each
  twelfth and screens no clip longer than Knit sends (the 2026-10-19 amendment). Tests: `VideoEncodePolicyTest`,
  `VideoEncoderChoiceTest`, `MemoryMuxerOutputTest`, `MemoryMp4MuxerTest`, `AttachmentStoreVideoTest`; on hardware
  `VideoTranscoderInstrumentedTest` and `VideoScreeningInstrumentedTest` (which also screens a labelled folder of real
  clips pushed to the device; run one test class on one device with `am instrument`, never `connectedDebugAndroidTest`
  with lab phones attached).
- **When touching `MediaPlayerTeardown`, or code that holds a `MediaPlayer` (`FullscreenVideoPlayer`, `VoicePlayer`):**
  release a player only through `MediaPlayerTeardown.release`, and prepare it with `prepareAsync`. Both `release()` and
  `prepare()` wait on the platform's media process with no deadline, and closing a video on the main thread was an ANR on
  a moto g57 (Play Console, 2.14.0). The teardown has a thread per release in flight, not one worker, so a hung release
  never holds up the next. `FullscreenVideoPlayer` sets its player up once and only moves it to a later surface: an
  effect that set it up per key change threw over a playing video. Tests: `MediaPlayerTeardownTest`,
  `FullscreenVideoPlayerTest`, `VoicePlayerTest`.
- **When touching `VoiceRecorder`, `ChatViewModel.startVoiceRecording` / `stopVoiceRecordingAndStage` /
  `VoiceRecording`, `VoicePhase`, or `MicButton`:** READ ADR 034 (the pipe, ADTS, the gesture that must outlive itself). Every
  `MediaRecorder` call, `maxAmplitude` included, waits on the media process, so a recording is one coroutine on the
  process's own threads (`VoiceRecorder.Capture`, #414): it waits for the last one's teardown, opens the microphone,
  records until it is told to end, and lets the microphone go. `start`, `stop` and `cancel` only talk to it. `start`
  gives up after 5 s and `stop` keeps what reached the pipe after 5 s, and a microphone that opens after its press has
  ended is closed at once. A slow media process records on after `stop`, so the note is cut at the release
  (`VoiceAudio.firstMs`), timed from before the platform was asked to start. `VoicePhase` is what the composer shows:
  the dot is red, and "Recording" to TalkBack, only while the microphone is open, and the composer stays taken through
  `Finishing`, or a second note would replace the first as it was staged. The PTT button's recorder shares the
  microphone: a chat's recording ends the button's (`MicTurn`, ADR 2026-12.9f2t). Tests: `VoiceRecorderTest`,
  `VoiceAudioTest`, `ChatViewModelTest`'s recording cases; on an emulator `VoiceRecorderInstrumentedTest`.
- **When touching `BlobDao.observeSizes`, `BlobRepository.observeSizes`, or `ChatViewModel`'s `heldHashes` /
  `heldSizes`:** READ ADR 2026-09.fjcw. The chat's one blob-table subscription is keyed to the window's
  attachment hashes plus the staged one and a staged album's (`IN (:hashes)`, primary-key seeks), and an empty ask never builds a
  query — don't bring back the whole-table `observeSizes()` or a second subscriber; Room invalidates per table,
  so either one re-runs on every blob write anywhere while a chat is open. Regression:
  `ChatViewModelTest.blobSizesAreAskedForTheWindowsAttachmentsAndTheStagedOneOnly`.
