package com.m3u.data.repository.playlist

import dev.oxyroid.parser.m3u.M3UPlaylistParser
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.zip.CRC32
import java.util.zip.ZipFile
import okio.buffer
import okio.source

internal object IptvConfig {
    const val FAVORITES = "favorites.txt"
    const val ARCHIVE = "iptv-v1.zip"
    private const val ENDPOINT = "http://192.168.50.11:47863/$ARCHIVE"
    private const val MAX_BYTES = 2L * 1024 * 1024

    fun download(to: File) {
        val connection = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 4000
            connection.readTimeout = 8000
            if (connection.responseCode != HttpURLConnection.HTTP_OK)
                throw IOException("Playlist server returned HTTP ${connection.responseCode}")
            to.writeBytes(readBounded(connection.inputStream))
        } finally {
            connection.disconnect()
        }
    }

    private fun readBounded(input: InputStream): ByteArray = input.source().buffer().use {
        require(!it.request(MAX_BYTES + 1)) { "IPTV configuration exceeds size limit" }
        it.readByteArray()
    }

    fun read(zip: ZipFile, name: String): ByteArray {
        val entry = requireNotNull(zip.getEntry(name)) { "Missing IPTV file: $name" }
        val bytes = readBounded(zip.getInputStream(entry))
        require(CRC32().apply { update(bytes) }.value == entry.crc) { "Damaged IPTV file: $name" }
        return bytes
    }

    fun validate(zip: ZipFile) {
        require(zip.size() == IptvQuality.entries.size + 1) { "Unexpected IPTV configuration files" }
        val favorites = favoriteTitles(read(zip, FAVORITES))
        require(favorites.distinctBy { it.lowercase() }.size == favorites.size) {
            "Duplicate IPTV favorite names"
        }
        for (quality in IptvQuality.entries) {
            val bytes = read(zip, quality.assetName)
            require(bytes.inputStream().bufferedReader().use { it.readLine() }?.startsWith("#EXTM3U") == true) {
                "Missing M3U header in ${quality.assetName}"
            }
            val channels = M3UPlaylistParser.parse(bytes.inputStream()).toList()
            require(channels.any { !isRadio(it.title, it.group) } &&
                channels.all { it.title.isNotBlank() && URI.create(it.url).isAbsolute } &&
                channels.map { it.url }.distinct().size == channels.size) {
                "Invalid channel list: ${quality.assetName}"
            }

        }
    }

    fun favoriteTitles(bytes: ByteArray) = bytes.decodeToString(throwOnInvalidSequence = true)
        .lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
}

internal fun isRadio(title: String, category: String) =
    category.contains("广播") || title.contains("广播") || category.trim().equals("radio", ignoreCase = true)
