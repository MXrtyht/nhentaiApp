package com.example.nhentai.ui.feature.imagesearch

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import androidx.annotation.VisibleForTesting
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.domain.repository.ImageSearchRepository
import com.example.nhentai.ui.navigation.Destination
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import javax.inject.Inject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Loads the selected image URI, prepares a compressed JPEG payload, and queries
 * [ImageSearchRepository] for matching nhentai galleries.
 */
@HiltViewModel
class ImageSearchViewModel private constructor(
    private val imageSearchRepository: ImageSearchRepository,
    initialUri: String,
    private val imageReader: suspend (String) -> Result<ByteArray>,
) : ViewModel() {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        imageSearchRepository: ImageSearchRepository,
        savedStateHandle: SavedStateHandle,
    ) : this(
        imageSearchRepository = imageSearchRepository,
        initialUri = ImageSearchRouteArgs.imageUri(savedStateHandle),
        imageReader = { uriString -> readAndPrepareImageBytes(context, uriString, Dispatchers.IO) },
    )

    @VisibleForTesting
    internal constructor(
        imageSearchRepository: ImageSearchRepository,
        savedStateHandle: SavedStateHandle,
        ioDispatcher: CoroutineDispatcher,
        imageReader: suspend (String) -> Result<ByteArray>,
    ) : this(
        imageSearchRepository = imageSearchRepository,
        initialUri = ImageSearchRouteArgs.imageUri(savedStateHandle),
        imageReader = { uriString ->
            withContext(ioDispatcher) {
                imageReader(uriString)
            }
        },
    )

    private val _uiState = MutableStateFlow(
        ImageSearchUiState(
            imageUri = initialUri,
            isLoading = initialUri.isNotBlank(),
        ),
    )
    val uiState: StateFlow<ImageSearchUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null

    init {
        if (initialUri.isNotBlank()) {
            executeSearch(initialUri)
        } else {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    hasSearched = true,
                    error = ApiException.BadRequest(code = 400, message = "No image selected"),
                    isImageReadError = true,
                )
            }
        }
    }

    fun retry() {
        val currentUri = _uiState.value.imageUri
        if (currentUri.isNotBlank()) {
            executeSearch(currentUri)
        }
    }

    fun searchNewImage(newImageUri: String) {
        if (newImageUri.isBlank()) return
        executeSearch(newImageUri)
    }

    private fun executeSearch(targetUri: String) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    imageUri = targetUri,
                    isLoading = true,
                    error = null,
                    isImageReadError = false,
                    matches = emptyList(),
                )
            }

            try {
                val bytes = imageReader(targetUri).getOrElse { throwable ->
                    if (throwable is CancellationException) throw throwable
                    val apiError = (throwable as? ApiException)
                        ?: ApiException.BadRequest(
                            code = 400,
                            message = throwable.message ?: "Unable to read selected image",
                        )
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            hasSearched = true,
                            error = apiError,
                            isImageReadError = true,
                        )
                    }
                    return@launch
                }

                val searchResult = imageSearchRepository.searchByImage(
                    imageBytes = bytes,
                    fileName = "search.jpg",
                    mimeType = "image/jpeg",
                )

                searchResult.fold(
                    onSuccess = { matches ->
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                hasSearched = true,
                                matches = matches,
                                error = null,
                            )
                        }
                    },
                    onFailure = { throwable ->
                        if (throwable is CancellationException) throw throwable
                        val apiError = (throwable as? ApiException)
                            ?: ApiException.Unknown(throwable)
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                hasSearched = true,
                                error = apiError,
                            )
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    companion object {
        private const val MAX_IMAGE_DIMENSION_PX = 1024
        private const val JPEG_QUALITY = 82
        private const val MAX_RAW_BYTES = 15 * 1024 * 1024
        private const val IMAGE_CACHE_DIR = "image_search_cache"
        private const val MAX_CACHED_SEARCH_IMAGES = 5
        private const val JPEG_CACHE_EXT = ".jpg"
        private const val RAW_CACHE_EXT = ".raw"
        private const val TEMP_SUFFIX = ".tmp"
        private const val PART_SUFFIX = ".part"

        internal suspend fun readAndPrepareImageBytes(
            context: Context,
            uriString: String,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): Result<ByteArray> = withContext(ioDispatcher) {
            try {
                Result.success(prepareImageBytes(context, uriString))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        private suspend fun prepareImageBytes(
            context: Context,
            uriString: String,
        ): ByteArray {
            val uri = uriString.toUri()
            val resolver = context.contentResolver
            val cacheSubDir = File(context.cacheDir, IMAGE_CACHE_DIR)
            val cacheKey = cacheKeyForUri(uriString)
            val jpegCacheFile = File(cacheSubDir, "$cacheKey$JPEG_CACHE_EXT")
            val rawCacheFile = File(cacheSubDir, "$cacheKey$RAW_CACHE_EXT")
            var rawTempFile: File? = null

            try {
                val inputStream = try {
                    resolver.openInputStream(uri)
                        ?: throw IOException("Cannot open image stream")
                } catch (e: SecurityException) {
                    findCachedFile(cacheSubDir, cacheKey)?.let { return it.readBytes() }
                    throw IOException(
                        "Selected image permission expired. Please pick the image again.",
                        e,
                    )
                } catch (e: IOException) {
                    findCachedFile(cacheSubDir, cacheKey)?.let { return it.readBytes() }
                    throw e
                }

                val coroutineContext = currentCoroutineContext()
                try {
                    inputStream.use { stream ->
                        if (!cacheSubDir.exists() && !cacheSubDir.mkdirs()) {
                            throw IOException("Cannot create image search cache directory")
                        }
                        val tempFile = File.createTempFile("raw_", PART_SUFFIX, cacheSubDir)
                        rawTempFile = tempFile
                        copyBoundedToFile(
                            stream = stream,
                            targetFile = tempFile,
                            maxBytes = MAX_RAW_BYTES,
                            onChunk = { coroutineContext.ensureActive() },
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SecurityException) {
                    findCachedFile(cacheSubDir, cacheKey)?.let { return it.readBytes() }
                    throw IOException(
                        "Selected image permission expired. Please pick the image again.",
                        e,
                    )
                } catch (e: IOException) {
                    findCachedFile(cacheSubDir, cacheKey)?.let { return it.readBytes() }
                    throw e
                }
                val tempFile = checkNotNull(rawTempFile)

                val boundsOptions = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                BitmapFactory.decodeFile(tempFile.absolutePath, boundsOptions)

                val srcWidth = boundsOptions.outWidth
                val srcHeight = boundsOptions.outHeight

                if (srcWidth > 0 && srcHeight > 0) {
                    val exifOrientation = runCatching {
                        ExifInterface(tempFile.absolutePath).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_NORMAL,
                        )
                    }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

                    val sampleSize = calculateInSampleSize(
                        width = srcWidth,
                        height = srcHeight,
                        maxDimension = MAX_IMAGE_DIMENSION_PX,
                    )
                    val decodeOptions = BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                    }
                    val decoded = BitmapFactory.decodeFile(tempFile.absolutePath, decodeOptions)

                    if (decoded != null) {
                        val prepared = prepareForJpegUpload(
                            source = decoded,
                            exifOrientation = exifOrientation,
                            maxDimension = MAX_IMAGE_DIMENSION_PX,
                        )
                        try {
                            val jpegBytes = ByteArrayOutputStream().use { out ->
                                if (!prepared.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                                    throw IOException("Failed to compress image")
                                }
                                out.toByteArray()
                            }
                            persistPreparedImageCache(
                                targetFile = jpegCacheFile,
                                bytes = jpegBytes,
                                staleSibling = rawCacheFile,
                            )
                            return jpegBytes
                        } finally {
                            if (prepared !== decoded) {
                                prepared.recycle()
                            }
                            decoded.recycle()
                        }
                    }
                }

                // Fallback for formats BitmapFactory could not decode directly: send raw bytes
                // and cache under a non-JPEG suffix so the file extension does not mislead readers.
                val rawBytes = tempFile.readBytes()
                persistPreparedImageFile(
                    sourceTempFile = tempFile,
                    targetFile = rawCacheFile,
                    staleSibling = jpegCacheFile,
                )
                return rawBytes
            } finally {
                if (rawTempFile != null && rawTempFile.exists()) {
                    rawTempFile.delete()
                }
            }
        }

        internal fun copyBoundedToFile(
            stream: InputStream,
            targetFile: File,
            maxBytes: Int,
            onChunk: () -> Unit = {},
        ): Long {
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            var completed = false
            try {
                FileOutputStream(targetFile).use { output ->
                    while (true) {
                        onChunk()
                        val read = stream.read(buffer)
                        if (read == -1) break
                        total += read
                        if (total > maxBytes.toLong()) {
                            throw IOException("Selected image is too large")
                        }
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
                if (total == 0L) {
                    throw IOException("Selected image is empty")
                }
                completed = true
                return total
            } finally {
                if (!completed && targetFile.exists()) {
                    targetFile.delete()
                }
            }
        }

        private fun cacheKeyForUri(uriString: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(uriString.toByteArray(Charsets.UTF_8))
            return digest.take(12).joinToString("") { "%02x".format(it) }
        }

        internal fun findCachedFile(cacheSubDir: File, cacheKey: String): File? {
            val jpegFile = File(cacheSubDir, "$cacheKey$JPEG_CACHE_EXT")
            if (jpegFile.isFile && jpegFile.length() > 0L) return jpegFile
            val rawFile = File(cacheSubDir, "$cacheKey$RAW_CACHE_EXT")
            if (rawFile.isFile && rawFile.length() > 0L) return rawFile
            return null
        }

        internal fun writeFileAtomically(targetFile: File, bytes: ByteArray) {
            val dir = targetFile.parentFile ?: throw IOException("Missing cache directory")
            if (!dir.exists() && !dir.mkdirs()) {
                throw IOException("Cannot create cache directory")
            }
            val tempFile = File.createTempFile("${targetFile.name}.", TEMP_SUFFIX, dir)
            try {
                FileOutputStream(tempFile).use { out ->
                    out.write(bytes)
                    out.flush()
                }
                replaceFileAtomically(tempFile, targetFile)
            } finally {
                if (tempFile.exists()) tempFile.delete()
            }
        }

        private fun replaceFileAtomically(tempFile: File, targetFile: File) {
            if (tempFile.renameTo(targetFile)) return
            val backup = if (targetFile.exists()) {
                File(targetFile.parentFile, "${tempFile.name}.bak").also { bak ->
                    if (bak.exists()) bak.delete()
                    if (!targetFile.renameTo(bak)) {
                        throw IOException("Failed to move existing file ${targetFile.name} aside")
                    }
                }
            } else {
                null
            }
            if (tempFile.renameTo(targetFile)) {
                backup?.delete()
            } else {
                backup?.renameTo(targetFile)
                throw IOException("Failed to rename ${tempFile.name} to ${targetFile.name}")
            }
        }

        private fun persistPreparedImageCache(
            targetFile: File,
            bytes: ByteArray,
            staleSibling: File,
        ) {
            runCatching {
                writeFileAtomically(targetFile, bytes)
                if (staleSibling.exists()) staleSibling.delete()
                targetFile.setLastModified(System.currentTimeMillis())
                pruneCacheDir(targetFile.parentFile)
            }
        }

        private fun persistPreparedImageFile(
            sourceTempFile: File,
            targetFile: File,
            staleSibling: File,
        ) {
            runCatching {
                val dir = targetFile.parentFile ?: return
                if (!dir.exists() && !dir.mkdirs()) return
                replaceFileAtomically(sourceTempFile, targetFile)
                if (staleSibling.exists()) staleSibling.delete()
                targetFile.setLastModified(System.currentTimeMillis())
                pruneCacheDir(dir)
            }
        }

        private fun pruneCacheDir(dir: File?) {
            val files = dir?.listFiles()
                ?.filter {
                    it.isFile &&
                        !it.name.endsWith(TEMP_SUFFIX) &&
                        !it.name.endsWith(PART_SUFFIX) &&
                        !it.name.endsWith(".bak")
                }
                ?.sortedByDescending { it.lastModified() }
                ?: return
            if (files.size > MAX_CACHED_SEARCH_IMAGES) {
                files.drop(MAX_CACHED_SEARCH_IMAGES).forEach { stale ->
                    stale.delete()
                }
            }
        }

        internal fun calculateInSampleSize(
            width: Int,
            height: Int,
            maxDimension: Int,
        ): Int {
            var inSampleSize = 1
            val longest = max(width, height)
            while (longest / inSampleSize > maxDimension * 2) {
                inSampleSize *= 2
            }
            return inSampleSize
        }

        internal fun prepareForJpegUpload(
            source: Bitmap,
            exifOrientation: Int,
            maxDimension: Int,
        ): Bitmap {
            val width = source.width
            val height = source.height
            val isNormalOrientation =
                exifOrientation == ExifInterface.ORIENTATION_NORMAL ||
                    exifOrientation == ExifInterface.ORIENTATION_UNDEFINED
            if (isNormalOrientation && max(width, height) <= maxDimension && !source.hasAlpha()) {
                return source
            }

            val matrix = Matrix()
            val orientedWidth: Int
            val orientedHeight: Int

            when (exifOrientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> {
                    orientedWidth = width
                    orientedHeight = height
                    matrix.setScale(-1f, 1f)
                    matrix.postTranslate(width.toFloat(), 0f)
                }
                ExifInterface.ORIENTATION_ROTATE_180 -> {
                    orientedWidth = width
                    orientedHeight = height
                    matrix.setRotate(180f)
                    matrix.postTranslate(width.toFloat(), height.toFloat())
                }
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                    orientedWidth = width
                    orientedHeight = height
                    matrix.setScale(1f, -1f)
                    matrix.postTranslate(0f, height.toFloat())
                }
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    orientedWidth = height
                    orientedHeight = width
                    matrix.setRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_90 -> {
                    orientedWidth = height
                    orientedHeight = width
                    matrix.setRotate(90f)
                    matrix.postTranslate(height.toFloat(), 0f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    orientedWidth = height
                    orientedHeight = width
                    matrix.setRotate(270f)
                    matrix.postScale(-1f, 1f)
                    matrix.postTranslate(height.toFloat(), width.toFloat())
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> {
                    orientedWidth = height
                    orientedHeight = width
                    matrix.setRotate(270f)
                    matrix.postTranslate(0f, width.toFloat())
                }
                else -> {
                    orientedWidth = width
                    orientedHeight = height
                }
            }

            val longest = max(orientedWidth, orientedHeight)
            val targetWidth: Int
            val targetHeight: Int
            if (longest > maxDimension) {
                val scale = maxDimension.toFloat() / longest.toFloat()
                targetWidth = (orientedWidth * scale).roundToInt().coerceAtLeast(1)
                targetHeight = (orientedHeight * scale).roundToInt().coerceAtLeast(1)
                matrix.postScale(
                    targetWidth.toFloat() / orientedWidth.toFloat(),
                    targetHeight.toFloat() / orientedHeight.toFloat(),
                )
            } else {
                targetWidth = orientedWidth
                targetHeight = orientedHeight
            }

            // Composite onto an opaque white background so alpha transparency in PNG/WebP
            // images is flattened cleanly instead of turning black during JPEG encoding.
            val output = createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
            canvas.drawBitmap(source, matrix, paint)
            return output
        }
    }
}

object ImageSearchRouteArgs {
    fun imageUri(savedStateHandle: SavedStateHandle): String =
        Destination.ImageSearch.decode(
            savedStateHandle.get<String>(Destination.ImageSearch.ARG_IMAGE_URI),
        )
}
