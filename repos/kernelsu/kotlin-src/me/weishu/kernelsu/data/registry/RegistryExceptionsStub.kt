// STUB (not upstream code). RegistryUrls.kt throws RegistryFormatException, which RegistryParser.kt declares
// (lines 11-14 at github:tiann/KernelSU@fdd2012b); RegistryParser.kt itself needs kotlinx.serialization.
// The two declarations are copied verbatim. RegistryUrls is never executed by the tests (they enqueue
// downloads without an ExpectedFile, so DownloadManager.enqueue skips the URL allowlist check).
package me.weishu.kernelsu.data.registry

open class RegistryException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The document is not valid JSON or violates the protocol. */
class RegistryFormatException(message: String, cause: Throwable? = null) : RegistryException(message, cause)
