package com.ahnafatef10.streamsniffer.core

enum class Protection { NONE, AES128, DRM }

/** Reads manifest text and tells ordinary HLS encryption apart from DRM. Never touches keys. */
object ProtectionCheck {

    fun inspect(manifest: String): Protection {
        val text = manifest.trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        return when {
            text.startsWith("#EXTM3U") -> hls(text)
            text.contains("<MPD") ->
                if (Regex("<([A-Za-z0-9]+:)?ContentProtection[\\s/>]").containsMatchIn(text)) Protection.DRM
                else Protection.NONE
            else -> Protection.NONE
        }
    }

    private fun hls(text: String): Protection {
        var result = Protection.NONE
        for (line in text.lineSequence().map { it.trim() }) {
            if (!line.startsWith("#EXT-X-KEY") && !line.startsWith("#EXT-X-SESSION-KEY")) continue
            val method = Regex("METHOD=([A-Z0-9-]+)").find(line)?.groupValues?.get(1) ?: continue
            val format = Regex("KEYFORMAT=\"([^\"]*)\"").find(line)?.groupValues?.get(1)?.lowercase()
            val drmKey = (format != null && format != "identity") || line.contains("skd://")
            if (method.startsWith("SAMPLE-AES") || (method != "NONE" && drmKey)) return Protection.DRM
            if (method == "AES-128") result = Protection.AES128
        }
        return result
    }

    /** First quality playlist of an HLS master (keys are usually listed there, not in the master). */
    fun firstVariant(master: String): String? {
        val lines = master.lines().map { it.trim() }
        val i = lines.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF") }
        if (i < 0) return null
        return lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
    }
}