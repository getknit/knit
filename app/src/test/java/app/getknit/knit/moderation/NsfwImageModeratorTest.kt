package app.getknit.knit.moderation

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.getknit.knit.data.settings.ModelLoadJournal
import app.getknit.knit.data.settings.ModelLoadState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [NsfwImageModerator] sits on the inbound blob path, so a photo from anyone reaches it with no action of the
 * recipient's. With no usable model it lets every picture through rather than failing (ADR 037, ADR 2026-09.cq9z):
 * a missing or broken asset, or a model the poison-pill guard has latched off, degrades to allow-all and never throws.
 * The image twin of `MlTextModeratorWarmUpTest`; Robolectric hosts the `Context` and the `Bitmap`, and the asset path
 * points nowhere so the test stays off the real model and native TFLite.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class NsfwImageModeratorTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun picture(): Bitmap = createBitmap(4, 4)

    private fun TestScope.moderatorWithMissingModel(guard: ModelLoadGuard? = null) =
        NsfwImageModerator(
            context,
            modelAsset = "moderation/does-not-exist.tflite",
            guard = guard,
            scope = backgroundScope,
        )

    @Test
    fun aMissingModelLetsEveryPictureThrough() =
        runTest {
            val moderator = moderatorWithMissingModel()

            val verdict = moderator.classify(picture())

            assertTrue("no model must never block a picture: $verdict", verdict.allowed)
            assertFalse("nothing was loaded, so nothing is held in memory", moderator.isResident)
        }

    /**
     * A failed load is spent for the process: the lease never reloads an engine it could not build, so the next
     * picture, even one after the idle window, does not go back through the guard. The journal sees one attempt.
     */
    @Test
    fun aFailedLoadIsNotRetriedOnTheNextPicture() =
        runTest {
            val journal = CountingJournal()
            val moderator = moderatorWithMissingModel(guard = ModelLoadGuard(journal, { null }, STAMP))

            assertTrue(moderator.classify(picture()).allowed)
            val attemptsAfterFirst = journal.writes.count { it.pendingSince != 0L }
            advanceTimeBy(3 * ModelLease.DEFAULT_IDLE_MS)
            runCurrent()
            assertTrue(moderator.classify(picture()).allowed)

            assertEquals("the first picture tries the load once", 1, attemptsAfterFirst)
            assertEquals("the second never tries again", 1, journal.writes.count { it.pendingSince != 0L })
        }

    /**
     * The poison-pill (ADR 037): a model latched off after native crashes is never touched again, and pictures pass
     * as they do with no model at all. Asserted through the journal, so the real guard decides.
     */
    @Test
    fun aLatchedModelIsNeverLoadedAndEveryPicturePasses() =
        runTest {
            val journal = LatchedJournal()
            val moderator = moderatorWithMissingModel(guard = ModelLoadGuard(journal, { null }, STAMP))

            val verdict = moderator.classify(picture())

            assertTrue(verdict.allowed)
            assertFalse(moderator.isResident)
            // Nothing was written: a latched read leaves the record exactly as it found it, with no in-flight marker.
            assertTrue("a latched model must not be attempted: ${journal.writes}", journal.writes.isEmpty())
        }

    private class CountingJournal : ModelLoadJournal {
        val writes = mutableListOf<ModelLoadState>()
        private val state = MutableStateFlow(ModelLoadState(STAMP, 0L, 0))

        override fun observeModelLoad(model: String): Flow<ModelLoadState> = state

        override suspend fun modelLoadState(model: String) = state.value

        override suspend fun setModelLoadState(
            model: String,
            state: ModelLoadState,
        ) {
            writes += state
            this.state.value = state
        }
    }

    private class LatchedJournal : ModelLoadJournal {
        val writes = mutableListOf<ModelLoadState>()
        private val latched = MutableStateFlow(ModelLoadState(STAMP, 0L, ModelLoadPolicy.MAX_FAILS))

        override fun observeModelLoad(model: String): Flow<ModelLoadState> = latched

        override suspend fun modelLoadState(model: String) = latched.value

        override suspend fun setModelLoadState(
            model: String,
            state: ModelLoadState,
        ) {
            writes += state
            latched.value = state
        }
    }

    private companion object {
        const val STAMP = "16|test"
    }
}
