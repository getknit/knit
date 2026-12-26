package app.getknit.knit.screenshot

import androidx.compose.runtime.Composable
import app.getknit.knit.ui.ptt.PttSettingsScreenArmedPreview
import app.getknit.knit.ui.ptt.PttSettingsScreenArmingPreview
import app.getknit.knit.ui.ptt.PttSettingsScreenDisarmedPreview
import app.getknit.knit.ui.ptt.PttSettingsScreenFaultPreview
import app.getknit.knit.ui.ptt.PttSettingsScreenLocationOffPreview
import app.getknit.knit.ui.ptt.PttSettingsScreenLookingPreview
import app.getknit.knit.ui.ptt.PttSettingsScreenNoButtonPreview
import app.getknit.knit.ui.ptt.PttTargetScreenEmptyPreview
import com.android.tools.screenshot.PreviewTest

// Screenshot tests over the previews in `ui.ptt`.

@PreviewTest
@ScreenShots
@Composable
fun PttSettingsScreenArmed() = PttSettingsScreenArmedPreview()

@PreviewTest
@ScreenShots
@Composable
fun PttSettingsScreenArming() = PttSettingsScreenArmingPreview()

@PreviewTest
@ScreenShots
@Composable
fun PttSettingsScreenDisarmed() = PttSettingsScreenDisarmedPreview()

@PreviewTest
@ScreenShots
@Composable
fun PttSettingsScreenFault() = PttSettingsScreenFaultPreview()

@PreviewTest
@ScreenShots
@Composable
fun PttSettingsScreenNoButton() = PttSettingsScreenNoButtonPreview()

@PreviewTest
@ScreenShots
@Composable
fun PttSettingsScreenLocationOff() = PttSettingsScreenLocationOffPreview()

@PreviewTest
@ScreenShots
@Composable
fun PttSettingsScreenLooking() = PttSettingsScreenLookingPreview()

@PreviewTest
@ScreenShots
@Composable
fun PttTargetScreenEmpty() = PttTargetScreenEmptyPreview()
