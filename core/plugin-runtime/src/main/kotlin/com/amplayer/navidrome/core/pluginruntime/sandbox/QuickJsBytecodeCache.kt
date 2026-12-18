package com.amplayer.navidrome.core.pluginruntime.sandbox

import com.dokar.quickjs.QuickJs
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/**
 * Diagnostics snapshot for [QuickJsBytecodeCache].
 */
internal data class BytecodeCacheStats(
    val bootstrapCompiled: Boolean,
    val bootstrapHits: Long,
    val bootstrapMisses: Long,
    val scriptCacheSize: Int,
    val scriptHits: Long,
    val scriptMisses: Long,
)

internal class CoreRuntimeBytecode(
    val bootstrap: ByteArray,
    val runners: ByteArray,
    val initEnvTrigger: ByteArray,
    val executeRunnerTrigger: ByteArray,
)

/**
 * Thread-safe QuickJS bytecode cache shared across isolated per-call [QuickJs] VM instances.
 *
 * Precompiles `sandbox_bootstrap.js`, `sandbox_runners.js`, and runner entrypoints once without
 * per-call bootstrap SHA-256 re-hashing, and maintains bounded SHA-256 LRU caches for single-file
 * scripts and `.zip` CommonJS package modules (`moduleBytecodeCacheCapacity = 256`).
 */
internal class QuickJsBytecodeCache(
    private val scriptBytecodeCacheCapacity: Int = DEFAULT_SCRIPT_BYTECODE_CACHE_CAPACITY,
    private val moduleBytecodeCacheCapacity: Int = DEFAULT_MODULE_BYTECODE_CACHE_CAPACITY,
) {
    private val lock = Any()
    private var cachedCoreBytecode: CoreRuntimeBytecode? = null

    private val scriptBytecodeLru = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean =
            size > scriptBytecodeCacheCapacity.coerceAtLeast(1)
    }

    private val moduleBytecodeLru = object : LinkedHashMap<String, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean =
            size > moduleBytecodeCacheCapacity.coerceAtLeast(1)
    }

    private val bootstrapHits = AtomicLong(0L)
    private val bootstrapMisses = AtomicLong(0L)
    private val scriptHits = AtomicLong(0L)
    private val scriptMisses = AtomicLong(0L)
    private val contentHashComputations = AtomicLong(0L)

    internal fun contentHashComputationsForTesting(): Long = contentHashComputations.get()

    fun getOrCompileCoreBytecode(qjs: QuickJs): CoreRuntimeBytecode {
        synchronized(lock) {
            cachedCoreBytecode?.let {
                bootstrapHits.incrementAndGet()
                return it
            }
        }
        val compiled = CoreRuntimeBytecode(
            bootstrap = qjs.compile(
                code = loadClasspathResource(BOOTSTRAP_RESOURCE_PATH),
                filename = "sandbox_bootstrap.js",
                asModule = false,
            ),
            runners = qjs.compile(
                code = loadClasspathResource(RUNNERS_RESOURCE_PATH),
                filename = "sandbox_runners.js",
                asModule = false,
            ),
            initEnvTrigger = qjs.compile(
                code = "globalThis.__initSandboxEnv();",
                filename = "sandbox_env_init.js",
                asModule = false,
            ),
            executeRunnerTrigger = qjs.compile(
                code = "globalThis.__executeSandboxRunner();",
                filename = "sandbox_runner_exec.js",
                asModule = false,
            ),
        )
        synchronized(lock) {
            val existing = cachedCoreBytecode
            if (existing != null) {
                bootstrapHits.incrementAndGet()
                return existing
            }
            bootstrapMisses.incrementAndGet()
            cachedCoreBytecode = compiled
            return compiled
        }
    }

    fun getOrCompilePluginBytecode(qjs: QuickJs, request: PluginJsEvalRequest): ByteArray {
        val isRaw = request.mode == PluginEvalMode.EVAL_RAW
        val trimmedSha = request.codeSha256?.trim()?.takeIf { it.isNotEmpty() }
        val cacheKey = if (trimmedSha != null) {
            (if (isRaw) "raw:" else "cjs:") + trimmedSha
        } else {
            val cleanedForHash = request.scriptCode.removePrefix("\uFEFF")
            contentHashComputations.incrementAndGet()
            (if (isRaw) "raw:" else "cjs:") + sha256Hex(cleanedForHash)
        }
        synchronized(lock) {
            scriptBytecodeLru[cacheKey]?.let {
                scriptHits.incrementAndGet()
                return it
            }
        }
        scriptMisses.incrementAndGet()
        val cleaned = request.scriptCode.removePrefix("\uFEFF")
        val wrapped = if (isRaw) {
            "globalThis.__pluginEntry = function(require, env, process, Buffer, URL, URLSearchParams, lx, console) {\n$cleaned\n};"
        } else {
            "globalThis.__pluginEntry = function(module, exports, require, env, process, Buffer, URL, URLSearchParams, lx, console) {\n$cleaned\n};"
        }
        val filename = "${request.pluginId.ifBlank { "plugin" }}.js"
        val compiled = qjs.compile(wrapped, filename = filename, asModule = false)
        synchronized(lock) {
            scriptBytecodeLru[cacheKey] = compiled
        }
        return compiled
    }

    fun getOrCompilePackageModuleBytecode(
        qjs: QuickJs,
        modulePath: String,
        sourceCode: String,
        packageCodeSha256: String? = null,
    ): ByteArray {
        val trimmedPkgSha = packageCodeSha256?.trim()?.takeIf { it.isNotEmpty() }
        val cacheKey = if (trimmedPkgSha != null) {
            "pkgmod:$trimmedPkgSha:$modulePath"
        } else {
            val cleanedForHash = sourceCode.removePrefix("\uFEFF")
            contentHashComputations.incrementAndGet()
            "mod:" + sha256Hex(cleanedForHash)
        }
        synchronized(lock) {
            moduleBytecodeLru[cacheKey]?.let {
                scriptHits.incrementAndGet()
                return it
            }
        }
        scriptMisses.incrementAndGet()
        val cleaned = sourceCode.removePrefix("\uFEFF")
        val wrapped =
            "globalThis.__registerLastModule(function(module, exports, require, __filename, __dirname, env, process, Buffer, URL, URLSearchParams, lx, console) {\n$cleaned\n});"
        val compiled = qjs.compile(wrapped, filename = modulePath, asModule = false)
        synchronized(lock) {
            moduleBytecodeLru[cacheKey] = compiled
        }
        return compiled
    }

    fun snapshot(): BytecodeCacheStats = synchronized(lock) {
        BytecodeCacheStats(
            bootstrapCompiled = cachedCoreBytecode != null,
            bootstrapHits = bootstrapHits.get(),
            bootstrapMisses = bootstrapMisses.get(),
            scriptCacheSize = scriptBytecodeLru.size + moduleBytecodeLru.size,
            scriptHits = scriptHits.get(),
            scriptMisses = scriptMisses.get(),
        )
    }

    fun clear() = synchronized(lock) {
        cachedCoreBytecode = null
        scriptBytecodeLru.clear()
        moduleBytecodeLru.clear()
        bootstrapHits.set(0L)
        bootstrapMisses.set(0L)
        scriptHits.set(0L)
        scriptMisses.set(0L)
        contentHashComputations.set(0L)
    }

    companion object {
        const val DEFAULT_SCRIPT_BYTECODE_CACHE_CAPACITY: Int = 8
        const val DEFAULT_MODULE_BYTECODE_CACHE_CAPACITY: Int = 256
        private const val BOOTSTRAP_RESOURCE_PATH = "plugin_runtime/sandbox_bootstrap.js"
        private const val RUNNERS_RESOURCE_PATH = "plugin_runtime/sandbox_runners.js"

        @Volatile
        private var cachedBootstrapText: String? = null

        @Volatile
        private var cachedRunnersText: String? = null

        private fun loadClasspathResource(resourcePath: String): String {
            if (resourcePath == BOOTSTRAP_RESOURCE_PATH) {
                cachedBootstrapText?.let { return it }
            } else if (resourcePath == RUNNERS_RESOURCE_PATH) {
                cachedRunnersText?.let { return it }
            }
            val stream = QuickJsBytecodeCache::class.java.classLoader
                ?.getResourceAsStream(resourcePath)
                ?: error("Missing $resourcePath resource")
            val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (resourcePath == BOOTSTRAP_RESOURCE_PATH) {
                cachedBootstrapText = text
            } else if (resourcePath == RUNNERS_RESOURCE_PATH) {
                cachedRunnersText = text
            }
            return text
        }

        internal fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
