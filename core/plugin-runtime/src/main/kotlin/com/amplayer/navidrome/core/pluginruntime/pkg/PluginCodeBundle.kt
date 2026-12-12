package com.amplayer.navidrome.core.pluginruntime.pkg

import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Executable payload for an installed plugin: either a classic single-file CommonJS `.js` script
 * (`packageModules` empty) or a multi-file modular `.zip` / `.wlxplugin` package.
 */
data class PluginCodeBundle(
    val entryCode: String,
    val entryModulePath: String? = null,
    val packageModules: Map<String, String> = emptyMap(),
    val packageLocalesJson: String? = null,
    val codeSha256: String? = null,
) {
    val isPackage: Boolean
        get() = packageModules.isNotEmpty() && !entryModulePath.isNullOrBlank()

    /**
     * Content-addressed SHA-256 identifier used to deduplicate IPC code transfers into
     * `:source_sandbox`. Computed lazily at most once per bundle instance when not pre-supplied.
     */
    val effectiveCodeSha256: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        codeSha256?.trim()?.takeIf { it.isNotEmpty() }
            ?: PluginBundleDigest.compute(
                scriptCode = entryCode,
                entryModulePath = entryModulePath,
                packageModules = packageModules,
            )
    }
}

/**
 * Length-framed SHA-256 digest over a single-file script or multi-file package bundle so distinct
 * module maps or entry paths never collide in the sandbox bundle cache.
 */
internal object PluginBundleDigest {

    fun compute(
        scriptCode: String,
        entryModulePath: String?,
        packageModules: Map<String, String>,
    ): String {
        val md = MessageDigest.getInstance("SHA-256")
        val lenBuf = ByteBuffer.allocate(4)

        fun updateFramed(text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            lenBuf.clear()
            lenBuf.putInt(bytes.size)
            md.update(lenBuf.array())
            md.update(bytes)
        }

        updateFramed(entryModulePath.orEmpty())
        if (packageModules.isEmpty()) {
            md.update(0.toByte())
            updateFramed(scriptCode)
        } else {
            md.update(1.toByte())
            lenBuf.clear()
            lenBuf.putInt(packageModules.size)
            md.update(lenBuf.array())
            for (key in packageModules.keys.sorted()) {
                updateFramed(key)
                updateFramed(packageModules.getValue(key))
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
