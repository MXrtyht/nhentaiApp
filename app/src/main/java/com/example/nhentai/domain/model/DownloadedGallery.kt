package com.example.nhentai.domain.model

/**
 * A gallery that has been saved for offline reading.
 *
 * Built from the `.meta.json` written beside the pages, not from a database row:
 * the files are the source of truth, so a row that outlives its folder cannot
 * appear here.
 */
data class DownloadedGallery(
    val galleryId: Long,
    val mediaId: String,
    val title: String,
    val pageCount: Int,
    /**
     * Pages actually on disk.
     *
     * Equal to [pageCount] for a finished gallery, and less for one whose download
     * was interrupted -- a partial record is written on failure so the folder can
     * be described, resumed or deleted instead of becoming invisible leftovers.
     */
    val downloadedPages: Int,
    val totalBytes: Long,
    /** Epoch seconds, or 0 for a partial record that never completed. */
    val completedAt: Long,
    val tags: List<DownloadedTag>,
    /**
     * The gallery's first page on disk, used as its cover.
     *
     * Local rather than a URL: a downloaded gallery has to be browsable with no
     * connection at all, and a cover fetched from the network would leave every
     * card blank offline. Null only when no page has landed yet.
     */
    val coverFile: java.io.File? = null,
) {
    /** True when every page is present and the gallery can be read offline. */
    val isComplete: Boolean get() = pageCount > 0 && downloadedPages >= pageCount
}

/**
 * A tag belonging to a downloaded gallery.
 *
 * Trimmed to what the downloads screen needs: the id for jumping to that tag's
 * listings, and enough to render its name and kind. No counts, no descriptions --
 * both would be stale the moment they were written.
 */
data class DownloadedTag(
    val id: Long,
    val type: TagKind,
    val name: String,
    val slug: String,
)

/**
 * Progress of a gallery that is being downloaded right now.
 *
 * Read from the filesystem, so it survives the app being killed: how many pages
 * are on disk is the only progress figure that cannot be wrong.
 *
 * [pageCount] comes from the coordinator rather than from the metadata file,
 * because that file is only written once every page is in. Until the gallery's
 * detail has been fetched the count is 0 and the UI shows an indeterminate state.
 */
data class DownloadProgress(
    val galleryId: Long,
    val title: String,
    val downloadedPages: Int,
    val pageCount: Int,
    /** Cover URL, so the grid can draw the card before anything has landed. */
    val thumbnailUrl: String = "",
    /**
     * Always 0 for a download in progress, and that is deliberate.
     *
     * A figure that grows the whole time the gallery is arriving never reads as
     * "this is how big this is", and the page ring beside it already answers "how
     * far along". Producing it also meant summing every page file on every poll.
     * A size is shown once the download finishes, where it is a fact rather than a
     * moving target, and by then it comes from the metadata file instead.
     *
     * The field stays because [DownloadedGallery] carries the finished figure and
     * the grid draws both through one card shape. Do not expect it to be populated
     * here.
     */
    val totalBytes: Long = 0,
) {
    /** 0f..1f, or 0f when the page count is not known yet. */
    val fraction: Float
        get() = if (pageCount > 0) (downloadedPages.toFloat() / pageCount).coerceIn(0f, 1f) else 0f

    /** True once the coordinator has told us how many pages to expect. */
    val isCountKnown: Boolean get() = pageCount > 0
}
