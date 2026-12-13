package com.example.nhentai.di

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.work.WorkManager
import coil3.SingletonImageLoader
import com.example.nhentai.data.repository.AuthRepositoryImpl
import com.example.nhentai.data.storage.QuotaCheck
import com.example.nhentai.data.storage.StorageQuota
import com.example.nhentai.domain.repository.AuthRepository
import com.example.nhentai.domain.repository.UpdateRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Work that runs once per process, in the background.
 *
 * Nothing here blocks the first frame. The account is restored from storage
 * synchronously-once by [AuthRepository.restoreSession], and everything after
 * that is a background refresh whose result only matters if it contradicts what
 * storage said.
 */
@Singleton
class AppStartup @Inject constructor(
    @ApplicationContext private val context: Context,
    private val authRepository: AuthRepository,
    private val authRepositoryImpl: AuthRepositoryImpl,
    private val storageQuota: StorageQuota,
    private val updateRepository: UpdateRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun initialize() {
        // Pre-warm Coil's SingletonImageLoader (including DiskCache journal open)
        // on Dispatchers.IO so the first AsyncImage on the main thread gets an
        // already-initialized loader rather than touching the cache journal on draw.
        scope.launch(Dispatchers.IO) {
            runCatching { SingletonImageLoader.get(context) }
        }

        // A downloaded update APK is dead weight the moment the installer is done
        // with it, and neither outcome can be observed at that moment: a
        // successful install kills this process, and whether the user cancelled
        // is not reported reliably. So every launch clears the leftovers.
        scope.launch { runCatching { updateRepository.clearDownloadedInstaller() } }

        scope.launch {
            // 1. Render the cached account immediately. No network involved.
            authRepository.restoreSession()

            // 2. Confirm it in the background, without blocking anything.
            //
            //    A 401 here means the stored credential is dead and moves the state
            //    to Expired; a network failure is ignored, because being offline is
            //    not evidence of anything and must not sign the user out. Skip the
            //    request altogether when the device has no validated network so we
            //    do not wake the radio or hit an avoidable timeout.
            if (isNetworkAvailable()) {
                authRepositoryImpl.refreshUser()
            }
        }

        // Enforce the storage limit once per launch.
        //
        // Delayed slightly so walking the downloads directory does not contend
        // with first-frame rendering and initial feed I/O on cold start.
        //
        // Doing it here rather than when a download starts means the app never sits
        // over its budget for long: the cache grows on its own as pages are browsed,
        // and a user who is not downloading anything would otherwise never have it
        // trimmed. The action taken is the quiet one -- drop the cache -- and only
        // that; downloads belong to the user, not to a cleanup pass.
        scope.launch {
            delay(STORAGE_CHECK_DELAY_MS)
            runCatching {
                when (val result = storageQuota.check()) {
                    is QuotaCheck.FreedCache -> Log.i(
                        TAG,
                        "cleared image cache to stay under ${result.limit.label}",
                    )

                    is QuotaCheck.Exceeded -> Log.w(
                        TAG,
                        "over ${result.limit.label} even after clearing the cache; " +
                            "new downloads will be refused",
                    )

                    is QuotaCheck.Allowed -> Unit
                }
            }
        }

        // A download leaves a work record behind in every terminal state: a
        // finished one, a failed one, a cancelled one. None of them is ever looked
        // at again -- the downloads screen reads the filesystem, and resume works
        // from the page files -- so they exist only to accumulate.
        //
        // `pruneWork()` is the only supported way to remove them. Its threshold is
        // WorkManager's own ninety days and cannot be lowered, but it is called on
        // every start, which means the database is trimmed at least as often as the
        // app is opened rather than never.
        //
        // Deliberately not awaited: nothing depends on the result, and it runs off
        // the main thread on WorkManager's own executor.
        scope.launch {
            runCatching { WorkManager.getInstance(context).pruneWork() }
        }
    }

    private fun isNetworkAvailable(): Boolean {
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
        val network = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private companion object {
        const val TAG = "AppStartup"
        const val STORAGE_CHECK_DELAY_MS = 3_500L
    }
}

