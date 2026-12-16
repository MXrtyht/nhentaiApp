package com.example.nhentai.di

import com.example.nhentai.data.repository.AuthRepositoryImpl
import com.example.nhentai.data.repository.ConfigRepositoryImpl
import com.example.nhentai.data.repository.DownloadRepositoryImpl
import com.example.nhentai.data.repository.GalleryRepositoryImpl
import com.example.nhentai.data.repository.ImageSearchRepositoryImpl
import com.example.nhentai.data.repository.UpdateRepositoryImpl
import com.example.nhentai.domain.repository.AuthRepository
import com.example.nhentai.domain.repository.ConfigRepository
import com.example.nhentai.domain.repository.DownloadRepository
import com.example.nhentai.domain.repository.GalleryRepository
import com.example.nhentai.domain.repository.ImageSearchRepository
import com.example.nhentai.domain.repository.UpdateRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Binds repository interfaces to their implementations. */
@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    @Singleton
    abstract fun bindConfigRepository(impl: ConfigRepositoryImpl): ConfigRepository

    @Binds
    @Singleton
    abstract fun bindGalleryRepository(impl: GalleryRepositoryImpl): GalleryRepository

    @Binds
    @Singleton
    abstract fun bindAuthRepository(impl: AuthRepositoryImpl): AuthRepository

    @Binds
    @Singleton
    abstract fun bindDownloadRepository(impl: DownloadRepositoryImpl): DownloadRepository

    @Binds
    @Singleton
    abstract fun bindUpdateRepository(impl: UpdateRepositoryImpl): UpdateRepository

    @Binds
    @Singleton
    abstract fun bindImageSearchRepository(impl: ImageSearchRepositoryImpl): ImageSearchRepository
}
