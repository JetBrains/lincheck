// Compile-only stub of com.google.ai.edge.gallery.data.HuggingFaceUrls (upstream data/HuggingFaceUrl.kt, which needs
// androidx.core.net.toUri). Only buildAuthorizationHeaderValue() in DownloadSlowConnectionDetector.kt calls it,
// and no test calls that function.
package com.google.ai.edge.gallery.data

object HuggingFaceUrls {
  fun isHuggingFaceUrl(url: String): Boolean = throw UnsupportedOperationException("stub")
}
