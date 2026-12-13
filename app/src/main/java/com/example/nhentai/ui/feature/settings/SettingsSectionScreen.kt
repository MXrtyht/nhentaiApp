package com.example.nhentai.ui.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nhentai.BuildConfig
import com.example.nhentai.R
import com.example.nhentai.data.preferences.ReaderPreferences
import com.example.nhentai.data.preferences.ReaderSettings
import com.example.nhentai.ui.common.LanguageViewModel
import com.example.nhentai.ui.component.BannerMessage
import com.example.nhentai.ui.component.BannerTone
import com.example.nhentai.ui.component.LocalBannerQueue
import com.example.nhentai.ui.feature.settings.account.AccountEffect
import com.example.nhentai.ui.feature.settings.account.AccountMessage
import com.example.nhentai.ui.feature.settings.account.AccountViewModel
import com.example.nhentai.ui.feature.settings.account.accountMessageTexts
import com.example.nhentai.ui.feature.settings.components.SettingsDetailScaffold
import com.example.nhentai.ui.feature.settings.components.SettingsSection
import com.example.nhentai.ui.feature.settings.sections.AboutSettingsSection
import com.example.nhentai.ui.feature.settings.sections.AccountSettingsSection
import com.example.nhentai.ui.feature.settings.sections.PersonalizationSettingsSection
import com.example.nhentai.ui.feature.settings.sections.StorageSettingsSection
import com.example.nhentai.ui.navigation.ChromeVisibility
import com.example.nhentai.ui.navigation.SettingsSectionKey
import com.example.nhentai.ui.navigation.rememberChromeVisibility
import com.example.nhentai.ui.theme.ThemeViewModel
import kotlinx.coroutines.launch

/**
 * One section of Settings, pushed from the landing list.
 *
 * A single composable switched on [section] rather than four screens: they share the
 * whole frame -- title, scroll behaviour, the corner button, the snackbar that
 * reports what a clear just did -- and only the body differs. Four near-identical
 * files would be four places to fix the next bug in that frame.
 *
 * The effect plumbing lives here for the same reason. Account and storage both
 * report outcomes through snackbars, and a snackbar host has to be above whatever
 * emits it, so it belongs to the frame rather than to each section's body.
 */
@Composable
fun SettingsSectionRoute(
    section: SettingsSectionKey,
    onSignInClick: () -> Unit,
    onRegisterClick: () -> Unit,
    onSessionsClick: () -> Unit,
    onApiKeysClick: () -> Unit,
    modifier: Modifier = Modifier,
    chrome: ChromeVisibility = rememberChromeVisibility(),
    viewModel: AccountViewModel = hiltViewModel(),
    storageViewModel: StorageViewModel = hiltViewModel(),
    readerPreferences: ReaderPreferences = hiltViewModel<SettingsPreferencesHolder>().preferences,
    updateViewModel: UpdateViewModel = hiltViewModel(),
    themeViewModel: ThemeViewModel = hiltViewModel(),
    languageViewModel: LanguageViewModel = hiltViewModel(),
) {
    val accountState by viewModel.uiState.collectAsStateWithLifecycle()
    val storageState by storageViewModel.uiState.collectAsStateWithLifecycle()
    val updateState by updateViewModel.uiState.collectAsStateWithLifecycle()
    val readerSettings by readerPreferences.settings
        .collectAsStateWithLifecycle(initialValue = ReaderSettings())

    // These are *not* the instances MainActivity renders from, and it is worth
    // being precise about why the accent still changes app-wide.
    //
    // `hiltViewModel()` resolves against the nearest `ViewModelStoreOwner`, which
    // inside a `NavHost` destination is that destination's `NavBackStackEntry`.
    // So this composable gets its own `ThemeViewModel` and `LanguageViewModel`,
    // distinct from the ones `MainActivity` holds outside the `NavHost` -- where
    // the owner is the activity.
    //
    // An earlier comment here claimed the opposite, that both resolve against the
    // activity's store. That is false, and it hid the actual mechanism: the two
    // instances are kept in step by the *DataStore* they both read, not by being
    // the same object. `setAccent` writes `ThemePreferences`; every collector of
    // `preferences.settings` is notified, including the activity-scoped one that
    // draws the theme above the navigation graph. That is what redraws the app.
    //
    // Reading from a screen-scoped instance is still the right thing here -- the
    // values are identical because the source is -- but nothing should be built on
    // the assumption that writing to one reaches the other's fields. Only the
    // shared store guarantees that.
    val themeSettings by themeViewModel.settings.collectAsStateWithLifecycle()
    val language by languageViewModel.language.collectAsStateWithLifecycle()

    val scope = rememberCoroutineScope()

    // The app-wide queue, not one owned by this frame. Account and storage both
    // report through it, and so does everything else -- which is what lets a
    // sign-out confirmation look like a download notice.
    val banners = LocalBannerQueue.current

    val accountMessages = accountMessageTexts()
    LaunchedEffect(viewModel, accountMessages, banners) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is AccountEffect.Message -> banners.show(
                    BannerMessage(
                        text = accountMessages.getValue(effect.message),
                        // Signing in and creating an account succeeded; signing
                        // out is not a success, just something the user asked
                        // for, so it keeps the neutral tone.
                        tone = when (effect.message) {
                            AccountMessage.SignedIn,
                            AccountMessage.Created,
                            -> BannerTone.Success

                            AccountMessage.SignedOut,
                            AccountMessage.SignedOutEverywhere,
                            AccountMessage.DeviceSignedOut,
                            AccountMessage.KeyRevoked,
                            -> BannerTone.Info
                        },
                    ),
                )
            }
        }
    }

    val storageMessages = storageMessageTexts()
    LaunchedEffect(storageViewModel, storageMessages, banners) {
        storageViewModel.effects.collect { effect ->
            when (effect) {
                is StorageEffect.ShowMessage -> banners.show(
                    BannerMessage(
                        text = storageMessages.getValue(effect.message),
                        // Freeing space worked; failing to free it did not.
                        tone = when (effect.message) {
                            StorageMessage.DeleteDownloadsFailed -> BannerTone.Error
                            else -> BannerTone.Success
                        },
                    ),
                )
            }
        }
    }

    // The update row's own reports, which had no collector at all until now:
    // `UpdateMessage` was emitted into a channel nothing subscribed to, so
    // "already up to date" and a failed download were both silent.
    val updateMessages = updateMessageTexts()
    LaunchedEffect(updateViewModel, updateMessages, banners) {
        updateViewModel.effects.collect { message ->
            banners.show(
                BannerMessage(
                    text = updateMessages.getValue(message),
                    tone = when (message) {
                        // A refusal of permission is the user's own decision, not
                        // a fault; the two failures are the only errors here.
                        UpdateMessage.InstallPermissionDeclined,
                        UpdateMessage.AlreadyUpToDate,
                        -> BannerTone.Info

                        UpdateMessage.DownloadFailed,
                        UpdateMessage.InstallBlocked,
                        -> BannerTone.Error
                    },
                ),
            )
        }
    }

    // The check waits for the system "install unknown apps" page, so the return
    // from it is what resumes the check. Guarded inside the view model rather than
    // here: this effect fires on every resume, including a tab switch, and only
    // the state left by the permission page may start a request.
    LifecycleResumeEffect(updateViewModel) {
        updateViewModel.onReturnedFromPermissionSettings()
        onPauseOrDispose { }
    }

    // Sizes are re-measured on every return rather than held from first composition:
    // the user may have been downloading, reading, or clearing something in another
    // tab, and a storage screen showing yesterday's numbers is worse than no numbers.
    LifecycleResumeEffect(storageViewModel) {
        storageViewModel.measure()
        onPauseOrDispose { }
    }

    SettingsDetailScaffold(
        title = stringResource(section.labelResId),
        modifier = modifier,
        chrome = chrome,
    ) {
        when (section) {
            SettingsSectionKey.ACCOUNT -> AccountSettingsSection(
                state = accountState,
                onSignInClick = onSignInClick,
                onRegisterClick = onRegisterClick,
                onSessionsClick = onSessionsClick,
                onApiKeysClick = onApiKeysClick,
                // Signing out stays on this screen, so the confirmation has to be
                // shown here rather than by whoever navigated in.
                onSignOut = { viewModel.signOut() },
            )

            SettingsSectionKey.PERSONALIZATION -> PersonalizationSettingsSection(
                settings = readerSettings,
                theme = themeSettings,
                language = language,
                onAccentChange = themeViewModel::setAccent,
                onThemeModeChange = themeViewModel::setMode,
                onNeutralSurfacesChange = themeViewModel::setNeutralSurfaces,
                onVariableRefreshRateChange = themeViewModel::setVariableRefreshRateHz,
                onFixedRefreshRateChange = themeViewModel::setFixedRefreshRateHz,
                onLanguageChange = languageViewModel::setLanguage,
                onPrefetchPageCountChange = { count ->
                    scope.launch { readerPreferences.setPrefetchPageCount(count) }
                },
                onDimEnabledChange = { enabled ->
                    scope.launch { readerPreferences.setDimEnabled(enabled) }
                },
                onShowSearchFilterChange = { enabled ->
                    scope.launch { readerPreferences.setShowSearchFilter(enabled) }
                },
            )

            SettingsSectionKey.STORAGE -> StorageSettingsSection(
                state = storageState,
                onLimitChange = storageViewModel::setLimit,
                onPauseDownloadsOnLowBatteryChange = storageViewModel::setPauseDownloadsOnLowBattery,
                onClearImageCache = storageViewModel::clearImageCache,
                onClearReadingProgress = storageViewModel::clearReadingProgress,
                onClearDownloads = storageViewModel::clearDownloads,
            )

            // No title: the screen's own heading already says "About".
            SettingsSectionKey.ABOUT -> AboutSettingsSection(
                state = updateState,
                versionText = stringResource(
                    R.string.settings_version,
                    updateViewModel.currentVersion,
                ),
                onCheckForUpdate = updateViewModel::checkForUpdate,
                onDownloadAndInstall = updateViewModel::downloadAndInstall,
                onCancelDownload = updateViewModel::cancelDownload,
                onOpenInstallPermission = updateViewModel::openInstallPermissionSettings,
            )
        }
    }
}

/**
 * Turns each [StorageMessage] into the text for its snackbar.
 *
 * Built once per composition as a whole map rather than resolved per event: the
 * `stringResource` calls have to happen during composition, and an effect that
 * fired while the screen was rebuilt in another language would otherwise have a
 * mix of the two.
 */
@Composable
private fun storageMessageTexts(): Map<StorageMessage, String> = mapOf(
    StorageMessage.CacheCleared to stringResource(R.string.storage_msg_cache_cleared),
    StorageMessage.ProgressCleared to stringResource(R.string.storage_msg_progress_cleared),
    StorageMessage.DownloadsDeleted to stringResource(R.string.storage_msg_downloads_deleted),
    StorageMessage.DeleteDownloadsFailed to stringResource(R.string.storage_err_delete_downloads),
)

/**
 * Turns each [UpdateMessage] into the text for its banner.
 *
 * Same shape and same reason as [storageMessageTexts].
 */
@Composable
private fun updateMessageTexts(): Map<UpdateMessage, String> = mapOf(
    UpdateMessage.AlreadyUpToDate to stringResource(R.string.settings_update_uptodate),
    UpdateMessage.DownloadFailed to stringResource(R.string.settings_update_failed),
    UpdateMessage.InstallBlocked to stringResource(R.string.settings_update_need_permission),
    UpdateMessage.InstallPermissionDeclined to
        stringResource(R.string.settings_update_permission_declined),
)
