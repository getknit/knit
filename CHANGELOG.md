---
changelog: "0.1"
product:
  name: Knit
  vendor: Knit
  homepage: https://getknit.app
  id: knit
  description: Offline, serverless, end-to-end-encrypted mesh messenger for Android.
  platforms: [android]
  category: Communication
document:
  updated: 2026-12-23T05:08:38Z
  coverage: partial
  canonical: https://whatsnew.fyi/product/knit
  locale: en
  older: https://github.com/getknit/knit/releases/tag/v2.1.0
---

# Knit changelog

## Unreleased

### Added

- Knit now works with a Bluetooth push-to-talk button, even with your screen off. Hold it to talk in a
  walkie-talkie call, or to record a voice note for a chat you pick. Set it up in Settings under
  Push-to-talk button.

### Changed

- Bluetooth between Android phones now waits longer before switching to its slower long-range mode, and
  switches back sooner. Holding the phone in your hand is less likely to slow your messages and photos.
- A long link in a message is now shortened to the site and the start of its address, so it no longer fills
  the screen under a tall photo. Tapping or copying it still uses the whole link, and Message info shows all
  of it.
- A longer message under a tall photo now gets a wider bubble, so it no longer runs down the screen in a
  narrow column. You still see the whole photo, with a blurred copy of it at the sides.

### Fixed

- On Android 10 and 11, Knit can't find people over Bluetooth while the phone's Location switch is off. It now
  says so and takes you to the switch. After a restart or a Knit update on Android 11, its notification asks
  you to open Knit so it can search again.
- Holding down a link, a quoted message or a button inside a message now opens the message's menu. Before, a
  message that was mostly one long link was hard to react or reply to.
- If a contact restored or reinstalled Knit, a message still on its way to them could be lost when your phones
  stayed out of range. Your phone now keeps a copy and sends it the next time the two of you are nearby.
- When a chat's encryption resets, the messages your phone sends again now reach contacts you can only reach
  through an Internet relay. Before, those messages could stay unreadable on their phone.
- A message that arrives just before a chat's encryption resets now shows up once the reset completes. Before,
  it could stay unreadable.
- Knit is stricter about what other apps on your phone can ask it to open. Its notifications and your chat
  shortcuts work as before.
- A group request you delete now stays deleted. Before, it came back whenever another member restarted Knit.
  If one of your contacts writes in that group later, it appears in your chats.

## [2.15.0](https://github.com/getknit/knit/releases/tag/v2.15.0) — 2026-12-23T05:08:38Z

> Edit what you sent, share photo albums, draw on photos and pick your colors

### Added

- Settings has a new Theme and colors screen: four accent colors besides Coral, pure black backgrounds in
  dark mode, a message text size and a faint pattern behind your chats. Your own bubbles take the accent
  color, and the Material You switch moved there as the Wallpaper color.
- You can now edit a message you sent in a chat or group, up to ten times within a day. The new words replace
  the old ones on both phones, marked Edited, and someone on an older Knit gets the edit as a reply quoting
  the original.
- You can pick up to ten photos at once and send them as one album, shown as a grid in the chat. Someone on an
  older Knit gets each photo as its own message.
- Before you send a photo, tap its pencil to draw on it, add emoji or text, hide part of it with a box, crop
  it or turn it. Save a copy puts the edited photo in your gallery.
- An app that offers stickers can now add a pack to Knit once you agree, and its stickers show in your sticker
  tray. Settings › Chats › Sticker packs lists the packs you added and removes them.
- Post-quantum encryption for private messages is built in, and a future release turns it on. Messages
  sent from then on can't be read later with a quantum computer, even by someone who records them. It will
  need both phones on that release and an iPhone on iOS 26 or later, and won't cover LoRa.
- On a relay that carries calls only for supporters, a group mesh call needs someone in it with Knit Anywhere.
  The call screen now says when nobody in the call has it.
- Replies from MeshCore One and mc-webui that quote another post now show the quote in a card in the MeshCore
  room, the way Knit replies do. Tap the card to jump to that post when Knit can tell which one it was.
- You can give someone a nickname and a photo from their profile. Knit shows them in place of the person's
  own name and photo on your phone and never sends either, so your mentions and replies still use the name
  they chose.

### Changed

- A photo in a chat now always shows whole. Very tall or wide ones used to lose their edges until you tapped
  them; now a tall one, such as a phone screenshot, gets a narrower bubble.

### Fixed

- Knit no longer crashes on some Android 14 phones when you swipe back.
- On Android 10, Knit no longer stops other Bluetooth apps, such as file sending and remote controls, from
  connecting. People nearby can also find the phone over Bluetooth again after Knit has run for a while.
- Closing a video no longer freezes Knit on some phones. Playing or recording a voice note carried the same
  risk, and that is fixed too.
- A video could open with "Couldn't play this video" written over it while it played normally. The message now
  shows only for a video that can't be played.
- Removing a contact from a message's details, or from a group you share, could leave you in the chat Knit had
  just deleted. You now go back to the screen you opened that chat from.
- Pressing Back right after removing a contact could stop the removal, and the person stayed a contact with
  nothing to say so. The removal now always finishes, and if Back took you into their chat, Knit closes it.
- A quick double tap on a chat, or on the button that starts a new one, could open the chat twice, and Back
  then showed the same chat again. It now opens once.
- A double tap on Start chat could send the unfinished message you had left in that chat, or open the photo
  picker. A chat now ignores taps on its buttons and messages for the first half second after it opens.
- On Add contact, Share link could take several seconds to open, or not open at all, while a message was
  showing at the bottom of the screen. It now opens at once, and so does a new contact's profile.
- Turning the phone or opening another screen while a message was sending could leave its words in the message
  box, and Send stopped working until you reopened the chat. The box now empties once it sends.
- In an album of more than four photos, tapping "+N" could show a photo your content filter had hidden, and
  photos waiting for a tap to download over Bluetooth could not be downloaded. "+N" now downloads them and
  shows only photos the filter allows.
- With Cover faces on and a light theme, the screen where you check a photo's faces showed the clock, battery
  and navigation buttons in black on black. They are now white.
- On most Android 10 and 11 phones, the size of what a walkie-talkie call sent changed with your voice, so
  someone listening in on the radio, or a relay carrying it, could tell speech from silence. The size now
  stays the same.
- When the other phone turned down a file or a Knit update at once, because it was full or busy with another
  transfer, your chat could say the transfer was interrupted. It now says they declined, or that they're
  already transferring a file.

## [2.14.0](https://github.com/getknit/knit/releases/tag/v2.14.0) — 2026-12-10T06:16:34Z

> Mesh calls for a whole group, updates from a nearby contact, and photos over your Wi-Fi

### Added

- A group can now hold a mesh call: members in range, or one phone away, hear each other's push-to-talk
  messages without the Internet, and members out of range join over an Internet relay you both use. You join
  from the call's card in the group chat; members on an older Knit won't hear it.
- Adding someone from their contact link or code now sends them a request to add you back. It shows in their
  Message requests once your phones can reach each other over Bluetooth or Wi-Fi, directly or through other
  phones, and they tap Add instead of scanning your code.
- A Wear OS watch paired with your phone can now show the mesh: how many people are nearby, over which radios,
  and how many messages your phone relays for others. Turn it on in Settings › Watch; the Knit watch app is
  coming to Google Play.
- Knit can now update itself from a nearby contact, without the Internet. When a contact in range has a newer
  version, your chat with them offers to ask for it, and once they send it, it installs with one tap. Installs
  from Google Play can't take part.
- Connect directly to contacts now works with Internet relays off. Two phones in Bluetooth range on the same
  Wi-Fi send each other photos and files over that Wi-Fi instead of Bluetooth, even when it has no Internet.
  The switch has moved to Settings › Connections, and both phones need this version.
- A link in a contact's status on their profile now opens in your browser when you tap it. Only links that
  start with https:// work this way; others stay plain text.
- A photo, GIF or sticker that's still on its way now shows a blurred preview at its own shape instead of an
  empty box, so the chat doesn't jump when it lands. Pictures sent from older versions of Knit arrive without
  one.

### Changed

- Deleting a chat from the chat list now shows which one goes: the row stays highlighted while its menu is
  open, and the confirmation names the chat.
- Photos, videos and link previews in chats now fill their bubble edge to edge, and a photo or video with no
  caption shows its time and ticks on the picture. A very tall or wide photo is cropped to fit until you tap
  it; a GIF always shows whole.

### Fixed

- Chats are stricter about what they underline as a link. A link ends at the first space, even one you can't
  see, and an address with unusual characters, such as non-Latin letters, stays plain text and gets no
  preview.
- After a call that never reached the other phone, Knit kept the microphone open until your next answered call
  or until Knit restarted, and Android showed it in use whenever Knit was on screen. It now closes when the
  call ends.
- On a busy phone, a walkie press could leave the microphone open until Knit restarted, and every later press
  then failed. The microphone now closes as soon as the press ends.
- A voice note kept recording after you left its chat for another screen, Home or the lock screen, up to its
  five-minute limit. Leaving the chat now stops it and keeps what you said for review.
- If you muted a call while it rang and the other person called you at the same moment, the call that
  connected was unmuted. It now stays muted.
- With a LoRa radio, a private message could sit unsent for up to 15 minutes after Knit restarted, held for a
  relay the contact had never used. It now goes over LoRa, and that contact no longer shows as reachable
  through your relay.
- Each time Knit restarted, it downloaded up to two days of messages it already had from your relays again and
  passed them on to nearby phones. It now remembers what it already took, which saves data and battery.
- Once a message in a chat was a day old, Knit could ask your relay for that chat's whole message list every
  minute until the connection dropped. It now stops asking once it has everything, which saves data (#366).
- With your audio on a Bluetooth headset, a walkie-talkie call could go silent for seconds at a time, for you
  and for the people you were talking to. Knit now puts less load on Bluetooth during these calls, and the
  call screen offers the speaker, which sounds clearer (#362).
- If a contact turned Connect directly to contacts off and on again, big photos and files you sent them nearby
  could keep going over Bluetooth, which is slow. Anything you send after they turn it back on uses the Wi-Fi
  you share again.
- On a short screen, or with Knit in a language with longer words, a walkie-talkie call could squeeze its
  buttons until they were hard to see or tap. The buttons now keep their size, and the picture above them gets
  smaller instead.
- Where a walkie-talkie call left its transcript too little room, the card shrank to a sliver with its buttons
  cut off. It now shows as one line, and a tap opens the whole card.
- With the keyboard up on a short screen, a busy message box (mention suggestions, a reply, a link preview)
  could squeeze the text field and Send to nothing and cover the chat's title. The rows above the field now
  scroll.
- The consent sheets for public posts, sharing your location and Internet relays, and the chat's mute choices,
  could squeeze their buttons out of reach on a short screen, at a large font or in a longer language. They
  now scroll.
- Another app could crash Knit by sharing to it, or opening it, with data Knit couldn't read. Knit now ignores
  that data and opens as usual (#379).
- Someone who had left a group could still change its photo for everyone in it. Now a member who has left
  changes neither the group's photo nor its name unless they rejoin.
- A reply quoting a location you never received showed the location as raw text, and content filtering never
  read the words after it. The quote now says Location, like the rest of the chat.
- The slim APK's version now ends in +slim instead of -slim. Obtainium and other update checkers read the old
  ending as a different version from the release, so they could stop noticing slim updates.

## [2.13.0](https://github.com/getknit/knit/releases/tag/v2.13.0) — 2026-11-28T01:27:39Z

> See who read your message, mute a chat, and reach further with a MeshCore radio

### Added

- Knit now comes in Indonesian. It follows your phone's language, or on Android 13 and later you can pick it
  for Knit alone in Settings › Apps › Knit › Language. It is a machine translation no native speaker has
  checked yet, and anyone can suggest a fix on Weblate.
- Knit now shows when your messages are read: the ticks become a filled circle, and Message info lists who
  read it and when, in direct chats and groups. Turning it off in Settings › Chats stops both sending and
  showing reads. Only people on this version send them.
- A chat now marks where each day starts, with a header such as Today, Yesterday or Mon, Nov 10 above that
  day's first message. Messages older than an hour show the time they were sent rather than how long ago.
- A chat's menu now has Media, links and files, which lists the photos, videos, files, voice messages and
  links sent in that chat by month. Tap one to open it, or Show in chat to jump to its message.
- When you first open Knit you can pick a starting point: Everyday, Privacy-first or Battery saver. It sets
  defaults such as relays, read receipts and Wi-Fi Aware, and Settings › Starting point switches it later.
- A new Block screenshots switch in Settings makes screenshots and screen recordings of Knit come out blank,
  and hides its preview in recent apps. Privacy-first turns it on.
- Knit can cover the faces in a photo before you send it. It finds them on your phone, and you check the photo
  before it goes: tap a face to uncover it, or drag to cover more. Turn it on in Settings › Chats.
- You can now mute a chat for 1 hour, 8 hours, 1 day, 7 days or always, from the chat's menu, its details
  screen or a long press in the chat list. Calls still ring, and in a group a message that mentions you by
  name gets through.
- Knit can now use a MeshCore board as well as a Meshtastic one. Pair it in Settings › Use a LoRa radio to
  send the Nearby room and your private messages over long-range LoRa, and to read and post in the board's
  Public channel.
- Your phone's Bluetooth signal no longer carries a fixed Knit ID that someone nearby could use to follow it
  from place to place. It now sends a code that changes regularly, and only your contacts can tell it is you.
  Phones on an older Knit may take longer to connect to yours.
- You can now save a voice message to your phone: long-press it and tap Save voice message. It goes to
  Recordings/Knit (Music/Knit on Android 10 and 11) unchanged, and saving it again doesn't make a second copy.
- Stickers now show without a bubble, a little smaller than a photo. Long-press one to save it, and tap the
  smiley at the start of the message field to send your saved and recently sent stickers.
- Mesh calls now have a Hands-free switch. While it is on, your phone sends whenever you speak, without holding
  the talk button. It starts off in every call, and Settings › Calls › Hands-free sensitivity sets how quiet a
  voice can be and still send.

### Changed

- Settings is now sorted into groups: Conversations, Connections, Privacy, Appearance and This phone. Blocked
  users is a row under Privacy instead of a menu item, and the battery and unused-app notes have their own
  page, Settings › Background running.
- The Meshtastic room is now titled with the network and its channel, such as "Meshtastic (LongFast)", and
  shows a radio tower instead of Knit's logo, so it no longer looks like one of Knit's own rooms.
- When two phones are near each other only briefly, each now sends first the messages meant for the other,
  so a passing meeting delivers them instead of mail carried for other people. A phone whose storage is full
  also stops resending what the other just turned down.

### Fixed

- At a busy gathering, a message waiting for other phones to carry it could be lost before it arrived, when
  repeated copies of profiles nobody had changed filled their storage. Knit now sends a new copy of your
  profile only after you edit it (#335).
- After you restore Knit or a chat's encryption resets, a message sent to you around then could go missing
  for good if another phone passed you an old copy of it first. It now arrives, and the sender sees two ticks
  (#347).
- If you use two relays and your account on one of them had ended, your supporter badge could disappear and
  not come back. Knit now gets the badge from the account that is still active (#358).
- Pausing the mesh from its notification could leave Bluetooth finding and connecting to nearby phones during
  the pause, and during every later pause until Knit restarted. Bluetooth now stays off until the pause ends
  (#292).
- Knit closed when you tapped Restart mesh in Diagnostics while a direct Internet link to a contact was
  open. Restart mesh now works with a link open.
- Calls and direct transfers over Wi-Fi Direct could fail to connect when one phone's Wi-Fi network was on a
  5 GHz channel the other phone can't use. The two phones now pick a channel both can use.
- When messages came in over Bluetooth faster than Knit could take them in, some were dropped and not sent
  again for up to ten minutes. Knit now holds them until it has room (#331).

## [2.12.1](https://github.com/getknit/knit/releases/tag/v2.12.1) — 2026-11-21T23:44:00Z

> Videos that send on more phones, and phones no longer stuck at secure storage

### Fixed

- The waveform on a voice note under about four seconds long no longer has gaps every few bars. Voice notes
  already in your chats keep the waveform they were first drawn with.
- On a phone whose security chip refuses to make keys, Knit stopped at "Waiting for secure storage" the first
  time you opened it, and Try again never got past it. Knit now uses the phone's regular secure storage there
  and opens as usual (#351).
- On some phones, such as the Galaxy A51 and the Redmi Note 13 Pro+, every video you picked failed with
  "Couldn't read that video". Those videos now send, at the same small size as on other phones (#353).
- The lock beside a chat's name, which you tap to see that the chat is encrypted, is now easier to hit on a
  narrow phone or with a larger display size. A long name now gets cut short a little sooner to make room
  (#354).
- A relay invite could name one relay on screen while Knit connected to another server. Knit now refuses a
  relay address unless the name it shows is the server it connects to (#340).
- On some phones, Knit crashed while downloading the speech model for transcripts and call captions. The
  download now finishes without Knit closing.

## [2.12.0](https://github.com/getknit/knit/releases/tag/v2.12.0) — 2026-11-18T23:31:49Z

> Encrypted links between phones, Simplified Chinese, and a clearer view of who's nearby

### Added

- Knit now comes in Simplified Chinese. It follows a phone set to Chinese, or on Android 13 and later you can
  pick it for Knit alone in Settings › Apps › Knit › Language. It is a machine translation no native speaker
  has checked yet, and anyone can suggest a fix on Weblate.
- When two phones on this version link over Bluetooth or Wi-Fi Aware, the link is now encrypted, so a radio
  nearby can't read what passes between them. A link with a phone on an older version of Knit works as before
  until that phone updates (#286).
- Knit's message chime now plays on phones that had Knit before 2.11.0, and mentions and the "open to chat"
  alert get chimes of their own. Your notification settings carry over, except hiding on the lock screen and
  Priority conversations, which you'll need to set again.
- The chat list and your chats show a thin scroll bar at the side while you scroll, so you can tell where you
  are in a long list or conversation. It fades a moment after you stop.
- With Content filtering on, someone whose name or status uses slurs or profanity now shows under their alias,
  and a group whose name has a slur shows its members' names instead. Knit won't let you set such a name or
  status for yourself either.

### Changed

- Diagnostics lists who your phone reaches right under the radios, and each person shows whether your link to
  them is encrypted. The crash report and field log now share one section at the top.
- The supporter badge now sits after a person's name instead of on their photo. You'll see it in the chat
  list, contacts, group members, the chat header and their profile.
- A green dot on someone's photo now shows when your phone's radios can see them, in the chat list and the
  chat header too. In contacts and group members the dot moved from the end of the row onto the photo.
- The field log now saves as a `.log` file, so you can attach it to a GitHub bug report without renaming it
  first.

### Fixed

- Sharing a long string with no spaces into Knit, such as a key or a code, opened Add contact instead of
  the list of chats. It now goes to a chat unless it really is someone's contact link (#303).
- After you restore Knit from a backup, messages to and from contacts you only reach over the Internet get
  through again. Before, neither side heard the other until your phones were next in radio range. This needs a
  backup made with this version or later (#324).
- A phone already linked to another over Bluetooth could keep dialing it again every few seconds, wasting
  battery and radio time. It now leaves a link it holds alone.
- Knit now waits until you accept a message request before it downloads the request's pictures and files.
  They arrive after you tap Accept, so a stranger's attachments no longer take up space on your phone first.
- A picture or file sent to you over Bluetooth could wait up to a minute before it started downloading, for
  example right after you restored Knit from a backup. It now starts as soon as its message arrives.
- Posts to the Nearby and Meshtastic rooms with a lone "x" in them, like "2 x 3" or a kiss at the end, were
  blocked as profanity, and hidden when you received one. They now go through.
- A modified copy of Knit nearby could reuse a message's id to show its own text instead, or make a message
  you sent look delivered when it wasn't. Knit now keeps whichever message arrived first and, in a chat
  already under way, ignores a delivery check meant for another message.
- If a message reached your relay while your phone was checking it, your phone could miss it until it next
  reconnected, sometimes hours later. It now checks again straight away.
- When you can only reach someone over LoRa and their radio comes back after missing several of your
  messages, the older ones now arrive right behind the newest. Before, each one waited another half hour or
  more (#343).

## [2.11.1](https://github.com/getknit/knit/releases/tag/v2.11.1) — 2026-11-11T07:27:26Z

> Calls that connect with Wi-Fi off, and a call screen that shows whole messages

### Fixed

- On shorter phones, the call screen could cut off the last message from someone with a long name. The
  picture above it now shrinks when it has to, so the message shows in full.
- A call from a chat to a nearby contact now becomes a mesh call when either phone has its Wi-Fi switched off
  and no internet. It used to ring on their phone and never connect. When only their Wi-Fi is off, their phone
  needs this version too.

## [2.11.0](https://github.com/getknit/knit/releases/tag/v2.11.0) — 2026-11-08T22:26:45Z

> Knit in five new languages, translation on your phone, and speech turned into text

### Added

- Long-press a message and pick Translate to read it in your language. Knit translates between English and
  Spanish, French, Ukrainian, German or Portuguese on your phone, and after a one-time download for each
  language it works offline.
- When a chat is in another language, Knit offers to translate your message before you send it, and you can
  send your translation models to a contact. Your messages also tell people which language you write and which
  you read. The Translation switch in Settings › Chats turns that off.
- Knit can now turn English speech into text on your phone: tap Transcribe on a voice message, turn on CC in a
  call, or read walkie-talkie bursts as they play. The speech model is a one-time download from getknit.app,
  and Settings › Calls turns transcripts off.
- A private internet relay can now run shared rooms, which you join under Internet relays with the invite its
  operator gives you. Everyone in a room becomes a contact, and you can post, react and, where the relay
  allows, send photos and files.
- A new switch on the Internet relays screen, Connect directly to contacts, lets Knit link you straight to a
  contact over the Internet when a relay is slow or won't carry a photo. You both need it on, and a contact
  Knit tries to connect with learns your phone's IP address.
- In the US, Australia and New Zealand, you can now set a LoRa board up on a frequency only Knit boards use.
  Knit then uses the full airtime your region allows, but other people's Meshtastic radios no longer pass
  your messages on.
- Knit now comes in Brazilian Portuguese, Spanish, Ukrainian, French and German: it follows a phone set to
  one of them, and on Android 13 and later you can pick one for Knit alone in
  Settings › Apps › Knit › Language. Native speakers are still checking them on Weblate, where anyone can
  suggest a fix.
- Emoji names and emoji search follow Knit's language too: in Portuguese, "polegar" finds thumbs up and
  TalkBack reads each emoji's Portuguese name. English words still find emoji in every language.
- Select words in a message you're writing to make them bold, italic, struck through or monospace. Older
  versions of Knit, and Knit for iPhone for now, show the message as plain text.
- Long-press a message and pick Pin message to keep it in a bar under the chat's name, where a tap jumps back
  to it. Each chat holds three pins, and for now they stay on your phone: nobody else in the chat sees them.
- The menu at the top of every chat now has Search, which looks only through that chat's messages. Tapping a
  result takes you back to that message.
- You can now see when a contact or group member is typing over an internet relay, and they can see when you
  are. A new Typing indicators switch in Settings › Chats turns this off both ways.
- Stable releases on GitHub now include a much smaller slim APK that leaves out internet relays, calls,
  transcription, translation and Knit Anywhere. You can switch between it and the full app without losing
  your messages.
- A message you send a contact over LoRa now shows the LoRa mark beside its single tick once their LoRa radio
  has it. The second tick still means it reached their phone.
- In Diagnostics, long-press a node under Known, not reachable to hide it from that list, or hide them all at
  once. A hidden node comes back when it next updates its profile, and Show hidden brings them all back.
- The field log and crash report screens in Diagnostics have a Send to a chat button, which puts the file in
  the chat you pick, ready to send. Knit no longer appears in those screens' share sheet, so use the button
  instead.

### Changed

- Message notifications now play Knit's own sound, a soft long-short-long chime that is K in Morse code. Only
  new installs get it, so if Knit is already on your phone, its notifications keep the sound they have now.
- Calls now ring with Knit's own ringtone, a music-box tune built on the message chime. If you had picked a
  different sound for Knit's calls in Android's settings, you'll need to pick it again.
- Low-power mode in Settings is now a Wi-Fi Aware switch, and Battery Saver no longer turns it on. If you had
  Low-power mode on, Wi-Fi Aware stays off until you switch it back on.
- Knit now turns Wi-Fi Aware off while no nearby phone can use it, and back on when one comes into Bluetooth
  range or at its check every 12 minutes. On some phones that keeps your Wi-Fi faster and your Bluetooth
  headphones steadier when you're alone.
- When an internet relay runs more than one server for calls, Knit now relays each call through the one
  nearest you, checked whenever your network changes. If that server is full as the call starts, Knit tries
  the next one.
- The Support Knit screen now says Knit is funded by its supporters and is its developer's full-time job. The
  relay screen and your profile now name your ticket key where they used to say Knit Anywhere ended or needed
  renewing.
- Walkie-talkie bursts now stop at 30 seconds, down from 60. Your phone taps lightly when you let go, and
  buzzes harder with two short beeps if a burst hits the limit while you're still holding the button.
- Walkie-talkie calls now record your voice the way regular calls do, with your phone's own noise reduction
  and volume leveling. Background noise drops, and voices sound about as loud from one phone to the next.
- A chat now shows the Call and Mesh call buttons only when the contact's version of Knit can take that kind
  of call. You no longer get a button that can only tell you they can't answer.
- Typing indicators, link previews, content filtering and the large Bluetooth download limit have moved to a
  new Chats screen in Settings.
- Your LoRa board now sends only messages you write, and the Bridge distant groups switch is gone. Friends
  without a board still see what yours hears, but their posts no longer go out through it. Long Nearby posts
  may not go over LoRa at all, and reactions and delivery checkmarks never do.
- DMs over LoRa now go straight to your contact's board in one short packet, and the delivery checkmark comes
  back the same way. Only short DMs to contacts with a board travel like this, and older versions of Knit no
  longer get your DMs over LoRa.
- To get a LoRa DM through, Knit may give your board the contact's key from their profile. That contact then
  shows as a favourite in Meshtastic apps connected to your board.
- While your LoRa board reports a busy channel, your Nearby posts wait instead of going out over LoRa, and the
  Nearby room tells you so. Your DMs still go, and posts to the Meshtastic room and DM auto-replies can now
  use up to half of Knit's LoRa airtime.
- When you pick a video longer than 61 seconds, Knit now asks whether to send its first 61 seconds before it
  starts shrinking it. If you cancel, nothing is sent.
- Blocking someone now also stops their new name, status and photo from showing on your phone, and Knit no
  longer downloads their photo. Until you unblock them, they show with their initial instead of a picture.
- A photo or file your internet relays won't carry is now marked Not on relays instead of Nearby only. The
  mark goes away once your contact has it, and tapping it still says why the relays won't take it.

### Fixed

- After Bluetooth was switched off and on, a LoRa board could show as connected while nothing went over it
  until Knit restarted. Knit now reconnects to the board by itself and keeps messages queued meanwhile.
- Text shared into a chat past the 2000-character limit locked the field, and sending cut off the end unseen.
  You can now edit it down with a counter showing how far over it is, and Knit won't send it until it fits.
- Pasting a message too long for the chat did nothing, with no sign why. A toast now gives the limit, and in
  the Meshtastic room it says the post won't fit in one radio packet.
- When one of two people on LoRa switched their internet relays off, messages and delivery checkmarks between
  them could wait up to 15 minutes for the relay. They now go over LoRa instead, on both phones.
- After Google Play or F-Droid updated Knit, it stayed offline until you opened the app again. The mesh now
  starts again by itself once an update finishes, unless you had stopped it.
- Some phones, realme models among them, could show "Knit isn't responding" for a routine check Knit runs in
  the background every 15 minutes. That check no longer triggers the warning, even when the phone holds Knit
  back for a while.
- Another app could get one of Knit's own private files, such as its settings, attached to a message you were
  writing by sharing it to Knit or pasting it in. Knit now refuses to read those files.
- Long-pressing a message while you type no longer closes the keyboard and shuffles the chat. The menu, the
  full emoji picker and the delete confirmation now open over the chat as it is, with the keyboard still up.
- Emoji search now also matches the words people use for an emoji, so "100" or "exam" finds the hundred
  points emoji and "like" finds thumbs up.
- The keycap # emoji now shows up in the emoji picker. It was missing from the grid and from search.
- Voice notes and files no longer show up in the Nearby room. Knit never offered them there, but a modified
  app could post one, and Knit can't screen either for nearby strangers.
- A phone outside a busy group no longer sends its members the same old messages over and over, and a message
  you already have no longer sends its sender a new delivery tick every ten minutes. Both used airtime and
  battery on every phone nearby.
- Meshtastic room posts from a contact whose board runs Meshtastic 2.8.1 now show under their name instead of
  as a stranger's. Meshtastic withdrew 2.8.0, so posts from a board still on it are marked "signature doesn't
  match" until it's updated.
- Your first call now starts as soon as you let Knit use the microphone, instead of waiting for you to tap
  Call again.
- If two contacts first messaged each other at the same moment and one of them later restored a backup, their
  DMs could stop opening on one side for hours. Both phones now get back in step at the next reply.
- On a Meshtastic board set not to sign its packets, Meshtastic room posts can be up to 200 bytes, and Knit
  stops budgeting airtime for signatures the board never sends. If another app turns on encryption for Knit's
  channel, setting the board up again in Knit turns it back off.
- A portrait video waiting to be sent now shows its preview as a square, like a photo's. It used to be a
  narrow strip with its length broken over two lines and mostly covered by the remove button.
- If a contact's phone reset your chat's encryption twice within a minute, Knit could miss the second reset,
  and messages in that chat could stop getting through until the next reset. Knit now applies it a minute
  later.
- If a contact's new profile photo didn't reach you the first time, Knit now asks for it again. Before, you
  could keep seeing their old photo or initials until one of you restarted Knit.
- On a phone with no Files app, Knit closed when you went to send a file or photo, save a file, or make or
  restore a backup. It now says the phone has no app for picking or saving files.
- Messages and names written in Arabic, Hebrew or another right-to-left language now read right to left, with
  their punctuation at the end of the line. Safety numbers, recovery keys and logs always read left to right.
- An audio file you pick to send, such as an MP3, now shows its length and a waveform, like a voice message.
  Long-pressing a voice message's waveform or play button now opens the message menu, as the rest of the
  bubble does.

## [2.10.2](https://github.com/getknit/knit/releases/tag/v2.10.2) — 2026-11-02T03:32:31Z

> Videos that closed Knit on Android 10 and 11, and shares it couldn't open.

### Fixed

- Picking a video to send no longer closes Knit on Android 10 and 11, where it closed the app every time and
  dropped its connection to nearby phones.
- Sharing a photo or video that Knit can't open, such as one deleted after you shared it, no longer closes
  Knit and drops its connection to nearby phones. Knit now tells you it couldn't attach it.
- A group someone new adds you to now shows in Message requests before anyone writes in it. Until now the chat
  list counted it as a request while Message requests stayed empty.

## [2.10.1](https://github.com/getknit/knit/releases/tag/v2.10.1) — 2026-10-30T23:39:43Z

> Calls that closed Knit on mobile data, and a double Back that left a blank screen.

### Fixed

- Knit no longer closes during a live call on mobile data, or when your phone moves onto mobile data in the
  middle of one.
- Tapping Back twice quickly now goes back one screen. The second tap used to close the screen underneath too,
  which from a chat or Settings left Knit on a blank screen.
- Tapping a quote or a search result now lands on that message while someone is typing. It used to stop one
  message short, so after a photo or a long message the one you wanted sat off screen.
- The keyboard now stays up when you open the menu at the top of a chat. It used to drop as the menu opened
  and pop back up when it closed.

## [2.10.0](https://github.com/getknit/knit/releases/tag/v2.10.0) — 2026-10-25T01:20:20Z

> Call your contacts, even with no Internet, and send short videos in any chat

### Added

- You can now call your contacts. Someone nearby is called over a Wi-Fi Direct link without the Internet,
  someone farther away over the Internet, and when neither works the call becomes a walkie-talkie over the
  mesh.
- Supporting Knit on Ko-fi or GitHub Sponsors comes with Knit Anywhere, which carries your photos and files
  over the Internet when no phone nearby can, and gets calls through that would otherwise fail. On a relay that
  takes files only from supporters, Knit gets a free ticket for small photos, which you can turn off.
- In a group chat, typing @ now offers @everyone first. Picking it mentions every other member at once, and each
  gets the same mention alert as if you had picked them one by one.
- You can now send short videos in any chat, Nearby included. Knit shrinks each one to about 3 MB and keeps
  the first 61 seconds, and like a large photo, a video only Bluetooth can bring waits for your tap.
- If you support Knit, you can show a small supporter badge on your photo. It's off until you switch it on in your
  profile, and other phones check each badge before they show it.
- Knit Anywhere now works on one phone at a time. If it's in use on another phone, the relay's
  page says so and offers to move it here, which is also how a phone restored from a backup takes it back.
- Settings has a new Low-power mode that turns Wi-Fi Aware off to save battery, and it switches on by itself
  while Battery Saver is on. Bluetooth keeps the phone on the mesh, so messages still arrive, but photos and
  files take longer.
- You now get a notification when someone reacts to one of your messages, and that chat moves to the top of
  your list with their reaction as its last line. Changing or taking back a reaction updates both.

### Changed

- Knit's public relay has a new name, public-1.spool.getknit.app, and Knit moves your settings over to it the
  next time it starts. Your conversations, Knit Anywhere and free photo tickets keep working, and you don't
  need to set anything up again.
- Photos, voice messages and files over 1 MB that only Bluetooth can bring now wait for you to tap them, since
  that download can take minutes. Over Wi-Fi Aware they still download by themselves, and Settings can raise
  the limit to 5 MB or turn it off.
- Private messages over LoRa to someone your board hasn't heard from lately now wait, apart from one every 15
  minutes. Once that one is answered the rest follow, so texting a friend whose board is switched off no
  longer uses up your airtime.
- With content filtering on, a reply to a hidden message is now hidden too, as is a reply whose quote the
  filter would hide. Tap it to read it, as with any hidden message.
- A photo in a private chat no longer goes up to your internet relay once it has reached the other phone over
  Bluetooth or Wi-Fi Aware, even after you part, which saves mobile data. Photos in group chats still upload
  as before.
- Open-source licenses in Settings now lists WebRTC, which live calls run on, and the libraries built into it,
  such as Opus and BoringSSL. Each row opens its full license text.
- Report a problem in About now opens GitHub's bug form with your Knit version, phone model and Android
  version filled in. You only have to describe what went wrong and how to make it happen again.

### Fixed

- Knit could close while you were using it, after a phone you had been near walked out of Wi-Fi Aware range.
  It no longer restarts itself while you're in the app or on a call, or because of a phone that's far away.
- A reply could quote someone saying something they never wrote. Quotes now show the message as your phone
  received it, and say so when your phone doesn't have the original to check against.
- In a group still in your message requests, someone who had left could reappear, or someone who had come
  back could disappear again, after Knit cleared the group's older messages. Your phone now shows the same
  members as everyone else's.
- A group message sent just as another member left or came back could stay unreadable for everyone else, with
  no warning on either phone. It now opens like any other message in the group.
- An iPhone with Knit in the background now stays connected to your phone over Bluetooth. Before, your phone
  dropped it first once it had as many connections as it could hold, and sometimes turned the iPhone away when
  it tried to reconnect.
- With an internet relay switched on, Knit could stutter for up to half a minute after it started, reconnected
  to a relay or passed midnight UTC. It now skips that work for chats the relay already holds, and a new
  chat's setup no longer holds up the screen or a call.
- When Knit updated while it was open, it searched for phones gone out of Bluetooth range as if it were in the
  background, until you switched away and back. It now searches harder whenever Knit is on screen.
- If someone restored Knit from a backup before a file you sent them arrived, it could reach them as a picture
  that never opened, with no file name. It now arrives as a file they can open or save.
- After Knit restarted, old messages passed on by a nearby phone could make it reset the encryption of a chat
  that was working fine, and a contact out of range then dropped off your internet relays until you met. Those
  messages no longer cause a reset.
- When Knit reset the encryption of a chat with someone your phone reaches only through an internet relay, the
  chat could stay off the relay until you met. The reset now goes through the relay, and the chat says "Not
  covered by relays yet" until they answer.
- Messages you kept sending to someone out of reach for more than a day could stay unreadable on their phone
  for days after you met again. They now open as soon as they arrive.
- After someone restored Knit from a backup, messages you had sent them in the ten minutes before could miss
  them for good if another phone was passing your messages along. Knit now sends those messages a second time
  a few minutes later.
- After you switched your internet relays off, a message to someone only your LoRa board could reach wasn't
  sent until Knit restarted, and stayed at one check mark. It now goes out over the board right away.
- After a group member restored Knit from a backup, some of their older group messages could fail to open on
  your phone for good. Messages from before and after the restore now both open.
- A modified copy of Knit nearby could make yours close when you wrote to it, or stop your phone noticing new
  phones until Knit restarted. Knit now stays open and sends to that copy with its older encryption, or holds
  the message back.
- A modified copy of Knit nearby could hold a message back from your phone for up to a day by sending a fake
  of it first. Knit now turns the fake away, so the real message arrives.
- If you read more than 128 of someone's Nearby room posts before you next met, their phone showed your double
  tick on only 128 of them. It now shows on all of them.
- A modified copy of Knit nearby could change the photo your phone shows for one of your contacts, even while
  that contact was connected. Knit now turns away a phone that names itself with an altered copy of their ID.
- A phone nearby could keep showing as connected over Bluetooth for half an hour after the link had stopped
  working, so messages waited and calls never rang. When both phones have this version, Knit now drops such a
  link within a few minutes and looks for the phone again.

## [2.9.0](https://github.com/getknit/knit/releases/tag/v2.9.0) — 2026-10-12T23:11:38Z

> Bluetooth that reaches farther, and photos and files that cross the mesh faster

### Added

- Phones now find each other over Bluetooth from farther apart, and a connection drifting out of range
  switches to Bluetooth's long-range mode to stay up. Both phones need that mode, so iPhones and phones
  without it connect as before.
- A photo, voice message or file on its way from a nearby phone now shows how much has arrived, with a ring
  that fills as the rest comes in. On a slow Bluetooth connection, you can tell a transfer that's still moving
  from one that's stuck.
- When a release adds features worth knowing about, a card at the top of your chats now says what they are. It
  goes away when you close it or after a week, and Settings' menu keeps every past note under What's new.
- Diagnostics now lists people whose messages reach you through another nearby phone under Reachable
  indirectly, along with the phone that passed them on. Their profile says Reachable indirectly too, where it
  used to say Offline.
- When a file you sent directly doesn't get through, its card now has a Retry button that offers the same file
  again without the file picker. The button shows only while Knit can still open the file.
- You can turn on a field log in Diagnostics: three days of how your phone's radios behaved, with no names,
  messages or ids in it. Share it as a file to help tune Knit; it never leaves your phone unless you do.
- When Android closes Knit because it stopped responding, Knit now saves a report under Diagnostics' crash
  reports at its next start, as it already does for a crash. The report stays on your phone until you share
  it.

### Changed

- Knit no longer blocks what you send in direct messages, groups or the commons, only in the Nearby and
  Meshtastic rooms. Whoever receives it decides: with Content filtering on, flagged text and pictures stay
  hidden until tapped, and the notification just says "Message hidden".
- Your profile photo and group photos are now checked for explicit content when you set them, and one that
  fails isn't used. Until now, only the phones receiving a photo checked it.
- If a stranger had the same name as one of your contacts, your contact's name kept an alias after it for
  good, even once the stranger was gone. The alias now goes away a week after your phone last heard from that
  person.
- Forwarding a photo, GIF or file to someone who already has it no longer sends it again, and a forwarded GIF
  keeps its animation. A file passed from chat to chat now costs nearby phones one copy instead of one per
  message.
- A photo saved from a chat or another app no longer gets a little blurrier each time it's sent on. Knit still
  removes its location and camera details before the photo leaves your phone.
- A photo sent to someone nearby over Bluetooth no longer crawls when other phones are around. Phones that
  only pass the message along now wait instead of downloading the photo at the same moment, so its recipient
  gets it first.
- A person you mention while writing a message now shows as a single chip, and backspace removes the whole
  name at once instead of one letter at a time.

### Fixed

- Direct messages and groups now catch racial and other identity slurs, which only the Nearby room used to
  catch. A slur that arrives stays hidden until tapped, and everyday swearing in private chats still goes
  through.
- A message you sent just as another phone came into range could miss that phone and reach it only about a
  minute later. It now arrives as soon as the two phones connect.
- When a contact's phone set up encryption with yours again, after a reinstall for example, their direct
  messages could stop opening hours later until the two phones started over. Those messages and their delivery
  ticks now arrive as normal.
- A direct message sent over LoRa while the Nearby room is busy no longer waits behind room posts until the
  room goes quiet. When your board runs short of airtime, direct messages now go out ahead of room posts and
  delivery ticks.
- Two phones a few metres apart could take over a minute to reconnect over Bluetooth, and sometimes didn't
  reconnect at all. Your phone now reconnects sooner and can link with phones a little further away.
- When your phone connected to a watch or another Bluetooth device, other phones nearby could lose sight of
  it for up to a minute, and an iPhone couldn't connect in that time. Your phone now reappears within seconds.
- When your phone lost its last Bluetooth connection to nearby phones, it could start looking for them less
  often almost at once, so it took longer to reconnect when you came back into range. It now keeps looking at
  full speed for three minutes first.
- A large photo or file on a connection that kept dropping started over each time, so it might never arrive.
  It now picks up where it stopped, as long as the phone sending the rest runs this version.
- A message sent while a photo was going to the same phone over Bluetooth could wait a minute or more, until
  the photo finished. Messages now arrive within a few seconds, but photos take longer, especially when
  several nearby phones download the same one.
- When several photos were on their way to the same phone over Bluetooth, your phone could send one of them
  two or three times, and messages waited behind every copy. It now sends each photo once.
- When several nearby phones had the same photo or file, your phone could download a full copy from each of
  them. It now asks the phone that sent it, or one it has a faster Wi-Fi link to, and tries the others only if
  no copy starts within a few seconds.
- A photo could be downloaded a second time just after it arrived, while your phone was still saving it. Your
  phone now waits until the photo is saved before it asks anyone for it again.
- A chat you deleted, someone you blocked or a group you left could still show up when you long-pressed the
  Knit icon, and tapping it opened an empty chat. That menu now matches your chat list and shows people's new
  photos and names.
- With content filtering on, an explicit group photo or contact photo could still appear if it came through an
  Internet relay, or after that contact next updated their profile. Knit now hides it, as it does any other
  photo the filter catches.
- A direct file send could fail with "no connection was made in time" when the message carrying its Wi-Fi
  details was lost on the way. Your phone now sends those details again until the other phone connects.
- An animated sticker or reaction image saved from another app went out as a still picture, and so did a GIF
  picked from some file managers. Both now arrive animated.
- A voice message could show a flat waveform and no length if its audio reached your phone before the message
  did, which happens most often in groups. It now shows its length and waveform in either order.
- When a Bluetooth connection to a nearby phone ended while both phones stayed close, part of it could stay
  open until Bluetooth was turned off, and photos and files from either phone moved more slowly. Your phone
  now closes it within a few seconds.
- Adding an iPhone contact from their code left "Waiting to reach…" on their profile for good, and some
  messages said an update would bring an iPhone contact files, direct transfers or forward secrecy. Neither
  happens now, since Knit for iPhone doesn't offer those.
- Tapping Paste in Add contact crashed Knit if the last thing you copied was a picture or a file. Paste now
  handles whatever you copied without crashing.
- After a contact renamed themselves, the "changed their photo" lines from before the rename showed the new
  name. Each line now shows the name they used at the time, so it agrees with the rename line next to it.

## [2.8.0](https://github.com/getknit/knit/releases/tag/v2.8.0) — 2026-10-03T03:55:42Z

> Remove a contact, clear the Nearby room, and see stuck messages get through

### Added

- You can now remove someone from your contacts using the menu on their profile. It deletes your chat with
  them from this phone, and they aren't told. People you share a group with stay in your contacts while
  you're both in it.
- You can now clear the Nearby room's messages by long-pressing it in the chat list, as you can with other
  chats. This only removes them from your phone, and the room stays in your list.
- A GIF now shows as "GIF" rather than "Photo" in the chat list, in message details and when you reply to
  one. Most GIFs from before this update still show as Photo.

### Fixed

- If the phone's secure storage didn't respond when Knit started, Knit could delete your messages and come
  back as a stranger to your contacts. Knit now waits instead, with Try again to keep everything or Start
  over if the storage never answers.
- If you and a contact added each other from links and could only reach each other through an Internet
  relay, one of you could see "Waiting for their device to answer" for up to a day. Your phones now connect
  without either of you having to write first.
- A group's new photo could flip back to the old one, and its "changed the group photo" line could jump to
  the end of the chat under someone else's name. The new photo now stays put while other phones are still
  downloading it.
- When a contact changed their photo along with their name or status, your phone could keep the old name
  or miss the new photo until they edited their profile again. Both changes now arrive together.
- When a nearby phone passed along messages from someone you hadn't met yet, most of them could take ten
  minutes to appear. They now show up together once that person's profile reaches your phone.
- Messages from someone you hadn't met could fail to appear for up to a day if the phone passing them along
  had restarted since it last heard from that person. That phone can now prove who wrote them, so they show
  up as soon as it passes them on.
- If you and a contact both wrote first while out of range of each other, or Knit had just repaired the
  encryption between you, a message could stay on one tick forever. It now gets through and shows as
  delivered.
- After restoring a backup, messages with some contacts could stay unreadable on both phones for up to six
  hours, most often with someone you only share a group with. They now get through once the two phones can
  reach each other again.
- If a message reached you through an Internet relay a moment before it arrived over the radio, a friend
  nearby who can only get it through your phone could wait up to a minute. Your phone now passes it on
  straight away.
- On a weak Bluetooth link, a message you sent while your phone was catching a nearby phone up on older
  messages could arrive minutes after the catch-up finished. That wait is now much shorter.
- If you left the Profile screen right after cropping a new photo, the photo could be lost, and the greyed-out
  Save button made it look unsaved anyway. It now saves when you confirm the crop, and a message tells you so.
- A paired LoRa board that is switched off or out of range no longer drains your battery while Knit looks for
  it. After a few quick tries your phone reconnects when the board comes back, without pausing its search for
  nearby phones every few minutes.
- A photo, file or voice message that hasn't reached your phone yet no longer keeps a spinner turning for as
  long as the chat is open. After half a minute it changes to a still hourglass, so a chat left open uses less
  battery.
- If you came near a few phones that were already connected to each other with their screens off, your phone
  could take ten minutes or more to join them over Bluetooth. It now joins within a few minutes.
- A stranger could get a group past Message Requests by naming you as its creator, so their first message
  notified you and showed up among your chats. That group now waits in Message Requests like any other
  request.
- When two phones near each other each had a LoRa board, Knit could spend the radio's airtime for hours
  re-sending delivery ticks, and new LoRa messages waited behind them. A tick now goes over LoRa only when the
  radio is how it reaches that person, and Knit waits longer between retries.
- In a chat with someone on an older Knit, the relay indicator said "Not covered yet", but relays were never
  going to carry that chat. It now explains that relays need forward secrecy, and will carry the chat once
  that person updates Knit.

## [2.7.0](https://github.com/getknit/knit/releases/tag/v2.7.0) — 2026-09-24T21:26:44Z

> Back up to one encrypted file, pause the mesh for an hour, and use less battery

### Added

- On a phone a parent or an organisation manages, Settings and Diagnostics now say so, and a permission they
  turned off names who can allow it instead of sending you to a switch you can't flip. Voice notes get the
  same Open settings dialog as the location pin.
- Scroll up through a chat and a small arrow now sits in the bottom corner to take you straight back to the
  newest message. It shows once you are a few messages up and goes away when you reach the bottom.
- Android takes an app's permissions back after a few months without use, and Knit would then have to ask
  for them again. The permissions page and Settings now show that switch beside the battery row, with a
  button to the page where it turns off.
- A Meshtastic user who messages your Knit board directly now gets one automatic reply saying nobody reads
  it and where to find Knit. The board answers each person once a day, and only if you set it up for Knit.
- Settings now has Backup and restore: your identity, contacts, groups and messages go into one encrypted
  file locked by a recovery key Knit shows once. Restore it on a new phone from the welcome screen, and use
  the backup on one phone at a time.
- If the same backup ends up on two phones, each one now says so and offers Sign out here, which clears this
  phone so it starts over with a new identity. Dismiss the notice instead if the other phone is already gone.
- The mesh notification now offers Pause 15 min and Pause 1 hour beside Stop, so another app can have
  Bluetooth for a while without you switching Knit off. The chat list shows when the pause ends, and the mesh
  comes back by itself.
- Tapping a file someone sent you now opens it. The first tap still asks where to save it and later taps open
  that copy, though archives and app packages are only ever saved, since nothing on the phone can check them.

### Changed

- Stop on the mesh notification now keeps the mesh off until you start it again, where opening Knit used to
  switch it back on. The chat list says the mesh is stopped and offers Start.
- Your phone spends less battery on a quiet mesh. Each message crosses a Bluetooth link once rather than
  twice, and a phone left alone with the screen off stops waking its Wi-Fi Aware radio every few seconds.
- A relay you have set up asks for far less while nothing is happening, and one that has gone quiet is
  tried every fifteen minutes rather than every minute. On mobile data your phone now checks in with it
  every four minutes, though the relay still checks in on its own schedule.
- Knit loads its on-device content filter when you open the app or someone comes into range, rather than
  on every background restart. A message that arrives twice is checked once.
- Knit unloads its on-device content filter after ten minutes without a message and loads it again for the
  next one, so the app holds about thirty megabytes less while nothing is happening. The first check after
  a quiet spell takes a second longer.
- A relay you have set up now learns about a new contact, or a chat that just connected, as it happens
  rather than up to fifteen seconds later. Idle, your phone looks over what it shares with the relay once
  a minute instead of four times.
- An open chat now looks up the sizes of just the pictures and files on screen, where it used to read every
  one stored on the phone each time an image arrived anywhere. A chat with no attachments skips the lookup
  entirely.
- Walking with your phone used to make Knit look for contacts and tidy up every thirty seconds or so; now it
  does that once a minute at most. The quarter-hour tidy-up skips the parts it already did within the hour, so
  an idle phone has less to do in the background.
- With the screen on and nobody around, your phone used to keep searching for Bluetooth neighbours at full
  tilt for as long as it stayed alone. After three minutes it now looks about once a minute, unless it is
  plugged in.

### Fixed

- Strangers who added you to a group you never answered no longer turn up as contacts in Search or the
  new-message picker. They appear once you accept the group, the same moment it leaves your message requests.
- On older phones, opening Knit after Android had closed it could leave the chat list empty for ten seconds
  or more. A Pixel 3 now shows your chats in about two seconds, once the first launch after this update has
  finished converting its storage.
- After a busy stretch of chat, a phone's Wi-Fi Aware radio could stop getting its short messages through
  for hours while still seeing every neighbour, so reactions and read ticks fell back to Bluetooth. The mesh
  now notices within about a minute and restarts that radio.
- A photo sent over Bluetooth could cross the air three times, because every nearby phone offered its copy
  while the first was still arriving. A phone now asks for a picture only while nothing is on the way, and a
  neighbour sends one only when asked.
- A phone on a relay with nearby phones could get a message by radio and from the relay a split second
  apart, and took the second copy as proof a neighbour had passed it on. It then skipped its own hop, and
  the phone behind it waited for the next re-offer.
- On some phones the Wi-Fi dropped every time Knit tried to open a Wi-Fi Aware connection to a neighbour.
  After the third drop Knit stops opening them from that phone and says so in Diagnostics, where you can let
  it try again; nearby phones can still connect to it.
- A public Wi-Fi that Android accepted but that silently blocked your relay left it showing as connected
  while nothing got through. The relay now reads as unreachable, and Knit reconnects as soon as your phone
  moves to another network.
- A photo waiting in a chat only ever said it would appear when a nearby device had it, even when your
  relays were live. It now also says whether a relay can bring it, or that the connected relays carry
  messages only.
- Your phone could still upload a photo to your relay right after the phone next to you passed it over
  Bluetooth or Wi-Fi, depending on which arrived first, the message or the photo. It now holds that upload
  until you are apart.
- A name or status you set moments after meeting someone could show up blank, or as the old one, on their
  phone until the next day. It reaches them right away now, and a relay no longer gets stuck syncing on it.
- A link shared into Knit from another app usually went out without its preview, because you tapped Send
  before the preview had loaded. Sending now waits a few seconds for it.
- With a LoRa board paired, Nearby and direct messages never got a link preview at all. They now attach
  one the way they attach a photo, and someone reading over the board alone sees the link without it.
- A group started while one of its members could only be reached through your relay never showed up on
  their phone until they met someone by radio. Now the group and its first message arrive over the relay
  like any other chat.
- On Android 10, 11 and 12, Knit stopped looking for phones over Wi-Fi as soon as you left the app. It
  keeps looking in the background now, and tells you when Android will only allow that with Knit open.
- Unless you had turned off battery optimisation for Knit, the mesh stayed down after a reboot until you
  next opened the app. It now comes back at boot either way.
- Now and then Android refused to let a phone accept Wi-Fi connections from its neighbours, and Knit asked
  again hundreds of times a second until something else reset the radio. It now waits between tries and
  resets the radio itself after a few.
- On a slower phone, Knit could hang for twenty seconds after a reboot or a background restart, and Android
  offered to close it. The mesh now starts without holding up the app.
- A phone drifting at the edge of Wi-Fi range made yours resend your profile every half minute, and the
  phones that heard it threw every copy away. It now goes out to each phone once, and again only after ten
  minutes.

## [2.6.0](https://github.com/getknit/knit/releases/tag/v2.6.0) — 2026-09-16T07:24:35Z

> Search every chat, send big files phone to phone, and see what your mesh carried.

### Added

- Knit now supports Material You dynamic colors, taking its palette from your wallpaper the way Android's
  own apps do. The Dynamic colors switch in Settings stays off until you turn it on, on Android 12 or
  newer, and the online dot and verified shield stay green either way.
- You can send where you are from the menu at the top of a chat. Knit reads your position only between
  that tap and the send, and the other phone gets a card that opens in any maps app. Android asks for the
  permission the first time you use it, never before.
- Settings now lets you set Knit to light or dark instead of following your phone. It follows your phone
  until you pick one, and the choice appears on Android 12 or newer.
- A message you start typing and don't send is still there when you come back to that chat, and the chat
  list shows it as "Draft:" until you send it. Every chat keeps its own.
- Send someone nearby a file that is too big to attach, from the menu in a direct message. The two phones
  connect to each other over Wi-Fi for the transfer, and the file arrives in their Downloads folder.
- Tap the magnifier at the top of the chat list to find a chat, a contact, or a message by what it said.
  Open a message from the results and its chat lands on that message. A stranger's message request stays
  out of the results until you accept it.
- The Support Knit screen now offers GitHub Sponsors alongside Ko-fi and Liberapay. Pick whichever you
  already have an account on.
- Tap the nearby count above the chat list for a new Your mesh screen: messages your phone passed along or
  handed straight to the person they were for, what it is carrying right now, and how many people it has
  met. Every number is counted on your phone and stays there.
- Tap a relay invite link and Knit adds that relay and turns relays on for you, once you have read what the
  relay will see. A contact card that names a relay you don't use now offers to add it the same way.
- Diagnostics now shows which version a connected relay is running. A relay that publishes nothing about
  itself, including one that is not Knit's own relay software, shows no version.
- Settings has a new menu with an About screen and the open-source libraries Knit is built from; tap one to
  read its license, even offline. About also shows the version, the build and where Knit was installed from,
  with a Copy button for bug reports.

### Changed

- Setting up Knit is now three pages: what it does, your name, and the permissions it needs. Only the
  nearby-devices permission gets you in; you can leave notifications and background battery use for later.
- Direct messages and group chats now keep every message, however long they run. Knit used to drop the
  oldest once a chat passed 5,000, and the Nearby room and a paired radio's channel still keep only the last
  30 days.
- The chat list now opens and updates without going back through every message you have stored. A phone
  with years of history gets to its chats as fast as a new one.
- Your name, photo and status moved to their own screen. Settings still sits in the chat list's menu, and
  the first row on it opens your profile.
- A contact's profile now opens with whether they're online, verified, blocked or open to chat, and Message
  sits at the top rather than below the technical details. Under that it lists the groups you share and when
  you first met.
- Your own profile is now grouped under What people see and This device, and Save moved up to the top bar.
  The Open to chat switch still takes effect the moment you flip it.
- Menus, cards, dialogs and sheets now match the rest of the app. They had been drawing a grey-purple from
  Material's defaults that never sat right next to Knit's coral.
- A file, link or location card in a message now carries its own colours instead of the bubble's. The same
  card had looked different depending on whether you sent the message or received it.
- On Android 11 and older, a list pulled past its end now glows Knit's coral. It had been a flat grey that
  belonged to nothing else on the screen.
- A contact with no photo now gets their own colour behind their initial, and Knit picks the same one on
  every phone and in your notifications. A chat list full of people without photos no longer looks like a
  row of identical grey circles.
- A group with no photo now shows the people in it, up to four faces in one circle, where a grey icon used
  to sit. Its notifications carry the same faces, and a group with only one other person gets a coloured
  group icon instead.
- Enter in the message field now starts a new line instead of sending. The send button sends, so you can
  write a message across several lines before you tap it, and on a hardware keyboard Ctrl+Enter sends too.
- The menu that pops up over a text field no longer offers Autofill. Android puts it on any box that could
  hold a saved password or address, and nothing you type into Knit is one.
- A stranger who floods the Nearby room can no longer push out what you and your contacts posted there:
  their oldest posts go first, and each stranger keeps at most 200. A phone in range can also only pass Knit
  so many room posts a minute.
- Settings and the permissions page now say when Knit's battery use is set to Restricted, and that the mesh
  stops as soon as you leave the app. Both offer the system page where you can change it.

### Fixed

- Diagnostics now lists Wi-Fi Aware on a phone that has no such radio, or one that needs Android 12 for it,
  and says which. That row used to be left out, which looked the same as Wi-Fi being switched off.
- A LoRa radio you never paired now reads "Not in use" in Diagnostics, and a paired one that is out of reach
  says so. Both used to sit under the same grey dot with "0 heard".
- Knit no longer repeats over your LoRa radio a message that Bluetooth or Wi-Fi has already delivered. If
  you have a board paired, its limited airtime now goes to the messages that actually need the range.
- Restarting Knit no longer makes a paired LoRa radio repeat what it has already sent. Knit now remembers
  how much airtime it has spent, so a restart can't hand the radio a fresh allowance to burn through.
- Leave a group and start it again with the same people, and the others get your messages once more. The
  chat shows you rejoined, and nobody but you can put you back in.
- Someone two phones away from you now shows up as nearby as soon as they arrive. Before, the phone in the
  middle sometimes held on to their details, so you saw them only after a minute or once they had sent
  something.
- Knit no longer crashes if Android is backing it up at the moment the mesh tries to restart. The restart
  now waits for the backup to finish, and the mesh comes back on its own rather than staying off until you
  next open Knit.
- The delivered tick on a Nearby post now reaches you over a paired LoRa radio or a relay, so you no longer
  wait for the other phone to be back on Bluetooth or Wi-Fi. Knit gives a reply a minute to carry it first,
  then sends it on its own.
- A delivered tick from someone out of range now reaches you even if you have no LoRa radio of your own. A
  phone beside you that has one passes it the last step, instead of dropping it as it used to.
- If you use a relay, Knit no longer spends your LoRa radio's airtime on direct messages the relay is already
  carrying to that person. The radio still carries the Nearby room, and messages to anyone the relay can't
  reach.
- A new group's first message now opens even when Knit was shut down on your phone between the key arriving
  and the group itself. It used to stay unreadable for up to fifteen minutes after you came back.
- A contact you could only reach through an Internet relay or a LoRa board showed as Offline on their
  profile. The status line under their name now says Reachable via relay, and Online still means your own
  radios can see them.
- A contact whose phone dated a profile, reaction, group name or photo far in the future could keep that
  version stuck on your phone for good. Knit now caps such dates at a few minutes past its own clock, the
  way it already does for messages.
- A relay that sends junk or stops answering after it connects no longer ties Knit up for minutes at a
  time or keeps a photo from ever arriving through it. Relays and Diagnostics now say what went wrong
  instead of showing it as connected.
- A phone in a group chat kept sending itself a sealed key message every hour or two, and every phone
  around it carried the copies. Knit no longer mistakes its own profile for a contact's, which is what
  started the loop.
- Knit no longer crashes when you open it again within a minute of leaving, if you have set its battery
  use to Restricted. Android stops the mesh when a restricted app leaves the screen, and opening Knit
  starts it again.
- Blocking someone no longer makes your phone keep re-syncing with the phones around it for as long as the
  block stands, which was costing radio time and battery. Anything they sent while blocked stays hidden
  after you unblock them.
- Adding a relay now works whether you type its address as wss:// or WSS://. Knit used to reject the
  capitalised one the same way it rejects an address it cannot use, with nothing to tell the two apart.
- A photo from the Nearby room that reached you over a LoRa radio while no other phone was near now loads
  once one comes back into range. It used to sit loading until you restarted Knit.
- A photo that reached you through a relay now goes on to the phone next to you that asked for it. That
  phone used to wait until it thought to ask again, which could be half an hour.
- A photo sent through a relay now goes up as soon as it's clear the radios didn't deliver it, instead of
  up to fifteen minutes later. One the two phones already passed over Bluetooth or Wi-Fi is no longer
  uploaded to the relay as well.
- Unpairing a LoRa board now always reaches your contacts. It sometimes didn't, so their phones could go
  on treating that radio's posts as yours and sending you messages through it.

## [2.5.1](https://github.com/getknit/knit/releases/tag/v2.5.1) — 2026-09-11T07:59:17Z

> A LoRa radio that stopped sending, and a new group's first message that never arrived.

### Fixed

- A paired LoRa radio no longer stops sending until you reopen Knit. Messages could pile up unsent while the
  radio still showed as connected, and nothing moved again until the app was restarted.
- The first message in a new group now reaches every member. It used to get lost on a member's phone, and
  the sender never saw a tick, because Knit sent the key for it a moment before it sent the group itself.

## [2.5.0](https://github.com/getknit/knit/releases/tag/v2.5.0) — 2026-09-08T07:54:21Z

> A Meshtastic radio for reaching far past Wi-Fi and Bluetooth, and files of any kind.

### Added

- Pair a Meshtastic radio and Knit will use it. The Nearby room and your direct messages then reach contacts
  well past where Wi-Fi and Bluetooth give out.
- Turn off the Meshtastic room in LoRa settings if you'd rather not read your radio's own channel. It leaves
  the chat list and goes quiet, and your board carries only Knit's own messages.
- A contact's post in the Meshtastic room now shows a shield when their radio signed it. On radios running
  firmware 2.8 or newer, a post can be up to 166 bytes, the most the radio can still sign.
- A contact's profile now shows the LoRa radio they say they use. The Meshtastic room prints the same number
  under a heard post, so you can compare the two.
- Paste a link into a message and, when your phone is online, a small card with the page's title and picture
  goes along with it. Off by default in Settings, since fetching the card shows the website your IP address.
- Tell people nearby you're open to chat, from Settings. When someone in radio range has said the same and
  you two have never messaged each other, you both get one nudge to say hi in the Nearby room, and their
  profile shows the flag.
- Send any kind of file in a direct message or group chat, under the same 8 MB limit photos already
  have. A received file shows its name and size, and saves wherever you point Android's file picker;
  the Nearby room stays photos only.
- React with any emoji. Long-press a message and tap the "+" beside the quick reactions to browse or
  search the whole set, and the quick row starts remembering what you actually use instead of the same
  six forever.
- A group chat now shows which members you've verified. A shield sits beside their name on every message they
  send, the same one a direct message shows in its header.

### Changed

- A chat with a lot of messages no longer opens on "No messages yet". Faint placeholder bubbles fill the
  thread while Knit loads it, so a long conversation stops looking like an empty one.
- A long chat now opens as fast as a short one. Knit loads the newest messages first and adds older ones as
  you scroll back, so a thread with thousands in it no longer stalls on the way in.
- Aliases are three words now, like ReallyJoyfulFerret. Settings and a contact's profile show the new one.
- Knit no longer feeds what is on screen to Android's content-capture service (the "app content"
  suggestions). An end-to-end-encrypted messenger has no business handing its screen text to another
  process, and long lists got smoother for it.
- Chats now say what happened in them. A quiet centered line marks a contact changing their name ("Sam is
  now Sam Vimes") or photo and a group being renamed or created, with no notification, no unread badge and
  no bump up your chat list.
- Adding someone from a contact link now says they have to add yours as well. The Add-by-link screen and
  the waiting line on their profile both carry the note, so a one-sided add no longer looks like a bug.

### Fixed

- Knit no longer gets stuck showing a blank screen. Opening it at the moment it was closing could leave it
  drawing nothing, with no way out but force-stopping it; it now notices and rebuilds its own screen.
- Phones that only relayed your messages no longer count as nearby. The online dot, chat list, group
  picker and nearby count now show only what your own radios can currently see.
- A Nearby room message sent while two radios were out of range of each other now arrives when they come
  back into range. It used to wait for the phones to get close enough for Wi-Fi or Bluetooth instead.
- Messages waiting on your Meshtastic radio now survive a dropped Bluetooth connection. Knit used to
  discard them one at a time while the phone reconnected, so a message could vanish without ever being sent.
- Message details for a room post names more of the people who got it. The list now says it may not be
  everyone who received the post.
- A message that has to travel between two Meshtastic radios now goes out as soon as there's room on the
  air. It could sit for the better part of an hour while a larger one blocked the queue ahead of it.

## [2.4.0](https://github.com/getknit/knit/releases/tag/v2.4.0) — 2026-08-31T05:12:27Z

> Voice notes, and optional Internet relays for when nobody is in radio range.

### Added

- Knit puts less on the air. Between two current phones the delivered tick — for a private message, a
  reaction, a nearby-room or group post — now crosses the Wi-Fi Aware fast lane in one packet instead of
  two, a short message likewise, and a profile in two instead of three. The frame travels in a compact
  form the receiver unpacks before checking the signature, so nothing about what is signed changes, and
  an older phone keeps receiving exactly what it did.
- Two people with the same name are now told apart. When someone nearby uses a name Knit already knows,
  both show their alias after it — the two-word name Knit gives every device, like "Sam (JoyfulFerret)" —
  in the room, the chat list, Contacts, group members and notifications, and it goes away again when the
  names differ. Your own alias is now shown in Settings under your name, and on a contact's profile, so you
  can tell someone which Sam you are. Typing an alias after "@" finds the right person to mention.
- Add a contact from a link. Too far apart to scan each other's code? Share your contact link (menu ›
  Add contact › Share link) over any messenger, and add someone from theirs — tap it, share it to
  Knit, or paste it into Add contact. Each of you ends up with the other's key pinned and in Contacts, no
  message needed; with Internet relays on, the two of you also meet at a relay before you have ever
  exchanged a message. A link is not a scan: compare safety numbers over a call if it matters who is on
  the other end.
- Voice notes. Hold the microphone in a chat to record, slide up to keep recording hands-free, and slide
  away to cancel. You hear the recording back before deciding to send it, and can add text to it like any
  other attachment. Voice notes travel exactly the way photos do — encrypted end to end, carried by nearby
  phones when you are out of range of each other, and by your Internet relays if you have turned them on.
  They are available in direct messages and group chats. They are not offered in the Nearby room, because
  Knit checks images for explicit content before they reach you and there is no equivalent check it can run
  on speech, so it does not put unchecked audio in front of strangers.
- Group delivered-ticks (the ✓✓ on your own group messages) now survive you being away: members'
  receipts are batched, encrypted, and carried by the mesh — and the Internet relays, where enabled —
  until they reach you, just like the messages themselves.
- Knit can now use Internet relays, which you turn on yourself. Knit remains a messenger that works
  with no internet and no account, but a message to somebody out of radio range used to wait for the
  two phones, or a chain of phones between them, to meet. With relays on, Knit parks a sealed copy on
  a relay server, which hands it over the next time the other phone connects. A one-time explanation
  spells out what a relay can see — your IP address, when you send, and roughly how much — and what it
  cannot: your messages or photos, who you are talking to, or who else is in a group.
- A Settings screen for relays lists the ones you use, adds and removes them, and reports each one as
  connected, still connecting, or why it refused. Knit ships with one relay already listed and unused;
  it stays inert until you turn the feature on, and removing it sticks.
- Each relay also has its own switch, so you can stop using one without deleting it. Deleting forgets
  its address and any access token it came with, which for a private relay cannot be undone; switching
  one off just stops sending to it. The main switch still decides whether sealed copies leave your phone
  at all — a relay's own only narrows which of them carry.
- Group chats travel over relays as well as direct messages, without anyone learning from the relay
  that a group exists or who is in it.
- Photos travel over relays too, in sealed pieces. A photo waits while a phone that can carry it is
  still in radio range, so an ordinary in-person exchange never touches a relay. Where a relay cannot
  take it — no photo support, or the photo is larger than any relay in your list will hold — the
  message says "Nearby only" rather than reporting a failure: it still arrives over Wi-Fi or Bluetooth
  as it always did.
- Changes to your name, status, or photo now reach people you have only ever met across a relay. They
  previously spread by radio alone, so such a contact kept whatever it saw when you were last in
  range.
- A conversation says how it is being carried. A globe appears beside the double tick when the other
  phone answered over the internet, and beside a message that arrived that way; the connection header
  says when the radios are dark and a relay is carrying the conversation. The Nearby room is exempt by
  design — it is public and unencrypted, so it is never uploaded, and says so.
- Diagnostics gains an Internet relays section: what has been sent and received over them, photo
  pieces moved, photos left to the radios, and any errors a relay reported.
- A fresh install now says what to do next. The chat list always has the Nearby room in it, so it never
  looked empty even when there was nothing to open; a short card under that row now names the two ways
  in — broadcast to everyone in range, or add one person. It disappears on its own as soon as you have
  a conversation to open.

### Changed

- Adding someone is one screen again. "Verify contact" and "Add by link" were two entries in the menu that
  did halves of the same job; they are now a single **Add contact** screen — your code to be scanned, a
  scanner for theirs, your link to send, and a box to paste the link they sent you. Nothing about how a
  contact is added changed: a scan still verifies the key on the spot, and a link still asks you to compare
  safety numbers before you trust who is on the other end.

- Knit is a smaller download and starts faster. The build strips out the parts of its bundled libraries
  the app never actually calls — about four megabytes of code that was being shipped and loaded for no
  reason. Nothing about what Knit does changed; there is just less of it to install and less for your
  phone to hold in memory while it runs.

- Nearby phones relaying your messages no longer learn what kind of attachment one carries. A photo and a
  voice note used to be told apart by a label sent alongside them in the clear; that label now travels
  encrypted with the message, where only the person you sent it to can read it. Relays still see roughly
  how large an attachment is, which they need in order to carry it for you.

### Fixed

- The last fix for phones that shut Knit down seconds after opening did not hold on the phone it was
  written for. Knit was slowing its retries down correctly, then throwing that away every time the phone
  announced anything about Wi-Fi Aware — and a phone that cannot run Wi-Fi Aware announces something after
  every refusal, so the two fed each other and Knit ended up asking hundreds of times a second. It now
  tells a radio genuinely coming back from a phone just repeating itself, never asks more than once every
  three seconds no matter what, stops entirely well before Android would step in, and remembers that it
  gave up so a restart does not start the whole thing over. Bluetooth carries the mesh throughout.
- Knit no longer gets stuck restarting on a phone where the on-device checking model won't run. The model
  that screens messages and photos runs in native code, and on unusual hardware it could close the app a
  few seconds after opening, every time, with nothing to show for it. Knit now notices that pattern, turns
  that model off, and carries on — Diagnostics says so, and offers to try it again. While it is off,
  messages in the Nearby room are still checked against the word list; direct messages, group chats and
  photos are not checked.
- Knit no longer crashes when Android restarts the mesh out of sight. Phones that run short of memory —
  and some that simply prune background apps hard — stop Knit while it is off screen and start it again a
  moment later. Since Android 12 that restart is not allowed to put the mesh notification back up, and Knit
  was treating the refusal as a crash. It now stands down quietly and picks the mesh up again the next time
  you open the app or restart your phone. To have the mesh survive on its own instead, turn on **Allow
  background battery use** during setup or from Profile.
- A relay you have configured can no longer flood the app's memory. Knit now holds only what it
  actually asked a relay for, ignores anything else the relay volunteers, and treats the relay's
  stated size limits as a claim to be capped rather than a fact. Relays were always untrusted with
  the contents of your messages; now they are untrusted with how much of your phone they can use.
- A notification can no longer be used to exhaust your phone's memory. When someone messaged you, Knit
  opened their profile photo at whatever size the picture claimed to be — and a picture that arrives from
  someone else is theirs to choose. A tiny file can unpack into hundreds of megabytes. Knit now opens every
  photo at the size it actually needs, and remembers the ones it has already opened, so a busy conversation
  does the work once instead of once per message.
- Opening "New message" no longer flashes "no contacts yet" before your contacts appear. The list takes
  about a second to read on a cold start, and the screen could not tell "still loading" from "nothing
  here", so it drew the empty state over the transition. It now shows placeholder rows that fade into the
  real ones.
- Phones a few miles away, and phones with no Wi-Fi Aware radio at all, no longer show up as directly
  connected over Wi-Fi Aware. A relayed message carries its original sender's name, and Knit was crediting
  that name with the link the message actually arrived on. It now credits the phone that put the message
  on the air, which is the only sender Wi-Fi Aware really tells it about.
- Knit no longer re-downloads the same messages from a relay over and over. Relays hold a sealed copy
  longer than a phone keeps one, so for the back half of that window Knit kept asking for messages it had
  already delivered and thrown away, on every reconnect, and never counted a conversation as caught up.
  It now remembers that it dealt with them.

## [2.3.1](https://github.com/getknit/knit/releases/tag/v2.3.1) — 2026-08-27T19:50:27Z

> One fix, for phones that were being shut down seconds after Knit opened.

### Fixed

- Knit no longer disappears seconds after you open it on a phone whose Wi-Fi chip will not run Wi-Fi
  Aware. Some phones report Wi-Fi Aware as available and then refuse to hand it over while Wi-Fi is
  connected, and Knit kept asking every three seconds, forever — each attempt costing the system a
  little memory it never got back. Android eventually stopped the app for asking too often: within a
  minute of opening it, over and over, with nothing in the logs to explain why. Knit now slows those
  attempts down and gives up on a radio that keeps refusing, then picks it up again if Wi-Fi Aware
  becomes usable. Bluetooth carried the mesh the whole time, which is why messages still went through.

## [2.3.0](https://github.com/getknit/knit/releases/tag/v2.3.0) — 2026-08-24T05:56:14Z

> Forward secrecy for direct messages and group chats, encrypted delivery receipts and reactions,
> taking a photo without leaving the chat, and a crash report you can read before deciding to send it.

### Added

- Direct messages between updated phones are now forward-secret. Each conversation derives its own key
  material from a prekey published in your profile, then re-keys as the conversation goes back and
  forth, and drops the old keys. Someone who records traffic today and gets hold of a phone later
  cannot read the earlier messages.
- Group chats gain the same property. Every member drives their own key chain and hands its current
  seed to the others inside encrypted direct messages. A group's info screen says whether the group is
  running the new scheme or still waiting on somebody to update.
- Delivery receipts and reactions are encrypted. Until now they crossed the mesh readable by any phone
  relaying them, so an onlooker could tell when a message reached you, and who reacted to which
  message with what. They now travel sealed and look like ordinary messages on the wire.
- You can take a photo without leaving the chat. Long-press the attach button — the round button beside
  an empty message field — and a viewfinder opens in place of the conversation. The shot is sent as an
  attachment without ever being written to your gallery or handed to another app.
- Long-pressing a message offers "Message info": who sent it, when, whether it has been delivered and
  how it travelled, and the full list of who reacted with each emoji, which the reaction tally on the
  bubble does not show.
- Message info also says *when* a message reached you, on your own phone's clock, beside the time its
  author says they sent it. The gap between the two is how long the mesh took to carry it — sometimes
  seconds, sometimes hours if it came the long way round through someone else's phone. A direct message
  you sent shows the moment it landed on theirs. Messages already on your phone have no arrival time and
  never will: Knit wasn't watching for it then, and would rather say nothing than guess.
- Knit records its own crashes on the device. A Diagnostics row shows the report, with identifiers,
  file paths and contact names stripped out of it, and you decide what happens next — copy it, share
  it, or open a prefilled bug report. Nothing is uploaded, and there is no code in Knit that could
  upload it.

### Changed

- Chats with a phone on an older version keep working, on the previous encryption scheme. A group
  falls back the same way while any one member has not updated, and moves over on its own once
  everyone has.
- The Profile entry in the overflow menu is now called Settings, since the screen also holds settings
  that are not about you, such as content filtering.

### Fixed

- Saving a received photo to your gallery now saves the photo. Attachments in direct messages and
  group chats are stored encrypted, and the export wrote those encrypted bytes to Pictures/Knit under
  an image name — an unopenable file, reported as a success.
- Editing your name, status or photo now reaches the other phone straight away. An edit made soon
  after first contact was re-sent under a label the mesh had already seen, so it was discarded on
  arrival and stayed invisible for up to twelve hours.

## [2.2.3](https://github.com/getknit/knit/releases/tag/v2.2.3) — 2026-08-13T02:38:41Z

> A themed launcher icon, and a launch screen that follows the system light/dark theme.

### Added

- The launcher icon supplies a monochrome layer, so on Android 13 and newer it takes part in themed-icon
  colour schemes instead of falling back to a generic shape.

### Fixed

- Starting Knit on a dark-themed device no longer flashes a near-white screen before the app draws. The
  launch window and splash background now track the system theme, in lockstep with the in-app colours.

## [2.2.2](https://github.com/getknit/knit/releases/tag/v2.2.2) — 2026-07-31T22:22:03Z

> Fixes a crash in "Scan their code".

### Fixed

- "Scan their code" no longer crashes when the camera opens. The scanner has been rebuilt on CameraX;
  the library it used before could crash the app on devices whose camera reports one frame size and
  delivers another, which is why it worked on some phones and not others. Decoding now treats any
  unexpected frame as a frame without a code in it.
- Declining the camera permission, or running on a device with no camera, now shows an explanation
  instead of a blank screen. Showing your own code still works either way.

## [2.2.1](https://github.com/getknit/knit/releases/tag/v2.2.1) — 2026-07-23T03:08:44Z (routine)

> The first release available on F-Droid. A build-only change with no code or feature differences
> from 2.2.0.

The release APK no longer embeds Android's "dependency metadata" signing block, which F-Droid does
not permit and which was not reproducible. The app behaves identically to 2.2.0; upgrading matters
only if you want the build F-Droid distributes.

## [2.2.0](https://github.com/getknit/knit/releases/tag/v2.2.0) — 2026-07-22T22:20:29Z

> The first release published on F-Droid, and the first built reproducibly: F-Droid rebuilds Knit
> from source, byte-compares its result against ours, and ships ours.

### Added

- The Support Knit screen offers Liberapay alongside Ko-fi.

### Changed

- Release builds are reproducible. F-Droid rebuilds this release from source and byte-compares it
  against the APK on Knit's GitHub Releases page, then distributes ours — so one signed APK serves
  F-Droid, a direct download, and Knit's own offline "share the app" feature alike, and a phone
  handed Knit over the mesh can still take updates normally.

## About this file

This heading does not match the release-heading grammar, so a consumer skips it, the same way it
skips `## Unreleased` above.

New entries are held to `.agents/rules/changelog.md`: two sentences, about forty words, run through the
`humanizer` skill. Sections below `## Unreleased` are a published record and are never restyled to it.

This changelog follows the provisional changelog standard drafted at
[whatsnew.fyi](https://whatsnew.fyi/product/knit) — YAML frontmatter, one `##` heading per release
newest first, and [Keep a Changelog](https://keepachangelog.com)'s six categories. Releases before
2.2.0 are on the [releases page](https://github.com/getknit/knit/releases), which is what
`document.older` points at.
