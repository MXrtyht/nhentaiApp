package com.example.nhentai.data.repository

import com.example.nhentai.data.mapper.toDomain
import com.example.nhentai.data.remote.NhentaiApi
import com.example.nhentai.data.remote.apiCall
import com.example.nhentai.domain.model.CdnConfig
import com.example.nhentai.domain.repository.ConfigRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Default [ConfigRepository].
 *
 * Seeded with [CdnConfig.Fallback] so the very first gallery list can render its
 * thumbnails even if `/config` has not answered yet; the fallback hosts mirror
 * the ones nhentai has used for years.
 */
@Singleton
class ConfigRepositoryImpl @Inject constructor(
    private val api: NhentaiApi,
    private val imageUrlBuilderProvider: ImageUrlBuilderProvider,
) : ConfigRepository {

    private val _cdnConfig = MutableStateFlow(CdnConfig.Fallback)
    override val cdnConfig: StateFlow<CdnConfig> = _cdnConfig.asStateFlow()

    override suspend fun refresh(): Result<CdnConfig> =
        apiCall { api.getConfig() }
            .map { dto ->
                val domain = dto.toDomain()
                // Only adopt a config that actually carries hosts; an empty list
                // from a misbehaving edge would otherwise break every image.
                if (domain.hasImageServers && domain.hasThumbServers && _cdnConfig.value != domain) {
                    _cdnConfig.value = domain
                    imageUrlBuilderProvider.invalidate()
                }
                _cdnConfig.value
            }
}
