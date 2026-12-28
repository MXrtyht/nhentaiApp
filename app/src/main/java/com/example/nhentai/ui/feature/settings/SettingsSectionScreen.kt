package com.example.nhentai.ui.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nhentai.R
import com.example.nhentai.data.preferences.ReaderSettings
import com.example.nhentai.ui.common.LanguageViewModel
import com.example.nhentai.ui.component.BannerMessage
import com.example.nhentai.ui.component.BannerTone
import com.example.nhentai.ui.component.LocalBannerQueue
import com.example.nhentai.ui.feature.settings.account.AccountViewModel
import com.example.nhentai.ui.feature.settings.components.SettingsDetailScaffold
import com.example.nhentai.ui.feature.settings.sections.AboutSettingsSection
import com.example.nhentai.ui.feature.settings.sections.AccountSettingsSection
import com.example.nhentai.ui.feature.settings.sections.PersonalizationSettingsSection
import com.example.nhentai.ui.feature.settings.sections.StorageSettingsSection
import com.example.nhentai.ui.navigation.ChromeVisibility
import com.example.nhentai.ui.navigation.SettingsSectionKey
import com.example.nhentai.ui.navigation.rememberChromeVisibility
import com.example.nhentai.ui.theme.ThemeViewModel

/**
 * One section of Settings, pushed from the landing list.
 *
 * A single route entry switched on [section] rather than four separate screens:
 * all four sections share the same [SettingsDetailScaffold] frame -- title, scroll
 * behaviour, and shared [chrome] reset -- while each section's own ViewModel(s),
 * lifecycle effects, and [LocalBannerQueue] collectors are scoped inside its
 * corresponding branch so opening one section does not instantiate or run side
 * effects (such as storage disk measurement) for the others.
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
) {
    SettingsDetailScaffold(
        title = stringResource(section.labelResId),
        modifier = modifier,
        chrome = chrome,
    ) {
        when (section) {
            SettingsSectionKey.ACCOUNT -> AccountSectionRoute(
                onSignInClick = onSignInClick,
                onRegisterClick = onRegisterClick,
                onSessionsClick = onSessionsClick,
                onApiKeysClick = onApiKeysClick,
            )

            SettingsSectionKey.PERSONALIZATION -> PersonalizationSectionRoute()

            SettingsSectionKey.STORAGE -> StorageSectionRoute()

            // No title: the screen's own heading already says "About".
            SettingsSectionKey.ABOUT -> AboutSectionRoute()
        }
    }
}

@Composable
private fun AccountSectionRoute(
    onSignInClick: () -> Unit,
    onRegisterClick: () -> Unit,
    onSessionsClick: () -> Unit,
    onApiKeysClick: () -> Unit,
    viewModel: AccountViewModel = hiltViewModel(),
) {
    val accountState by viewModel.uiState.collectAsStateWithLifecycle()

    CollectAccountEffects(viewModel)

    AccountSettingsSection(
        state = accountState,
        onSignInClick = onSignInClick,
        onRegisterClick = onRegisterClick,
        onSessionsClick = onSessionsClick,
        onApiKeysClick = onApiKeysClick,
        // Signing out stays on this screen, so the confirmation is collected
        // here rather than by whoever navigated in.
        onSignOut = { viewModel.signOut() },
    )
}

@Composable
private fun PersonalizationSectionRoute(
    preferencesHolder: SettingsPreferencesHolder = hiltViewModel(),
    themeViewModel: ThemeViewModel = hiltViewModel(),
    languageViewModel: LanguageViewModel = hiltViewModel(),
) {
    val readerSettings by preferencesHolder.preferences.settings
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

    PersonalizationSettingsSection(
        settings = readerSettings,
        theme = themeSettings,
        language = language,
        onAccentChange = themeViewModel::setAccent,
        onThemeModeChange = themeViewModel::setMode,
        onNeutralSurfacesChange = themeViewModel::setNeutralSurfaces,
        onVariableRefreshRateChange = themeViewModel::setVariableRefreshRateHz,
        onFixedRefreshRateChange = themeViewModel::setFixedRefreshRateHz,
        onLanguageChange = languageViewModel::setLanguage,
        onPrefetchPageCountChange = preferencesHolder::setPrefetchPageCount,
        onOverviewColumnsChange = preferencesHolder::setOverviewColumns,
        onDimEnabledChange = preferencesHolder::setDimEnabled,
        onShowSearchFilterChange = preferencesHolder::setShowSearchFilter,
    )
}

@Composable
private fun StorageSectionRoute(
    storageViewModel: StorageViewModel = hiltViewModel(),
) {
    val storageState by storageViewModel.uiState.collectAsStateWithLifecycle()
    val banners = LocalBannerQueue.current
    val storageMessages = storageMessageTexts()

    LaunchedEffect(storageViewModel, storageMessages, banners) {
        storageViewModel.effects.collect { effect ->
            when (effect) {
                is StorageEffect.ShowMessage -> banners.show(
                    BannerMessage(
                        text = storageMessages.getValue(effect.message),
                        // Freeing space worked; failing to free it did not.
                        tone = when (effect.message) {
                            StorageMessage.CacheCleared,
                            StorageMessage.ProgressCleared,
                            StorageMessage.DownloadsDeleted,
                            -> BannerTone.Success

                            StorageMessage.UpdateStorageFailed, StorageMessage.DeleteDownloadsFailed -> BannerTone.Error
                        },
                    ),
                )
            }
        }
    }

    // Sizes are re-measured on every return rather than held from first composition:
    // the user may have been downloading, reading, or clearing something in another
    // tab, and a storage screen showing yesterday's numbers is worse than no numbers.
    LifecycleResumeEffect(storageViewModel) {
        storageViewModel.measure()
        onPauseOrDispose { }
    }

    StorageSettingsSection(
        state = storageState,
        onLimitChange = storageViewModel::setLimit,
        onThumbnailChange = storageViewModel::setThumbnailPolicy,
        onClearThumbnails = storageViewModel::clearThumbnails,
        onPauseDownloadsOnLowBatteryChange = storageViewModel::setPauseDownloadsOnLowBattery,
        onClearImageCache = storageViewModel::clearImageCache,
        onClearReadingProgress = storageViewModel::clearReadingProgress,
        onClearDownloads = storageViewModel::clearDownloads,
    )
}

@Composable
private fun AboutSectionRoute(
    updateViewModel: UpdateViewModel = hiltViewModel(),
) {
    val updateState by updateViewModel.uiState.collectAsStateWithLifecycle()
    val banners = LocalBannerQueue.current

    // The update row's own reports: check failures, download failures, permission
    // prompts, and up-to-date notices all surface here with specific cause text.
    val resources = LocalResources.current
    val updateBannerFormatter = remember(resources) { UpdateBannerFormatter(resources) }
    LaunchedEffect(updateViewModel, updateBannerFormatter, banners) {
        updateViewModel.effects.collect { message ->
            banners.show(
                BannerMessage(
                    text = updateBannerFormatter.format(message),
                    tone = when (message) {
                        // A refusal of permission is the user's own decision, not
                        // a fault; check/download/install failures are errors.
                        UpdateMessage.InstallPermissionDeclined,
                        UpdateMessage.AlreadyUpToDate,
                        -> BannerTone.Info

                        is UpdateMessage.CheckFailed,
                        is UpdateMessage.DownloadFailed,
                        UpdateMessage.InstallBlocked,
                        UpdateMessage.InstallerLaunchFailed,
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

    AboutSettingsSection(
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

/**
 * Turns each [StorageMessage] into the text for its banner.
 *
 * Built once per composition as a whole map rather than resolved per event: the
 * `stringResource` calls have to happen during composition, and an effect that
 * fired while the screen was rebuilt in another language would otherwise have a
 * mix of the two.
 */
@Composable
private fun storageMessageTexts(): Map<StorageMessage, String> = mapOf(
    StorageMessage.UpdateStorageFailed to stringResource(R.string.storage_update_failed),
    StorageMessage.CacheCleared to stringResource(R.string.storage_msg_cache_cleared),
    StorageMessage.ProgressCleared to stringResource(R.string.storage_msg_progress_cleared),
    StorageMessage.DownloadsDeleted to stringResource(R.string.storage_msg_downloads_deleted),
    StorageMessage.DeleteDownloadsFailed to stringResource(R.string.storage_err_delete_downloads),
)
