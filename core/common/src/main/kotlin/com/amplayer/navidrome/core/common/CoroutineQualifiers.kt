package com.amplayer.navidrome.core.common

import javax.inject.Qualifier

/**
 * Qualifier for the process-wide [kotlinx.coroutines.CoroutineScope] backed by a
 * [kotlinx.coroutines.SupervisorJob] on [kotlinx.coroutines.Dispatchers.Default].
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

/**
 * Qualifier for [kotlinx.coroutines.Dispatchers.IO].
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

/**
 * Qualifier for [kotlinx.coroutines.Dispatchers.Default].
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DefaultDispatcher

/**
 * Qualifier for [kotlinx.coroutines.Dispatchers.Main].
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class MainDispatcher
