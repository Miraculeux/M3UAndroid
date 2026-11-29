package com.m3u.data.repository.playlist

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.m3u.core.foundation.architecture.preferences.Settings
import com.m3u.data.database.model.Channel
import com.m3u.data.repository.channel.ChannelRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class IptvChannelList(val channels: List<Channel>, val favoriteTitles: List<String>) {
    val television get() = channels.filterNot { isRadio(it.title, it.category) }
}

interface BundledIptvRepository {
    suspend fun load(quality: IptvQuality, update: Boolean = false): IptvChannelList
    suspend fun getQuality(): IptvQuality
    suspend fun setQuality(value: IptvQuality)
    suspend fun getLastChannelTitle(): String?
    suspend fun setLastChannelTitle(value: String)
}

internal class BundledIptvRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playlistRepository: PlaylistRepository,
    private val channelRepository: ChannelRepository,
    private val settings: Settings,
) : BundledIptvRepository {
    private val loadMutex = Mutex()
    private val prefer4kKey = booleanPreferencesKey("tv_iptv_prefer_4k")
    private val qualityKey = stringPreferencesKey("tv_iptv_quality")
    private val lastChannelKey = stringPreferencesKey("tv_iptv_last_channel_title")

    override suspend fun getQuality(): IptvQuality {
        val preferences = settings.data.first()
        return IptvQuality.fromPreference(preferences[qualityKey], preferences[prefer4kKey] ?: false)
    }

    override suspend fun setQuality(value: IptvQuality) {
        settings.edit {
            it[qualityKey] = value.preferenceValue
            it.remove(prefer4kKey)
        }
    }

    override suspend fun getLastChannelTitle(): String? = settings.data.first()[lastChannelKey]

    override suspend fun setLastChannelTitle(value: String) {
        settings.edit { it[lastChannelKey] = value }
    }

    override suspend fun load(quality: IptvQuality, update: Boolean): IptvChannelList = withContext(Dispatchers.IO) {
        loadMutex.withLock {
            val saved = File(context.filesDir, IptvConfig.ARCHIVE)
            val staging = if (update) File.createTempFile("iptv-", ".zip", context.filesDir) else null
            try {
                if (staging != null) IptvConfig.download(staging)
                val archive = staging ?: saved.takeIf { it.exists() }
                val result = archive?.let { ZipFile(it).use { zip ->
                    if (update) IptvConfig.validate(zip)
                    importChannels(quality) { name -> IptvConfig.read(zip, name) }
                } } ?: importChannels(quality) { name -> context.assets.open(name).use { it.readBytes() } }
                if (staging != null && !staging.renameTo(saved)) throw IOException("Cannot save IPTV update")
                result
            } finally {
                staging?.delete()
            }
        }
    }

    private suspend fun importChannels(quality: IptvQuality, read: (String) -> ByteArray): IptvChannelList {
        val favorites = IptvConfig.favoriteTitles(read(IptvConfig.FAVORITES))
        val file = File(context.filesDir, "bundled-iptv.m3u")
        file.writeBytes(read(quality.assetName))
        val url = Uri.fromFile(file).toString()
        playlistRepository.m3uOrThrow(title = "IPTV", url = url)
        val channelsByUrl = channelRepository.getByPlaylistUrl(url).associateBy(Channel::url)
        // Database IDs can survive imports; channel numbers follow the configured file instead.
        val channels = file.useLines { lines ->
            lines.map(String::trim)
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .map { checkNotNull(channelsByUrl[it]) { "An IPTV channel was not imported: $it" } }
                .toList()
        }
        return IptvChannelList(channels, favorites)
    }
}
