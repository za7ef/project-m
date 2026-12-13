// Copyright © 2026 za7ef
// Looks for the newest Android release on GitHub (tags start with "android-v"; titles look like
// "Project M Android 1.0 (Build 1)"). Sends nothing about the account.
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(val version: String, val build: Int, val notes: String, val url: String)

object UpdateChecker {
    const val REPO = "za7ef/project-m"
    const val DEVELOPER_URL = "https://github.com/za7ef"
    private val RE = Regex("""([0-9]+(\.[0-9]+)*) \(Build ([0-9]+)\)""")

    fun parse(title: String): Pair<String, Int>? = RE.find(title)?.let { it.groupValues[1] to it.groupValues[3].toInt() }

    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL("https://api.github.com/repos/$REPO/releases?per_page=30").openConnection() as HttpURLConnection
            c.setRequestProperty("accept", "application/vnd.github+json")
            c.connectTimeout = 15_000; c.readTimeout = 15_000
            try {
                if (c.responseCode != 200) return@runCatching null
                val arr = Json.parseToJsonElement(c.inputStream.readBytes().decodeToString()).jsonArray
                val r = arr.map { it.jsonObject }.firstOrNull {
                    it["tag_name"]?.jsonPrimitive?.contentOrNull?.startsWith("android-v") == true &&
                        it["draft"]?.jsonPrimitive?.booleanOrNull != true
                } ?: return@runCatching null
                val (v, b) = parse(r["name"]?.jsonPrimitive?.contentOrNull ?: "") ?: return@runCatching null
                if (b <= BuildConfig.VERSION_CODE) return@runCatching null
                UpdateInfo(v, b, r["body"]?.jsonPrimitive?.contentOrNull ?: "", r["html_url"]!!.jsonPrimitive.content)
            } finally { c.disconnect() }
        }.getOrNull()
    }
}
