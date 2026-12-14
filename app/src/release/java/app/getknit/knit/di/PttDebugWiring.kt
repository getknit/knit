package app.getknit.knit.di

import app.getknit.knit.ptt.PttButtonLink

/** Release-variant PTT wiring: the button's own link, nothing injected (the debug variant lets the bridge press it). */
fun pttLinkForBuild(link: PttButtonLink): PttButtonLink = link
