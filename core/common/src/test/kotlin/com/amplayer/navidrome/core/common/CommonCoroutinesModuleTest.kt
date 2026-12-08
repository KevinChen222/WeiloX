package com.amplayer.navidrome.core.common

import dagger.Module
import dagger.Provides
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CommonCoroutinesModuleTest {

    @Test
    fun `coroutine qualifiers carry javax Qualifier and BINARY retention`() {
        val qualifiers = listOf(
            ApplicationScope::class.java,
            IoDispatcher::class.java,
            DefaultDispatcher::class.java,
            MainDispatcher::class.java,
        )
        for (qualifier in qualifiers) {
            assertTrue(
                "${qualifier.simpleName} must be annotated with @Qualifier",
                qualifier.isAnnotationPresent(Qualifier::class.java),
            )
            val retention = qualifier.getAnnotation(Retention::class.java)
            assertEquals(
                "${qualifier.simpleName} must use AnnotationRetention.BINARY (RetentionPolicy.CLASS)",
                RetentionPolicy.CLASS,
                retention?.value,
            )
        }
    }

    @Test
    fun `module declares Hilt Module and provider annotations`() {
        val moduleClass = CommonCoroutinesModule::class.java
        assertTrue(moduleClass.isAnnotationPresent(Module::class.java))

        val provideAppScope = moduleClass.getDeclaredMethod("provideApplicationScope")
        assertTrue(provideAppScope.isAnnotationPresent(Provides::class.java))
        assertTrue(provideAppScope.isAnnotationPresent(Singleton::class.java))

        for (methodName in listOf("provideIoDispatcher", "provideDefaultDispatcher", "provideMainDispatcher")) {
            val method = moduleClass.getDeclaredMethod(methodName)
            assertTrue("$methodName must be annotated with @Provides", method.isAnnotationPresent(Provides::class.java))
        }
    }

    @Test
    fun `provideApplicationScope uses SupervisorJob and Default dispatcher`() = runTest {
        val scope = CommonCoroutinesModule.provideApplicationScope()
        try {
            assertSame(Dispatchers.Default, scope.coroutineContext[ContinuationInterceptor])
            assertTrue(scope.isActive)

            val failingChild = scope.async { error("isolated child failure") }
            val result = runCatching { failingChild.await() }
            assertTrue(result.isFailure)

            // SupervisorJob must keep the scope and subsequent sibling coroutines alive.
            assertTrue("SupervisorJob must remain active after child failure", scope.isActive)
            assertEquals(42, scope.async { 42 }.await())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `dispatcher providers return expected standard dispatchers`() {
        assertSame(Dispatchers.IO, CommonCoroutinesModule.provideIoDispatcher())
        assertSame(Dispatchers.Default, CommonCoroutinesModule.provideDefaultDispatcher())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `provideMainDispatcher returns Dispatchers Main`() {
        Dispatchers.setMain(StandardTestDispatcher())
        try {
            assertSame(Dispatchers.Main, CommonCoroutinesModule.provideMainDispatcher())
        } finally {
            Dispatchers.resetMain()
        }
    }
}
