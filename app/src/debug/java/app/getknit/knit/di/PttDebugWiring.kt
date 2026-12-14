package app.getknit.knit.di

import app.getknit.knit.debug.ptt.BridgedPttButtonLink
import app.getknit.knit.ptt.PttButtonLink

/** Debug-variant PTT wiring: the button's link, plus presses the debug bridge makes (`…debug.PTT`). */
fun pttLinkForBuild(link: PttButtonLink): PttButtonLink = BridgedPttButtonLink(link).also { BridgedPttButtonLink.current = it }
