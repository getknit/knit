package app.getknit.knit.screenshot

import androidx.compose.runtime.Composable
import app.getknit.knit.ui.settings.AppearanceScreenChosenPreview
import app.getknit.knit.ui.settings.AppearanceScreenPreview
import app.getknit.knit.ui.settings.BackgroundRunningScreenPreview
import app.getknit.knit.ui.settings.BatteryOptimizationRowPreview
import app.getknit.knit.ui.settings.ChatSettingsScreenPreview
import app.getknit.knit.ui.settings.ChatSettingsTranslationPreview
import app.getknit.knit.ui.settings.SettingsScreenClonePreview
import app.getknit.knit.ui.settings.SettingsScreenDirectLinksPreview
import app.getknit.knit.ui.settings.SettingsScreenNewUserPreview
import app.getknit.knit.ui.settings.SettingsScreenPreview
import app.getknit.knit.ui.settings.SupervisionRowPreview
import app.getknit.knit.ui.settings.ThemeModeRowPreview
import app.getknit.knit.ui.settings.ToggleRowPreview
import com.android.tools.screenshot.PreviewTest

// Screenshot tests over the previews in `ui.settings`.

@PreviewTest
@ComponentShots
@Composable
fun ThemeModeRow() = ThemeModeRowPreview()

@PreviewTest
@ScreenShots
@Composable
fun AppearanceScreen() = AppearanceScreenPreview()

@PreviewTest
@ScreenShots
@Composable
fun AppearanceScreenChosen() = AppearanceScreenChosenPreview()

@PreviewTest
@ComponentShots
@Composable
fun BatteryOptimizationRow() = BatteryOptimizationRowPreview()

@PreviewTest
@ComponentShots
@Composable
fun SupervisionRow() = SupervisionRowPreview()

@PreviewTest
@ScreenShots
@Composable
fun BackgroundRunningScreen() = BackgroundRunningScreenPreview()

@PreviewTest
@ScreenShots
@Composable
fun ChatSettingsScreen() = ChatSettingsScreenPreview()

@PreviewTest
@ScreenShots
@Composable
fun ChatSettingsTranslation() = ChatSettingsTranslationPreview()

@PreviewTest
@ComponentShots
@Composable
fun ToggleRow() = ToggleRowPreview()

@PreviewTest
@ScreenShots
@Composable
fun SettingsScreen() = SettingsScreenPreview()

@PreviewTest
@ScreenShots
@Composable
fun SettingsScreenDirectLinks() = SettingsScreenDirectLinksPreview()

@PreviewTest
@ScreenShots
@Composable
fun SettingsScreenClone() = SettingsScreenClonePreview()

@PreviewTest
@ScreenShots
@Composable
fun SettingsScreenNewUser() = SettingsScreenNewUserPreview()
