package app.getknit.knit.screenshot

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.getknit.knit.ui.chat.CallNoticePreview
import app.getknit.knit.ui.chat.ChatDaySeparatorsPreview
import app.getknit.knit.ui.chat.ChatFullscreenImageViewerPreview
import app.getknit.knit.ui.chat.ChatScreenComposerCrowdedPreview
import app.getknit.knit.ui.chat.ChatScreenComposerEditingPreview
import app.getknit.knit.ui.chat.ChatScreenDmPreview
import app.getknit.knit.ui.chat.ChatScreenGroupTypingPreview
import app.getknit.knit.ui.chat.ChatScreenReplyDraftPreview
import app.getknit.knit.ui.chat.ChatScreenRoomEmptyPreview
import app.getknit.knit.ui.chat.ChatSkeletonPreview
import app.getknit.knit.ui.chat.DirectSendChooserPreview
import app.getknit.knit.ui.chat.EmojiPickerSheetEmptySearchPreview
import app.getknit.knit.ui.chat.EmojiPickerSheetLoadingPreview
import app.getknit.knit.ui.chat.EmojiPickerSheetPreview
import app.getknit.knit.ui.chat.EmptyStatePreview
import app.getknit.knit.ui.chat.FileAttachmentArrivingPreview
import app.getknit.knit.ui.chat.GroupCallCardEndedPreview
import app.getknit.knit.ui.chat.GroupCallCardInItPreview
import app.getknit.knit.ui.chat.GroupCallCardLeftPreview
import app.getknit.knit.ui.chat.GroupCallCardLivePreview
import app.getknit.knit.ui.chat.GroupCallCardMissedPreview
import app.getknit.knit.ui.chat.LinkPreviewCardHiddenPreview
import app.getknit.knit.ui.chat.LinkPreviewCardPreview
import app.getknit.knit.ui.chat.LinkPreviewLoadingRowPreview
import app.getknit.knit.ui.chat.LocationCardPreview
import app.getknit.knit.ui.chat.LoraNoticePreview
import app.getknit.knit.ui.chat.MessageBubbleAlbumArrivingPreview
import app.getknit.knit.ui.chat.MessageBubbleAlbumFourStatesPreview
import app.getknit.knit.ui.chat.MessageBubbleAlbumMorePreview
import app.getknit.knit.ui.chat.MessageBubbleAlbumThreeCaptionPreview
import app.getknit.knit.ui.chat.MessageBubbleAlbumTwoPreview
import app.getknit.knit.ui.chat.MessageBubbleEmojiPreview
import app.getknit.knit.ui.chat.MessageBubbleFormattingPreview
import app.getknit.knit.ui.chat.MessageBubbleLinkCardPreview
import app.getknit.knit.ui.chat.MessageBubbleLinkPreview
import app.getknit.knit.ui.chat.MessageBubbleMeshcoreQuotePreview
import app.getknit.knit.ui.chat.MessageBubbleMineEditedPreview
import app.getknit.knit.ui.chat.MessageBubbleMineLoraReachedPreview
import app.getknit.knit.ui.chat.MessageBubbleMinePreview
import app.getknit.knit.ui.chat.MessageBubbleMineReadPreview
import app.getknit.knit.ui.chat.MessageBubbleMineViaInternetPreview
import app.getknit.knit.ui.chat.MessageBubbleNotRelayedLockedPreview
import app.getknit.knit.ui.chat.MessageBubblePhotoArrivingPreview
import app.getknit.knit.ui.chat.MessageBubblePhotoArrivingThumbPreview
import app.getknit.knit.ui.chat.MessageBubblePhotoCaptionPreview
import app.getknit.knit.ui.chat.MessageBubblePhotoGroupPreview
import app.getknit.knit.ui.chat.MessageBubblePhotoLongCaptionPreview
import app.getknit.knit.ui.chat.MessageBubblePhotoLongLinkPreview
import app.getknit.knit.ui.chat.MessageBubblePhotoPreview
import app.getknit.knit.ui.chat.MessageBubblePhotoScreenshotPreview
import app.getknit.knit.ui.chat.MessageBubbleStickerArrivingThumbPreview
import app.getknit.knit.ui.chat.MessageBubbleStickerPreview
import app.getknit.knit.ui.chat.MessageBubbleTheirsPreview
import app.getknit.knit.ui.chat.MessageBubbleTheirsViaInternetPreview
import app.getknit.knit.ui.chat.MessageBubbleTranslatedPreview
import app.getknit.knit.ui.chat.MessageBubbleTranslationHiddenPreview
import app.getknit.knit.ui.chat.MessageBubbleVideoPreview
import app.getknit.knit.ui.chat.MessageBubbleVoiceTapToDownloadPreview
import app.getknit.knit.ui.chat.MessageBubbleWithMentionPreview
import app.getknit.knit.ui.chat.MessageDetailsScreenDirectLinkPreview
import app.getknit.knit.ui.chat.MessageDetailsScreenDmReadPreview
import app.getknit.knit.ui.chat.MessageDetailsScreenEmptyPreview
import app.getknit.knit.ui.chat.MessageDetailsScreenLoraReachedPreview
import app.getknit.knit.ui.chat.MessageDetailsScreenPreview
import app.getknit.knit.ui.chat.MessageDetailsScreenReadByPreview
import app.getknit.knit.ui.chat.MessageInputAlbumEditablePreview
import app.getknit.knit.ui.chat.MessageInputAlbumPreview
import app.getknit.knit.ui.chat.MessageInputPreview
import app.getknit.knit.ui.chat.MessageInputStagedLockedPreview
import app.getknit.knit.ui.chat.MessageInputStagedPhotoPreview
import app.getknit.knit.ui.chat.ReactionRowPreview
import app.getknit.knit.ui.chat.StagedLinkTilePreview
import app.getknit.knit.ui.chat.StagedLocationTileFailedPreview
import app.getknit.knit.ui.chat.StagedLocationTileReadyPreview
import app.getknit.knit.ui.chat.StickerTrayEmptyPreview
import app.getknit.knit.ui.chat.StickerTrayPackPreview
import app.getknit.knit.ui.chat.StickerTraySavedPreview
import app.getknit.knit.ui.chat.SystemNoticePreview
import app.getknit.knit.ui.chat.TapToDownloadBluetoothOnlyPreview
import app.getknit.knit.ui.chat.TapToDownloadFilePreview
import app.getknit.knit.ui.chat.TapToDownloadPhotoPreview
import app.getknit.knit.ui.chat.TransferCardModelsOfferPreview
import app.getknit.knit.ui.chat.TranslationModelsPreview
import app.getknit.knit.ui.chat.VideoBubbleHeldPreview
import app.getknit.knit.ui.chat.VideoBubbleTapToDownloadPreview
import app.getknit.knit.ui.chat.VideoEncodingTilePreview
import com.android.tools.screenshot.PreviewTest

// Screenshot tests over the previews in `ui.chat`.

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleAlbumTwo() = MessageBubbleAlbumTwoPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleAlbumThreeCaption() = MessageBubbleAlbumThreeCaptionPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleAlbumFourStates() = MessageBubbleAlbumFourStatesPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleAlbumMore() = MessageBubbleAlbumMorePreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleAlbumArriving() = MessageBubbleAlbumArrivingPreview()

@PreviewTest
@ComponentShots
@Composable
fun CallNotice() = CallNoticePreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleTheirs() = MessageBubbleTheirsPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleTranslated() = MessageBubbleTranslatedPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleTranslationHidden() = MessageBubbleTranslationHiddenPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleMine() = MessageBubbleMinePreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleMineEdited() = MessageBubbleMineEditedPreview()

/** An edited message's footer at 1.5x: Edited, the time and the unconfirmed tick on one line. */
@PreviewTest
@Preview(name = "Light-1_5x", showBackground = true, fontScale = 1.5f, locale = ENGLISH)
@Preview(name = "Dark-1_5x", showBackground = true, fontScale = 1.5f, locale = ENGLISH, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
fun MessageBubbleMineEditedLargeText() = MessageBubbleMineEditedPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleNotRelayedLocked() = MessageBubbleNotRelayedLockedPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleTheirsViaInternet() = MessageBubbleTheirsViaInternetPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleMineViaInternet() = MessageBubbleMineViaInternetPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleMineRead() = MessageBubbleMineReadPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleMineLoraReached() = MessageBubbleMineLoraReachedPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleWithMention() = MessageBubbleWithMentionPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleMeshcoreQuote() = MessageBubbleMeshcoreQuotePreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubblePhoto() = MessageBubblePhotoPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubblePhotoCaption() = MessageBubblePhotoCaptionPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubblePhotoLongLink() = MessageBubblePhotoLongLinkPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubblePhotoLongCaption() = MessageBubblePhotoLongCaptionPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubblePhotoScreenshot() = MessageBubblePhotoScreenshotPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubblePhotoGroup() = MessageBubblePhotoGroupPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleVideo() = MessageBubbleVideoPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleLinkCard() = MessageBubbleLinkCardPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubblePhotoArriving() = MessageBubblePhotoArrivingPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubblePhotoArrivingThumb() = MessageBubblePhotoArrivingThumbPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleStickerArrivingThumb() = MessageBubbleStickerArrivingThumbPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleVoiceTapToDownload() = MessageBubbleVoiceTapToDownloadPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleEmoji() = MessageBubbleEmojiPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleSticker() = MessageBubbleStickerPreview()

@PreviewTest
@ComponentShots
@Composable
fun ReactionRow() = ReactionRowPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageInput() = MessageInputPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageInputStagedLocked() = MessageInputStagedLockedPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageInputStagedPhoto() = MessageInputStagedPhotoPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageInputAlbum() = MessageInputAlbumPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageInputAlbumEditable() = MessageInputAlbumEditablePreview()

@PreviewTest
@ComponentShots
@Composable
fun EmptyState() = EmptyStatePreview()

@PreviewTest
@Preview(name = "Light", showBackground = true, heightDp = 420, locale = ENGLISH)
@Preview(name = "Dark", showBackground = true, heightDp = 420, locale = ENGLISH, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "LongText", showBackground = true, heightDp = 420, locale = LONG_TEXT)
@Preview(name = "Rtl", showBackground = true, heightDp = 420, locale = RIGHT_TO_LEFT)
@Composable
fun ChatSkeleton() = ChatSkeletonPreview()

@PreviewTest
@ComponentShots
@Composable
fun LoraNotice() = LoraNoticePreview()

@PreviewTest
@ComponentShots
@Composable
fun SystemNotice() = SystemNoticePreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleLink() = MessageBubbleLinkPreview()

@PreviewTest
@ComponentShots
@Composable
fun MessageBubbleFormatting() = MessageBubbleFormattingPreview()

@PreviewTest
@ScreenShots
@Composable
fun ChatFullscreenImageViewer() = ChatFullscreenImageViewerPreview()

@PreviewTest
@ComponentShots
@Composable
fun ChatDaySeparators() = ChatDaySeparatorsPreview()

@PreviewTest
@ScreenShots
@Composable
fun ChatScreenDm() = ChatScreenDmPreview()

@PreviewTest
@ScreenShots
@Composable
fun ChatScreenGroupTyping() = ChatScreenGroupTypingPreview()

@PreviewTest
@ScreenShots
@Composable
fun ChatScreenRoomEmpty() = ChatScreenRoomEmptyPreview()

@PreviewTest
@Preview(name = "Light", showBackground = true, device = "spec:width=411dp,height=891dp", locale = ENGLISH)
@Preview(name = "LongText", showBackground = true, device = "spec:width=411dp,height=891dp", locale = LONG_TEXT)
@Preview(name = "Rtl", showBackground = true, device = "spec:width=411dp,height=891dp", locale = RIGHT_TO_LEFT)
@Preview(name = "Small", showBackground = true, device = "spec:width=360dp,height=640dp", locale = ENGLISH)
@Preview(name = "SmallLongText", showBackground = true, device = "spec:width=360dp,height=640dp", locale = LONG_TEXT)
@Composable
fun ChatScreenComposerCrowded() = ChatScreenComposerCrowdedPreview()

@PreviewTest
@Preview(name = "Light", showBackground = true, device = "spec:width=411dp,height=891dp", locale = ENGLISH)
@Preview(name = "LongText", showBackground = true, device = "spec:width=411dp,height=891dp", locale = LONG_TEXT)
@Preview(name = "Rtl", showBackground = true, device = "spec:width=411dp,height=891dp", locale = RIGHT_TO_LEFT)
@Preview(name = "Small", showBackground = true, device = "spec:width=360dp,height=640dp", locale = ENGLISH)
@Preview(name = "SmallLongText", showBackground = true, device = "spec:width=360dp,height=640dp", locale = LONG_TEXT)
@Composable
fun ChatScreenComposerEditing() = ChatScreenComposerEditingPreview()

@PreviewTest
@ScreenShots
@Composable
fun ChatScreenReplyDraft() = ChatScreenReplyDraftPreview()

@PreviewTest
@ComponentShots
@Composable
fun DirectSendChooser() = DirectSendChooserPreview()

@PreviewTest
@ComponentShots
@Composable
fun TranslationModels() = TranslationModelsPreview()

@PreviewTest
@ComponentShots
@Composable
fun EmojiPickerSheet() = EmojiPickerSheetPreview()

@PreviewTest
@ComponentShots
@Composable
fun EmojiPickerSheetLoading() = EmojiPickerSheetLoadingPreview()

@PreviewTest
@ComponentShots
@Composable
fun EmojiPickerSheetEmptySearch() = EmojiPickerSheetEmptySearchPreview()

@PreviewTest
@ComponentShots
@Composable
fun FileAttachmentArriving() = FileAttachmentArrivingPreview()

@PreviewTest
@ComponentShots
@Composable
fun GroupCallCardLive() = GroupCallCardLivePreview()

@PreviewTest
@ComponentShots
@Composable
fun GroupCallCardInIt() = GroupCallCardInItPreview()

@PreviewTest
@ComponentShots
@Composable
fun GroupCallCardLeft() = GroupCallCardLeftPreview()

@PreviewTest
@ComponentShots
@Composable
fun GroupCallCardEnded() = GroupCallCardEndedPreview()

@PreviewTest
@ComponentShots
@Composable
fun GroupCallCardMissed() = GroupCallCardMissedPreview()

@PreviewTest
@ComponentShots
@Composable
fun LinkPreviewCard() = LinkPreviewCardPreview()

@PreviewTest
@ComponentShots
@Composable
fun LinkPreviewCardHidden() = LinkPreviewCardHiddenPreview()

@PreviewTest
@ComponentShots
@Composable
fun StagedLinkTile() = StagedLinkTilePreview()

@PreviewTest
@ComponentShots
@Composable
fun LinkPreviewLoadingRow() = LinkPreviewLoadingRowPreview()

@PreviewTest
@ComponentShots
@Composable
fun LocationCard() = LocationCardPreview()

@PreviewTest
@ComponentShots
@Composable
fun StagedLocationTileReady() = StagedLocationTileReadyPreview()

@PreviewTest
@ComponentShots
@Composable
fun StagedLocationTileFailed() = StagedLocationTileFailedPreview()

@PreviewTest
@ScreenShots
@Composable
fun MessageDetailsScreen() = MessageDetailsScreenPreview()

@PreviewTest
@ScreenShots
@Composable
fun MessageDetailsScreenReadBy() = MessageDetailsScreenReadByPreview()

@PreviewTest
@ScreenShots
@Composable
fun MessageDetailsScreenDmRead() = MessageDetailsScreenDmReadPreview()

@PreviewTest
@ScreenShots
@Composable
fun MessageDetailsScreenLoraReached() = MessageDetailsScreenLoraReachedPreview()

@PreviewTest
@ScreenShots
@Composable
fun MessageDetailsScreenEmpty() = MessageDetailsScreenEmptyPreview()

@PreviewTest
@ScreenShots
@Composable
fun MessageDetailsScreenDirectLink() = MessageDetailsScreenDirectLinkPreview()

@PreviewTest
@ComponentShots
@Composable
fun StickerTrayEmpty() = StickerTrayEmptyPreview()

@PreviewTest
@ComponentShots
@Composable
fun StickerTraySaved() = StickerTraySavedPreview()

@PreviewTest
@ComponentShots
@Composable
fun StickerTrayPack() = StickerTrayPackPreview()

@PreviewTest
@ComponentShots
@Composable
fun TapToDownloadFile() = TapToDownloadFilePreview()

@PreviewTest
@ComponentShots
@Composable
fun TapToDownloadPhoto() = TapToDownloadPhotoPreview()

@PreviewTest
@ComponentShots
@Composable
fun TapToDownloadBluetoothOnly() = TapToDownloadBluetoothOnlyPreview()

@PreviewTest
@ComponentShots
@Composable
fun TransferCardModelsOffer() = TransferCardModelsOfferPreview()

@PreviewTest
@ComponentShots
@Composable
fun VideoEncodingTile() = VideoEncodingTilePreview()

@PreviewTest
@ComponentShots
@Composable
fun VideoBubbleHeld() = VideoBubbleHeldPreview()

@PreviewTest
@ComponentShots
@Composable
fun VideoBubbleTapToDownload() = VideoBubbleTapToDownloadPreview()
