package com.example.nhentai.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Every navigation destination in the app.
 *
 * Routes are declared here so that feature modules added later only extend this
 * sealed hierarchy instead of scattering string literals.
 */
sealed interface Destination {

    val route: String

    /** Top level destinations shown in the bottom navigation bar. */
    data object Home : Destination {
        override val route: String = "home"
    }

    /**
     * Downloads.
     *
     * Replaces the search tab: searching now starts from the box at the top of
     * Home, which is where a query is typed and therefore where it belongs.
     */
    data object Downloads : Destination {
        override val route: String = "downloads"
    }

    /**
     * Search results, opened from the box on Home or from a tag on a detail
     * screen.
     *
     * A pushed destination rather than a tab: back has to return to whatever
     * started the search, whether that is Home or the gallery a tag was tapped on.
     *
     * The query is carried as a base64url string. The nhentai query syntax
     * contains `/`, `:`, `"` and `>`; percent-encoding it inside a path segment is
     * legal but the extra decode step is one more place to get wrong, and base64url
     * is safe in a path with no escaping at all.
     */
    data object SearchQuery : Destination {
        const val ARG_QUERY = "query"
        override val route: String = "search/{$ARG_QUERY}"

        fun createRoute(query: String): String {
            val encoded = android.util.Base64.encodeToString(
                query.toByteArray(Charsets.UTF_8),
                android.util.Base64.URL_SAFE or
                    android.util.Base64.NO_PADDING or
                    android.util.Base64.NO_WRAP,
            )
            return "search/$encoded"
        }

        fun decode(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            return runCatching {
                String(
                    android.util.Base64.decode(
                        raw,
                        android.util.Base64.URL_SAFE or
                            android.util.Base64.NO_PADDING or
                            android.util.Base64.NO_WRAP,
                    ),
                    Charsets.UTF_8,
                )
            }.getOrDefault("")
        }
    }

    /**
     * Reverse image search results backed by soutubot.moe.
     *
     * The selected content URI is encoded as base64url so slashes, colons and
     * query parameters inside `content://...` never collide with route segments.
     */
    data object ImageSearch : Destination {
        const val ARG_IMAGE_URI = "image_uri"
        override val route: String = "image-search/{$ARG_IMAGE_URI}"

        fun createRoute(imageUri: String): String {
            val encoded = java.util.Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(imageUri.toByteArray(Charsets.UTF_8))
            return "image-search/$encoded"
        }

        fun decode(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            return runCatching {
                String(
                    java.util.Base64.getUrlDecoder().decode(raw),
                    Charsets.UTF_8,
                )
            }.getOrDefault("")
        }
    }

    data object Favorites : Destination {
        override val route: String = "favorites"
    }

    data object Settings : Destination {
        override val route: String = "settings"
    }

    /**
     * The screens reached by tapping a section of Settings.
     *
     * Settings itself lists sections only; each one's contents live behind a push,
     * so the top level stays short enough to read at a glance instead of being one
     * long scroll of unrelated controls. The section is a route argument rather than
     * four separate destinations because they share the entire screen -- only the
     * body differs -- and four near-identical composables would be four places to
     * fix the next layout bug.
     */
    data object SettingsSectionDetail : Destination {
        const val ARG_SECTION = "section"
        override val route: String = "settings/section/{$ARG_SECTION}"

        fun createRoute(section: SettingsSectionKey): String =
            "settings/section/${section.name}"
    }

    /**
     * Account sub-screens of Settings.
     *
     * Real navigation destinations rather than a `when` inside the Settings
     * composable: the system back gesture has to unwind them one at a time, and
     * that only works if they are genuinely on the back stack.
     */
    data object SettingsSignIn : Destination {
        override val route: String = "settings/sign-in"
    }

    data object SettingsRegister : Destination {
        override val route: String = "settings/register"
    }

    data object SettingsSessions : Destination {
        override val route: String = "settings/sessions"
    }

    data object SettingsApiKeys : Destination {
        override val route: String = "settings/api-keys"
    }

    /**
     * Gallery detail.
     *
     * [ARG_OFFLINE] marks a gallery opened from the downloads screen. That screen
     * exists to read what is on disk, so its detail view leaves out everything that
     * needs the network -- related galleries above all, which would be a strip of
     * blank covers offline.
     */
    data object GalleryDetail {
        const val ARG_GALLERY_ID = "gallery_id"
        const val ARG_OFFLINE = "offline"
        val route: String = "gallery/{$ARG_GALLERY_ID}?$ARG_OFFLINE={$ARG_OFFLINE}"

        fun createRoute(galleryId: Long, offline: Boolean = false): String =
            "gallery/$galleryId?$ARG_OFFLINE=$offline"
    }

    /**
     * Full-screen reader.
     *
     * [ARG_OFFLINE] mirrors the flag on [GalleryDetail]: a gallery opened from the
     * downloads screen is read from its saved pages and never from the network, so
     * it works with the radio off and does not spend traffic on what is already on
     * disk. A gallery opened from anywhere else streams from the CDN as before.
     */
    data object Reader {
        const val ARG_GALLERY_ID = "gallery_id"
        const val ARG_PAGE = "page"
        const val ARG_OFFLINE = "offline"

        val route: String =
            "reader/{$ARG_GALLERY_ID}?$ARG_PAGE={$ARG_PAGE}&$ARG_OFFLINE={$ARG_OFFLINE}"

        fun createRoute(galleryId: Long, page: Int = 1, offline: Boolean = false): String =
            "reader/$galleryId?$ARG_PAGE=$page&$ARG_OFFLINE=$offline"
    }
}

/**
 * The sections of Settings, each with its own pushed screen.
 *
 * Named rather than addressed by index so a route survives reordering, and so the
 * `when` that builds the body is exhaustive: adding a section here fails to compile
 * until a screen exists for it, which is the only reliable way to keep the list and
 * the bodies in step.
 */
enum class SettingsSectionKey(
    val labelResId: Int,
    val icon: ImageVector,
) {
    ACCOUNT(
        com.example.nhentai.R.string.settings_section_account,
        Icons.Outlined.Person,
    ),
    PERSONALIZATION(
        com.example.nhentai.R.string.settings_section_personalization,
        Icons.Outlined.Palette,
    ),
    STORAGE(
        com.example.nhentai.R.string.settings_section_storage,
        Icons.Outlined.Storage,
    ),
    ABOUT(
        com.example.nhentai.R.string.settings_section_about,
        Icons.Outlined.Info,
    ),
}

/**
 * Destinations rendered as items of the bottom navigation bar.
 *
 * Declaration order is the on-screen order -- `BottomBar` iterates `entries`.
 *
 * Each entry carries two glyphs. [icon] is the resting, outlined form; [selectedIcon]
 * is drawn inside the accent disc when this destination is the current one. Both are
 * declared here rather than derived from [icon]'s name so that adding a destination
 * fails to compile until somebody decides what it looks like selected -- the same
 * reason the settings sections carry their own icons.
 */
enum class TopLevelDestination(
    val destination: Destination,
    val labelResId: Int,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
) {
    HOME(
        Destination.Home,
        com.example.nhentai.R.string.nav_home,
        Icons.Outlined.Home,
        Icons.Filled.Home,
    ),
    FAVORITES(
        Destination.Favorites,
        com.example.nhentai.R.string.nav_favorites,
        Icons.Outlined.FavoriteBorder,
        Icons.Filled.Favorite,
    ),
    DOWNLOADS(
        Destination.Downloads,
        com.example.nhentai.R.string.nav_downloads,
        Icons.Outlined.Download,
        Icons.Filled.Download,
    ),
    SETTINGS(
        Destination.Settings,
        com.example.nhentai.R.string.nav_settings,
        Icons.Outlined.Settings,
        Icons.Filled.Settings,
    ),
}
