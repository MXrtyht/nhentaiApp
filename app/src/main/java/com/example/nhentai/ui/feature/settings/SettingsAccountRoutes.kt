package com.example.nhentai.ui.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nhentai.ui.feature.settings.account.AccountViewModel
import com.example.nhentai.ui.feature.settings.account.ApiKeysScreen
import com.example.nhentai.ui.feature.settings.account.SessionsScreen

/**
 * Signed-in devices destination.
 *
 * Loads on entry rather than at Settings level: the list is only useful while
 * this screen is visible, and fetching it earlier would spend a request for a
 * screen the user may never open.
 *
 * # Why the effects are collected here as well as in the section screen
 *
 * This is its own navigation destination, so [SettingsSectionRoute]'s collector
 * is not composed while it is on screen -- and a `Channel`-backed effect flow does
 * not queue for a collector that is not there. `revokeSession` reported its
 * outcome through that flow, so a successful sign-out from this list was sent to
 * nobody and said nothing. The banner only ever appeared for a revocation started
 * from somewhere the section screen was watching, which is nowhere.
 */
@Composable
fun SettingsSessionsRoute(
    modifier: Modifier = Modifier,
    viewModel: AccountViewModel = hiltViewModel(),
) {
    val state by viewModel.sessions.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.loadSessions()
    }

    CollectAccountEffects(viewModel)

    SessionsScreen(
        modifier = modifier,
        state = state,
        onRevoke = viewModel::revokeSession,
    )
}

/**
 * API keys destination.
 *
 * Collects [AccountViewModel.effects] via [CollectAccountEffects] for the same
 * reason as [SettingsSessionsRoute]: [SettingsSectionRoute] is not composed
 * while a standalone sub-route is active.
 */
@Composable
fun SettingsApiKeysRoute(
    modifier: Modifier = Modifier,
    viewModel: AccountViewModel = hiltViewModel(),
) {
    val state by viewModel.apiKeys.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.loadApiKeys()
    }

    CollectAccountEffects(viewModel)

    ApiKeysScreen(
        modifier = modifier,
        state = state,
        onCreate = viewModel::createApiKey,
        onDismissCreated = viewModel::dismissCreatedKey,
        onRevoke = viewModel::revokeApiKey,
    )
}
