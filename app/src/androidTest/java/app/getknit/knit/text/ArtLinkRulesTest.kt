package app.getknit.knit.text

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.ui.chat.findUrls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pins `findUrls`' link rules on ART, whose `java.util.regex` is ICU, where the JVM unit tests (`MentionTextTest`)
 * run on the desktop JDK and cannot see where the two disagree (GitLab #385). Under `(?i)` ICU folds case across
 * Unicode, so U+017F (long s) matches `s` there and not on the JDK; the prefix is spelled in both ASCII cases so that
 * neither links `httpſ://`. ICU's `\s` is Unicode White_Space where the JDK's is ASCII, which is why the pattern ends
 * a link by general category instead. Pure calls: nothing here needs the app, a seed or a clean slate.
 */
@RunWith(AndroidJUnit4::class)
class ArtLinkRulesTest {
    @Test
    fun icuFoldsLongSUnderCaseInsensitiveMatching() {
        // The premise: if this stops holding, the long-s case below no longer guards anything on this runtime.
        assertTrue(Regex("(?i)https://").matches("http\u017F://"))
    }

    @Test
    fun aSchemeSpelledWithALongSIsNoLink() {
        assertTrue(findUrls("http\u017F://a.example").isEmpty())
        assertTrue(findUrls("HTTP\u017F://a.example").isEmpty())
        assertTrue(findUrls("see http\u017F://a.example now").isEmpty())
    }

    @Test
    fun theSchemeStillMatchesInEitherAsciiCase() {
        assertEquals(
            listOf("HTTPS://A.example", "Http://b.example", "https://WwW.c.example"),
            findUrls("HTTPS://A.example Http://b.example WwW.c.example").map { it.url },
        )
    }

    @Test
    fun aLinkEndsAtTheSameCharactersAsOnTheJdk() {
        // The same list as MentionTextTest: spaces and separators, invisible separators, a bidi override, VT (which
        // ICU's \s leaves out) and the letters that draw as blank.
        val separators =
            listOf('\u00A0', '\u2002', '\u3000', '\u2028', '\u200B', '\u2060', '\uFEFF', '\u202E', '\u000B') +
                listOf('\u115F', '\u1160', '\u3164', '\uFFA0', '\u2800')
        for (sep in separators) {
            val label = "U+%04X".format(sep.code)
            assertEquals(label, "https://a.example", findUrls("https://a.example${sep}official site").single().url)
            assertEquals(label, "https://a.example/x", findUrls("https://a.example/x${sep}official site").single().url)
        }
    }
}
