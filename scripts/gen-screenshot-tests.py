#!/usr/bin/env python3
"""Generate the Compose preview screenshot tests in `app/src/screenshotTest/`.

    python3 scripts/gen-screenshot-tests.py          # rewrite the wrapper files
    python3 scripts/gen-screenshot-tests.py --check  # fail if they are stale (a preview has no test)
    python3 scripts/gen-screenshot-tests.py --manifest PATH  # list every preview as JSON, for weblate-screenshots.py

Then re-render the references with `./gradlew :app:updateDebugScreenshotTest` and review the PNG diff.

**What it makes.** The Compose Preview Screenshot Testing plugin only renders `@PreviewTest` functions in the
`screenshotTest` source set, so every `@Preview` in `app/src/main` gets a one-line wrapper there that calls it:
`fun ChatScreenDm() = ChatScreenDmPreview()`. One file per UI package (`ui.chat` -> `ChatScreenshots.kt`), in
source order, the wrapper named for the preview without its `Preview` suffix. The wrapper's own annotations
decide how it renders: `@ScreenShots` (a fixed phone-sized canvas, light + dark) for a preview that draws a
whole screen, `@ComponentShots` (content-sized) for everything else, each light, dark, long text (en-XA) and
right to left (ar-XB) — both in
`ScreenshotPreviews.kt`, which this script does not touch. The sample data stays in main, in one place.

**The judgement calls live in the tables below**: which previews draw a screen (`SCREEN_CALLS`), which keep a
main-side size the light/dark pair would drop (`CUSTOM`), which draw each screen at its longest (`WORST_CASE`;
every screen is there, in `SAFE` with why nothing can squeeze its controls, or in `OWED`), which also render at a
large font scale (`EXTRA`), and which a single-frame render cannot draw at all (`EXCLUDE`, each with its reason).

**A preview must be public and deterministic.** A `private` one stops the script (make it public — the
convention in `ui/preview/PreviewSupport.kt`). Time comes from `PREVIEW_NOW`, never the wall clock; the zone
and locale are pinned on the screenshot tasks in `app/build.gradle.kts`. A preview whose content arrives on a
later frame (a `LaunchedEffect`, `produceState`, `onSizeChanged`) renders as that first frame — start it
settled under `LocalInspectionMode` (see `EncryptionSection`'s QR) or accept the partial image.
"""

import collections
import json
import os
import re
import sys
from pathlib import Path

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
SRC = os.path.join(ROOT, "app/src/main/java")
OUT = os.path.join(ROOT, "app/src/screenshotTest/kotlin/app/getknit/knit/screenshot")
HAND_WRITTEN = {"ScreenshotPreviews.kt"}

# A preview whose body calls one of these draws a whole screen; the onboarding pages fill one too, and the call
# screen's previews draw it through `PreviewCall`.
SCREEN_CALLS = re.compile(r"\b(\w+ScreenContent|DonateScreen|StorageUnavailableScreen|FullscreenImageViewer|PreviewCall)\(")

# File stem per UI package, where capitalising the package name would read wrong.
FILE_NAMES = {
    "ui": "App",
    "addcontact": "AddContact",
    "callsettings": "CallSettings",
    "chatlist": "ChatList",
    "components": "Component",
    "devview": "DevView",
    "signout": "SignOut",
    "yourmesh": "YourMesh",
}

# Previews whose own @Preview carries something the shared annotations would drop. Each keeps the long-text and
# right-to-left renders `@ComponentShots` and `@ScreenShots` give every other subject (`ScreenshotPreviews.kt`).
CUSTOM = {
    # The skeleton fills its height; main pins it at 420 dp.
    "ChatSkeletonPreview": [
        '@Preview(name = "Light", showBackground = true, heightDp = 420, locale = ENGLISH)',
        (
            '@Preview(name = "Dark", showBackground = true, heightDp = 420, locale = ENGLISH, '
            "uiMode = Configuration.UI_MODE_NIGHT_YES)"
        ),
        '@Preview(name = "LongText", showBackground = true, heightDp = 420, locale = LONG_TEXT)',
        '@Preview(name = "Rtl", showBackground = true, heightDp = 420, locale = RIGHT_TO_LEFT)',
    ],
    # The caller's context is the one call screen main also checks on a small phone, where it competes with the
    # answer buttons for height.
    "CallScreenCallerContextPreview": [
        '@Preview(name = "Light", showBackground = true, device = "spec:width=411dp,height=891dp", locale = ENGLISH)',
        '@Preview(',
        '    name = "Dark",',
        '    showBackground = true,',
        '    device = "spec:width=411dp,height=891dp",',
        '    locale = ENGLISH,',
        '    uiMode = Configuration.UI_MODE_NIGHT_YES,',
        ')',
        '@Preview(name = "LongText", showBackground = true, device = "spec:width=411dp,height=891dp", locale = LONG_TEXT)',
        '@Preview(name = "Rtl", showBackground = true, device = "spec:width=411dp,height=891dp", locale = RIGHT_TO_LEFT)',
        '@Preview(name = "Small", showBackground = true, device = "spec:width=360dp,height=640dp", locale = ENGLISH)',
        '@Preview(name = "SmallLongText", showBackground = true, device = "spec:width=360dp,height=640dp", locale = LONG_TEXT)',
    ],
    # GitHub #62: a connected call's face, a wrapped name and a quality note crowd the caller's card on a phone of
    # this height, which is what picks the face's size.
    "CallScreenLongNameCallerPreview": [
        '@Preview(name = "Light", showBackground = true, device = "spec:width=411dp,height=810dp", locale = ENGLISH)',
        '@Preview(name = "LongText", showBackground = true, device = "spec:width=411dp,height=810dp", locale = LONG_TEXT)',
        '@Preview(name = "Rtl", showBackground = true, device = "spec:width=411dp,height=810dp", locale = RIGHT_TO_LEFT)',
    ],
    # The sticker-pack consent at its longest on a phone on its side: about 250 dp of card, where the words scroll
    # above Add and Not now (they were pushed out of the card before).
    "StickerPackImportLandscapePreview": [
        '@Preview(name = "Light", showBackground = true, device = "spec:width=640dp,height=360dp", locale = ENGLISH)',
        '@Preview(name = "LongText", showBackground = true, device = "spec:width=640dp,height=360dp", locale = LONG_TEXT)',
        '@Preview(name = "Rtl", showBackground = true, device = "spec:width=640dp,height=360dp", locale = RIGHT_TO_LEFT)',
    ],
}

# Every screen is in exactly one of the three tables below; a screen in none stops the script. A screen whose controls
# sit under content that can grow (a name, a notice, a list of who is in a call) and does not scroll with it names, in
# WORST_CASE, previews that draw that content at its longest: the preview layout audit composes each at 360x640, in
# long text and at a large font, and fails a control the frame squeezed, so it can only catch what some preview draws.
# Each also gets references at that size (WORST_CASE_SHOTS, or its CUSTOM entry, which must carry both small renders).
# A screen whose controls nothing can squeeze goes in SAFE with why (its content scrolls with or above them in a
# weighted slot, or they sit on an overlay). A screen known to need a worst case it does not have yet goes in OWED with
# what is missing: a debt in plain sight, not a pass. The family is the screen function a preview calls
# (`SCREEN_CALLS`), `CallScreen` for `PreviewCall`, and an onboarding page's own name. `.agents/rules/coding.md` has
# the layout rule; `context/testing.md` the audit. A sheet or a dialog is not a screen here: the audit draws a sheet's
# body as tall as its content and a dialog not at all, so neither can be squeezed in it.
WORST_CASE = {
    # The walkie's controls under a long name, the link notice and a two-line talk line; a group's participant strip and
    # its relay notice; the transcript's card where they leave it no room; the caller's card against the answer buttons
    # (GitHub #62).
    "CallScreen": [
        "CallScreenWalkieCrowdedPreview",
        "CallScreenWalkieGroupUnlinkedPreview",
        "CallScreenWalkieGroupRelayLockedPreview",
        "CallScreenWalkieGroupTranscriptPreview",
        "CallScreenCallerContextPreview",
    ],
    # The banners pinned over the list, at their tallest: the clone banner over the critical radio warning, or over
    # the mesh's own pause (the view model never shows the two beside each other). The list gives way to them.
    "ChatListScreenContent": [
        "ChatListScreenBannersRadioPreview",
        "ChatListScreenBannersPausedPreview",
    ],
    # The composer at its tallest over a keyboard's room: mention suggestions, a reply and a link preview loading over
    # the field and Send, which keep their height while the rows above scroll, short of the top bar; and an edit's banner
    # over a long message's words, beside Save (ADR 2026-12.awwd).
    "ChatScreenContent": ["ChatScreenComposerCrowdedPreview", "ChatScreenComposerEditingPreview"],
    # The consent card over its scrim: an icon beside the request line, and a caller, title and publisher at their 48
    # characters, in the one weighted, scrolling child above Add and Not now.
    "StickerPackImportScreenContent": ["StickerPackImportLongestPreview"],
}

SAFE = {
    "AboutScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "AddContactScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "BackgroundRunningScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "CallSettingsScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "ChatMediaScreenContent": "the tab row, then the grid or list last",
    "AppearanceScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "ChatSettingsScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "CommonsDetailsScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "ContactsScreenContent": "Scaffold body: a lazy list last, its actions in the list or the top bar; the empty state is short",
    "CrashLogScreenContent": "Scaffold body: a lazy list last, its actions in the list or the top bar",
    "DiagnosticsScreenContent": "Scaffold body: a lazy list last, its actions in the list or the top bar",
    "DonateScreen": "Scaffold body: one scrolling column, its controls inside",
    "EventConsoleScreenContent": "Scaffold body: a lazy list last, its actions in the list or the top bar",
    "FieldLogScreenContent": "Scaffold body: a lazy list last, its actions in the list or the top bar",
    "FullscreenImageViewer": "an overlay on the image; the name row is weighted and one line",
    "GroupDetailsScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "InternetRelayScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "LicenseTextScreenContent": "Scaffold body: a lazy list last, its actions in the list or the top bar",
    "LicensesScreenContent": "Scaffold body: a lazy list last, its actions in the list or the top bar",
    "LoraRadioScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "MessageDetailsScreenContent": "Scaffold body: a lazy list last, its actions in the list or the top bar",
    "MessageRequestsScreenContent": "Scaffold body: a lazy list last, its actions in the list or the top bar",
    "NamePage": "a scrolling column; the onboarding footer is fixed",
    "OnboardingScreenContent": "the pager's pages scroll; its footer is a dot row and one button",
    "PermissionsPage": "a scrolling column; the onboarding footer is fixed",
    "PhotoEditorScreenContent": "the photo is the weighted child; the bars above and below are one-line rows of 48 dp icons, no text, the colour and tool rows scrolling sideways; the crop's two buttons sit over the photo",
    "PresetPage": "a scrolling column; the onboarding footer is fixed",
    "ProfileDetailsScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "ProfileScreenContent": "Scaffold body: one scrolling column, its controls inside; Save is in the top bar",
    "RedactReviewScreenContent": "an overlay: the status at the top, the controls at the bottom",
    "RelayDetailScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "SearchScreenContent": "Scaffold body: a lazy list last, its actions in the list or the top bar",
    "SettingsScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "PttSettingsScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "ShareTargetScreenContent": "Scaffold body: a lazy list last, its actions in the list or the top bar",
    "StartingPointScreenContent": "Scaffold body: one scrolling column, its controls inside",
    "StickerPacksScreenContent": "Scaffold body: a lazy list last, Remove in each row; the empty state is one short text",
    "StorageUnavailableScreen": "one scrolling column, its buttons inside",
    "WelcomePage": "a scrolling column; the onboarding footer is fixed",
    "YourMeshScreenContent": "Scaffold body: one scrolling column, its controls inside",
}

OWED: dict[str, str] = {}

WORST_CASE_SHOTS = [
    '@Preview(name = "Light", showBackground = true, device = "spec:width=411dp,height=891dp", locale = ENGLISH)',
    '@Preview(name = "LongText", showBackground = true, device = "spec:width=411dp,height=891dp", locale = LONG_TEXT)',
    '@Preview(name = "Rtl", showBackground = true, device = "spec:width=411dp,height=891dp", locale = RIGHT_TO_LEFT)',
    '@Preview(name = "Small", showBackground = true, device = "spec:width=360dp,height=640dp", locale = ENGLISH)',
    '@Preview(name = "SmallLongText", showBackground = true, device = "spec:width=360dp,height=640dp", locale = LONG_TEXT)',
]

# Screen functions whose family reads better under another name.
FAMILY_NAMES = {"PreviewCall": "CallScreen"}

# Previews also rendered at a large font scale: (wrapper suffix, KDoc, scale).
EXTRA = {
    "ConversationListItemDmPreview": (
        "LargeText",
        "The DM row at the largest system font scale, where the title, preview and time compete for one line.",
        2,
    ),
    "PermissionsPagePreview": ("LargeText", "The permissions page at 1.5x, the scale main's own preview checks.", 1.5),
    "MessageBubbleMineEditedPreview": (
        "LargeText",
        "An edited message's footer at 1.5x: Edited, the time and the unconfirmed tick on one line.",
        1.5,
    ),
}

# Previews a single-frame render cannot draw.
EXCLUDE = {
    # A Popup is its own window, which layoutlib's capture leaves out: the image is an empty box.
    "ReactionPickerPreview",
}

PREVIEW = re.compile(r"@Preview[^\n]*\n(?:@[^\n]*\n)*(private )?fun (\w+)\(\)")


def family_of(name, pkg, body):
    """The screen a preview draws (see WORST_CASE), or None for a component."""
    call = SCREEN_CALLS.search(body)
    if call:
        return FAMILY_NAMES.get(call.group(1), call.group(1))
    page = re.match(r"(\w+?Page)", name)
    return page.group(1) if pkg.endswith(".onboarding") and page else None


def check_screens(families):
    """Every screen family in one of WORST_CASE, SAFE and OWED, and each worst case a preview of its own family."""
    tables = {"WORST_CASE": WORST_CASE.keys(), "SAFE": SAFE.keys(), "OWED": OWED.keys()}
    seen = collections.Counter(f for keys in tables.values() for f in keys)
    twice = sorted(f for f, c in seen.items() if c > 1)
    if twice:
        sys.exit(f"in more than one of WORST_CASE, SAFE and OWED: {', '.join(twice)}")
    stale = sorted(seen.keys() - families.keys())
    if stale:
        sys.exit(f"WORST_CASE, SAFE or OWED names a screen no preview draws: {', '.join(stale)}")
    unsorted = sorted(families.keys() - seen.keys())
    if unsorted:
        sys.exit(
            f"screens in none of WORST_CASE, SAFE and OWED: {', '.join(unsorted)}. Put each in one (see the comment"
            " above WORST_CASE): a screen with controls under content that grows and does not scroll needs a worst case."
        )
    for family, previews in WORST_CASE.items():
        for n in previews:
            if n not in families[family]:
                sys.exit(f"WORST_CASE[{family!r}] names {n}, which is not a preview of that screen")
            shots = " ".join(CUSTOM.get(n, WORST_CASE_SHOTS))
            if 'name = "Small"' not in shots or 'name = "SmallLongText"' not in shots:
                sys.exit(f"{n} is a worst case, so its CUSTOM entry must render Small and SmallLongText at 360x640")


def collect():
    """{package: [(preview function, draws a screen, the JVM class it compiles into)]} in source order."""
    by_pkg = collections.OrderedDict()
    families = {}
    for dirpath, _, files in sorted(os.walk(SRC)):
        for f in sorted(files):
            if not f.endswith(".kt"):
                continue
            src = Path(dirpath, f).read_text(encoding="utf-8")
            if "@Preview" not in src:
                continue
            pkg = re.search(r"^package (\S+)", src, re.MULTILINE).group(1)
            for m in PREVIEW.finditer(src):
                name = m.group(2)
                if m.group(1):
                    sys.exit(f"{f}: {name} is private; make it public so a screenshot test can call it")
                if name in EXCLUDE:
                    continue
                nxt = src.find("@Preview", m.end())
                body = src[m.end() : m.end() + 400 if nxt < 0 else min(nxt, m.end() + 400)]
                family = family_of(name, pkg, body)
                screen = family is not None
                if screen:
                    families.setdefault(family, []).append(name)
                by_pkg.setdefault(pkg, []).append((name, screen, f"{pkg}.{Path(f).stem}Kt"))
    wrappers = [n.removesuffix("Preview") for v in by_pkg.values() for n, *_ in v]
    dupes = sorted(n for n, c in collections.Counter(wrappers).items() if c > 1)
    if dupes:
        sys.exit(f"two previews would share a wrapper name: {', '.join(dupes)}")
    check_screens(families)
    return by_pkg


def render(pkg, previews):
    imports = {"androidx.compose.runtime.Composable", "com.android.tools.screenshot.PreviewTest"}
    worst = {n for ns in WORST_CASE.values() for n in ns}
    if any(n in CUSTOM or n in EXTRA or n in worst for n, *_ in previews):
        imports.add("androidx.compose.ui.tooling.preview.Preview")
    imports |= {f"{pkg}.{n}" for n, *_ in previews}
    out = []
    for n, screen, _ in previews:
        w = n.removesuffix("Preview")
        out.append("@PreviewTest")
        out += CUSTOM.get(n, WORST_CASE_SHOTS if n in worst else ["@ScreenShots" if screen else "@ComponentShots"])
        out += ["@Composable", f"fun {w}() = {n}()", ""]
        if n in EXTRA:
            suffix, doc, scale = EXTRA[n]
            # 1.5 is named 1_5: the plugin cuts a reference's file name at its last dot, so "Light-1.5x" was stored as
            # 5x_<hash>_0.png, the same name as any other package's 1.5x preview of the same parameters.
            label = f"{scale}x".replace(".", "_")
            out += [
                f"/** {doc} */",
                "@PreviewTest",
                f'@Preview(name = "Light-{label}", showBackground = true, fontScale = {scale}f, locale = ENGLISH)',
                (
                    f'@Preview(name = "Dark-{label}", showBackground = true, fontScale = {scale}f, locale = ENGLISH, '
                    "uiMode = Configuration.UI_MODE_NIGHT_YES)"
                ),
                "@Composable",
                f"fun {w}{suffix}() = {n}()",
                "",
            ]
    dotted = sorted({m for line in out for m in re.findall(r'@Preview\(name = "([^"]*\.[^"]*)"', line)})
    if dotted:
        sys.exit(f"a preview name with a dot loses all before its last dot in the reference's file name: {', '.join(dotted)}")
    # Only where a wrapper renders dark: a worst case or a custom size without one leaves it unused, which detekt fails.
    if any("Configuration." in line for line in out):
        imports.add("android.content.res.Configuration")
    head = ["package app.getknit.knit.screenshot", ""]
    head += [f"import {i}" for i in sorted(imports)]
    head += ["", f"// Screenshot tests over the previews in `{pkg.removeprefix('app.getknit.knit.')}`.", ""]
    return "\n".join(head + out).rstrip() + "\n"


def file_stem(pkg):
    """`app.getknit.knit.ui.yourmesh` -> `YourMesh`: the wrapper file is `<stem>Screenshots.kt`."""
    seg = pkg.rsplit(".", 1)[1]
    return FILE_NAMES.get(seg, seg[:1].upper() + seg[1:])


def write_manifest(path):
    """One entry per wrapped preview: what `PreviewStringsTest` invokes and where its references live."""
    entries = [
        {"wrapper": n.removesuffix("Preview"), "class": cls, "method": n, "screen": screen, "stem": file_stem(pkg)}
        for pkg, previews in collect().items()
        for n, screen, cls in previews
    ]
    Path(path).write_text(json.dumps(entries, indent=1) + "\n", encoding="utf-8")
    print(f"✓ wrote {len(entries)} previews to {path}")


def main():
    args = sys.argv[1:]
    if "--manifest" in args:
        return write_manifest(args[args.index("--manifest") + 1])
    check = "--check" in args
    wanted = {}
    for pkg, previews in collect().items():
        wanted[f"{file_stem(pkg)}Screenshots.kt"] = render(pkg, previews)
    present = {f for f in os.listdir(OUT) if f.endswith(".kt") and f not in HAND_WRITTEN}
    stale = sorted(
        f
        for f in wanted.keys() | present
        if f not in wanted or f not in present or Path(OUT, f).read_text(encoding="utf-8") != wanted[f]
    )
    if check:
        if stale:
            sys.exit(f"stale screenshot tests: {', '.join(stale)} — run python3 scripts/gen-screenshot-tests.py")
        print(f"✓ screenshot tests are up to date ({sum(t.count('@PreviewTest') for t in wanted.values())} subjects)")
        return
    for f in present - wanted.keys():
        os.remove(os.path.join(OUT, f))
    for f, text in wanted.items():
        Path(OUT, f).write_text(text, encoding="utf-8")
    print(f"✓ wrote {len(wanted)} files, {sum(t.count('@PreviewTest') for t in wanted.values())} subjects")


if __name__ == "__main__":
    main()
