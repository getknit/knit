package app.getknit.knit.ui.stickers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.getknit.knit.R
import app.getknit.knit.data.sticker.HeldStickerPack
import app.getknit.knit.data.sticker.PackStickerItem
import app.getknit.knit.ui.components.BarTitle
import app.getknit.knit.ui.image.PackStickerImage
import app.getknit.knit.ui.preview.KnitPreview
import coil3.compose.AsyncImage
import org.koin.androidx.compose.koinViewModel

@Composable
fun StickerPacksScreen(
    onBack: () -> Unit,
    viewModel: StickerPacksViewModel = koinViewModel(),
) {
    val held by viewModel.held.collectAsStateWithLifecycle()
    StickerPacksScreenContent(packs = held, onBack = onBack, onRemove = viewModel::remove)
}

/**
 * The packs held, each with its first sticker, its title, who made it, the app that added it and its count, and a
 * Remove that asks first. Empty, it says what a pack is and names no app that offers one.
 */
@Composable
internal fun StickerPacksScreenContent(
    packs: List<HeldStickerPack>?,
    onBack: () -> Unit,
    onRemove: (packKey: String) -> Unit,
) {
    var confirming by rememberSaveable { mutableStateOf<String?>(null) }
    Scaffold(
        modifier = Modifier.testTag("screen_sticker_packs"),
        topBar = {
            TopAppBar(
                title = { BarTitle(stringResource(R.string.settings_sticker_packs_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        // Nothing until the first read lands: an empty state that flashed before the list would be a lie.
        if (packs == null) return@Scaffold
        when {
            packs.isEmpty() -> {
                Text(
                    text = stringResource(R.string.sticker_packs_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier =
                        Modifier
                            .padding(padding)
                            .fillMaxWidth()
                            .padding(horizontal = 32.dp, vertical = 48.dp)
                            .testTag("sticker_packs_empty"),
                )
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(packs, key = { it.packKey }) { pack ->
                        PackRow(pack = pack, onRemove = { confirming = pack.packKey })
                    }
                }
            }
        }
    }
    val pending = confirming?.let { key -> packs?.firstOrNull { it.packKey == key } }
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text(stringResource(R.string.sticker_packs_remove_title, pending.title)) },
            text = { Text(stringResource(R.string.sticker_packs_remove_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirming = null
                        onRemove(pending.packKey)
                    },
                    modifier = Modifier.testTag("sticker_packs_remove_confirm"),
                ) { Text(stringResource(R.string.sticker_packs_remove)) }
            },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun PackRow(
    pack: HeldStickerPack,
    onRemove: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().testTag("sticker_pack_row")) {
        pack.stickers.firstOrNull()?.let { first ->
            AsyncImage(
                model = PackStickerImage(first.packKey, first.stickerId, first.mime),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)),
            )
            Spacer(Modifier.width(16.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(pack.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(R.string.sticker_import_by, pack.publisher),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(
                    R.string.sticker_packs_summary,
                    pack.callerLabel,
                    pluralStringResource(R.plurals.sticker_import_count, pack.stickers.size, pack.stickers.size),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Every row's button says Remove: TalkBack names the pack it removes.
        val removeLabel = stringResource(R.string.sticker_packs_remove_named, pack.title)
        TextButton(
            onClick = onRemove,
            modifier = Modifier.testTag("sticker_pack_remove").semantics { contentDescription = removeLabel },
        ) {
            Text(stringResource(R.string.sticker_packs_remove))
        }
    }
}

private val PREVIEW_PACKS =
    listOf("Garden friends" to 24, "Very long sticker pack title that wraps onto a second line" to 3).mapIndexed { p, (title, n) ->
        HeldStickerPack(
            packKey = "com.example/p$p",
            callerPackage = "com.example",
            callerLabel = "Example Stickers",
            packId = "p$p",
            version = 1,
            title = title,
            publisher = "Example Studio",
            stickers = List(n) { PackStickerItem("com.example/p$p", "s$it", "Sticker $it", "image/webp", animated = false) },
        )
    }

@Preview(showBackground = true)
@Composable
fun StickerPacksScreenPreview() = KnitPreview { StickerPacksScreenContent(packs = PREVIEW_PACKS, onBack = {}, onRemove = {}) }

@Preview(showBackground = true)
@Composable
fun StickerPacksEmptyPreview() = KnitPreview { StickerPacksScreenContent(packs = emptyList(), onBack = {}, onRemove = {}) }
