package com.example.nhentai.ui.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nhentai.data.preferences.ReaderPreferences
import com.example.nhentai.ui.component.BannerMessage
import com.example.nhentai.ui.component.BannerTone
import com.example.nhentai.ui.component.LocalBannerQueue
import com.example.nhentai.ui.feature.settings.account.AccountEffect
import com.example.nhentai.ui.feature.settings.account.AccountMessage
import com.example.nhentai.ui.feature.settings.account.AccountViewModel
import com.example.nhentai.ui.feature.settings.account.accountMessageTexts
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Provides [ReaderPreferences] to the settings screens and executes preference
 * updates without tying writes to a composable's coroutine scope.
 *
 * A tiny holder rather than injecting the store directly, because `hiltViewModel`
 * can only construct view models -- and preferences already live long enough on
 * their own, so wrapping them in a second view model with real state would be
 * pointless.
 */
@HiltViewModel
class SettingsPreferencesHolder @Inject constructor(
    val preferences: ReaderPreferences,
) : ViewModel() {

    fun setPrefetchPageCount(count: Int) {
        viewModelScope.launch {
            withContext(NonCancellable) {
                preferences.setPrefetchPageCount(count)
            }
        }
    }

    fun setOverviewColumns(columns: List<Int>) {
        viewModelScope.launch {
            withContext(NonCancellable) { preferences.setOverviewColumns(columns) }
        }
    }

    fun setDimEnabled(enabled: Boolean) {
        viewModelScope.launch {
            withContext(NonCancellable) {
                preferences.setDimEnabled(enabled)
            }
        }
    }

    fun setShowSearchFilter(enabled: Boolean) {
        viewModelScope.launch {
            withContext(NonCancellable) {
                preferences.setShowSearchFilter(enabled)
            }
        }
    }
}

/**
 * Fetches the captcha site key once and keeps it for the duration of the
 * composable.
 *
 * Shared by the sign-in and registration screens because both need it and the
 * request is identical; only one of them is ever on screen at a time.
 */
@Composable
internal fun rememberCaptchaSiteKey(
    viewModel: AccountViewModel,
): Pair<String?, String?> {
    var siteKey by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        viewModel.captchaSiteKey().fold(
            onSuccess = { siteKey = it },
            onFailure = { error = it.message },
        )
    }

    return siteKey to error
}

/**
 * Forwards one-shot [AccountEffect.Message] emissions to [LocalBannerQueue].
 *
 * Shared across the Account section and all standalone account sub-routes because
 * each destination receives its own [AccountViewModel] scoped to its
 * `NavBackStackEntry`. Destinations that pop immediately after emitting an effect
 * (such as sign-in and registration) pass [useNonSuspendingShow] = `true` so the
 * banner is enqueued before navigation cancels the collector.
 */
@Composable
internal fun CollectAccountEffects(
    viewModel: AccountViewModel,
    useNonSuspendingShow: Boolean = false,
    onMessageDispatched: (AccountMessage) -> Unit = {},
) {
    val banners = LocalBannerQueue.current
    val messages = accountMessageTexts()
    val currentOnMessageDispatched by rememberUpdatedState(onMessageDispatched)

    LaunchedEffect(viewModel, messages, banners, useNonSuspendingShow) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is AccountEffect.Message -> {
                    val banner = BannerMessage(
                        text = messages.getValue(effect.message),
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
                    )
                    if (useNonSuspendingShow) {
                        banners.showNow(banner)
                    } else {
                        banners.show(banner)
                    }
                    currentOnMessageDispatched(effect.message)
                }
            }
        }
    }
}
