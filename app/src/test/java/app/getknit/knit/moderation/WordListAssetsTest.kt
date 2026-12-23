package app.getknit.knit.moderation

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.moderation.NameScreen.Audience
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileNotFoundException

/**
 * [WordList] over the merged assets, the path the app takes. The lists' own contracts ([WordListTest], [SlurListTest],
 * [NameListsTest]) read the files from disk through [ShippedWordList], and [WordList] answers a missing asset with an
 * empty list, so without this a renamed or unpackaged list would turn its filter off with every test green.
 */
@RunWith(AndroidJUnit4::class)
class WordListAssetsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun theProfanityAndSlurListsLoadWhole() {
        assertLoads(ShippedWordList.PROFANITY, WordList.loadProfanity(context))
        assertLoads(ShippedWordList.SLURS, WordList.loadSlurs(context))
    }

    /** The screen keeps its lists to itself, so it is compared by verdict, over names that need each of the five. */
    @Test
    fun theNameScreenIsBuiltFromAllFiveLists() {
        val lists = NAME_SCREEN_LISTS.associateWith(ShippedWordList::read)
        val names =
            lists.values
                .flatten()
                .distinct()
                .flatMap { listOf(it, "zq${it}zq") }

        fun NameScreen.verdicts(name: String) = Audience.entries.map { check(name, it).category }

        val shipped = screenOf(lists)
        NAME_SCREEN_LISTS.forEach { missing ->
            val without = screenOf(lists + (missing to emptyList()))
            assertTrue("no name here needs $missing", names.any { without.verdicts(it) != shipped.verdicts(it) })
        }
        val loaded = WordList.nameScreen(context)
        val wrong = names.count { loaded.verdicts(it) != shipped.verdicts(it) }
        assertEquals("names the loaded screen judges differently, of ${names.size}", 0, wrong)
    }

    @Test
    fun anUnreadableListIsEmptyRatherThanACrash() {
        val broken = mockk<Context> { every { assets.open(any()) } throws FileNotFoundException("gone") }
        assertEquals(emptyList<String>(), WordList.loadProfanity(broken))
        assertEquals(emptyList<String>(), WordList.loadSlurs(broken))
    }

    private fun assertLoads(
        file: String,
        loaded: List<String>,
    ) {
        assertTrue("$file did not load", loaded.isNotEmpty())
        assertTrue("$file loaded other terms than it ships", loaded == ShippedWordList.read(file))
    }

    private fun screenOf(lists: Map<String, List<String>>) =
        NameScreen(
            slurs = lists.getValue(ShippedWordList.SLURS),
            profanity = lists.getValue(ShippedWordList.PROFANITY),
            embeddable = lists.getValue(ShippedWordList.NAME_EMBEDDABLE),
            exclusions = lists.getValue(ShippedWordList.NAME_EXCLUSIONS),
            allowedNames = lists.getValue(ShippedWordList.NAME_ALLOWED),
        )

    private companion object {
        val NAME_SCREEN_LISTS =
            listOf(
                ShippedWordList.SLURS,
                ShippedWordList.PROFANITY,
                ShippedWordList.NAME_EMBEDDABLE,
                ShippedWordList.NAME_EXCLUSIONS,
                ShippedWordList.NAME_ALLOWED,
            )
    }
}
