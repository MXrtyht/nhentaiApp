package com.example.nhentai.ui.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nhentai.R
import com.example.nhentai.ui.feature.settings.account.AccountMessage
import com.example.nhentai.ui.feature.settings.account.AccountViewModel
import com.example.nhentai.ui.feature.settings.account.AuthFormScreen
import com.example.nhentai.ui.feature.settings.account.RegisterFields
import com.example.nhentai.ui.feature.settings.account.SignInFields
import com.example.nhentai.ui.feature.settings.account.text

/**
 * Sign-in destination.
 *
 * Each sub-screen has its own entry on the back stack, so the back gesture
 * returns here and then to Settings rather than leaving Settings outright.
 *
 * No back arrow in the app bar: the app is edge to edge and relies on the system
 * back gesture, which is what the stack above exists to support.
 */
@Composable
fun SettingsSignInRoute(
    onSignedIn: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AccountViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val (siteKey, siteKeyError) = rememberCaptchaSiteKey(viewModel)

    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var submittedSignIn by rememberSaveable { mutableStateOf(false) }

    // Enqueues the banner into the root queue before popping so the collector is
    // not cancelled mid-flight when navigation unwinds this destination.
    CollectAccountEffects(
        viewModel = viewModel,
        useNonSuspendingShow = true,
    ) { message ->
        if (message == AccountMessage.SignedIn) {
            submittedSignIn = false
            onSignedIn()
        }
    }

    LaunchedEffect(uiState.isBusy, uiState.isSignedIn) {
        if (!uiState.isBusy && !uiState.isSignedIn) {
            submittedSignIn = false
        }
    }

    // Handles entering (or restoring) this route while already signed in without
    // bypassing the post-submit effect handler above during an active sign-in.
    val isSignedIn = uiState.isSignedIn
    LaunchedEffect(isSignedIn, submittedSignIn) {
        if (isSignedIn && !submittedSignIn) onSignedIn()
    }

    val title = stringResource(R.string.auth_title_sign_in)

    AuthFormScreen(
        modifier = modifier,
        title = title,
        submitLabel = title,
        isBusy = uiState.isBusy,
        error = uiState.error?.text(),
        siteKey = siteKey,
        siteKeyError = siteKeyError,
        onSubmit = { token ->
            submittedSignIn = true
            viewModel.signIn(username, password, token)
        },
    ) {
        SignInFields(
            username = username,
            onUsernameChange = { username = it },
            password = password,
            onPasswordChange = { password = it },
        )
    }
}

/** Registration destination. */
@Composable
fun SettingsRegisterRoute(
    onRegistered: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AccountViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val (siteKey, siteKeyError) = rememberCaptchaSiteKey(viewModel)

    var username by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var submittedRegister by rememberSaveable { mutableStateOf(false) }

    CollectAccountEffects(
        viewModel = viewModel,
        useNonSuspendingShow = true,
    ) { message ->
        if (message == AccountMessage.Created) {
            submittedRegister = false
            onRegistered()
        }
    }

    LaunchedEffect(uiState.isBusy, uiState.isSignedIn) {
        if (!uiState.isBusy && !uiState.isSignedIn) {
            submittedRegister = false
        }
    }

    val isSignedIn = uiState.isSignedIn
    LaunchedEffect(isSignedIn, submittedRegister) {
        if (isSignedIn && !submittedRegister) onRegistered()
    }

    // Caught before submitting: registration allows three attempts an hour, and
    // spending one on a typo is a bad trade.
    val mismatch = confirmPassword.isNotEmpty() && password != confirmPassword

    // The local check wins over a server error: they cannot both be right, and
    // the mismatch is the one the user can fix right here.
    val error = if (mismatch) {
        stringResource(R.string.auth_err_password_mismatch)
    } else {
        uiState.error?.text()
    }

    AuthFormScreen(
        modifier = modifier,
        title = stringResource(R.string.auth_title_register),
        submitLabel = stringResource(R.string.action_register),
        isBusy = uiState.isBusy,
        error = error,
        siteKey = siteKey,
        siteKeyError = siteKeyError,
        onSubmit = { token ->
            submittedRegister = true
            viewModel.register(username, email, password, token)
        },
    ) {
        RegisterFields(
            username = username,
            onUsernameChange = { username = it },
            email = email,
            onEmailChange = { email = it },
            password = password,
            onPasswordChange = { password = it },
            confirmPassword = confirmPassword,
            onConfirmPasswordChange = { confirmPassword = it },
        )
    }
}
