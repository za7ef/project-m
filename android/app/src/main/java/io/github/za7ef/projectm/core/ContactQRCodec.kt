package io.github.za7ef.projectm.core

import java.security.MessageDigest

/** 1.9.17: projectm://add?u=<handle>&f=<fingerprint>. Fingerprint = base64url(SHA-256(public identity blob)[0..16]). Same as iOS. */
object ContactQRCodec {
    fun fingerprint(identityBlob: ByteArray): String =
        android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(identityBlob).copyOf(16),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)

    fun link(username: String, identityBlob: ByteArray) = "projectm://add?u=$username&f=${fingerprint(identityBlob)}"

    fun parse(text: String): Pair<String, String?>? {
        val uri = runCatching { android.net.Uri.parse(text.trim()) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() != "projectm" || uri.host?.lowercase() != "add") return null
        val u = uri.getQueryParameter("u")?.lowercase() ?: return null
        if (!Regex("^[a-z0-9_]{3,24}$").matches(u)) return null
        return u to uri.getQueryParameter("f")
    }
}
