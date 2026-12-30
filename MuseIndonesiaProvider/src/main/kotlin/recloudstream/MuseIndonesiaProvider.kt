package recloudstream

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabExtractor
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.util.concurrent.ConcurrentHashMap

class MuseIndonesiaProvider : MainAPI() {
    override var mainUrl = "https://www.youtube.com"
    override var name = "Muse Indonesia"
    override var lang = "id"
    override val hasMainPage = true
    override val supportedTypes = setOf(
        TvType.Others,
        TvType.Live,
        TvType.TvSeries
    )

    private val service = ServiceList.YouTube
    private val channelUrl = "https://www.youtube.com/@museindonesia"

    override val mainPage = mainPageOf(
        "videos" to "Video Terbaru",
        "playlists" to "Playlist"
    )

    private val pageCache = ConcurrentHashMap<String, Page>()

    @Volatile
    private var cachedTabs: List<ListLinkHandler>? = null

    private fun tabExtractor(part: String): ChannelTabExtractor? {
        val tabs = cachedTabs ?: run {
            val channel = service.getChannelExtractor(channelUrl)
            channel.fetchPage()
            channel.tabs.also { cachedTabs = it }
        }
        val tab = tabs.firstOrNull { it.url?.contains("/$part") == true } ?: return null
        return service.getChannelTabExtractor(tab)
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val key = request.data
        if (page == 1) pageCache.remove(key)

        val extractor = try {
            tabExtractor(key)
        } catch (e: Exception) {
            cachedTabs = null
            null
        } ?: return newHomePageResponse(emptyList(), false)

        val pageData = try {
            if (page == 1) {
                extractor.fetchPage()
                extractor.initialPage.also {
                    val next = it.nextPage
                    if (next != null) pageCache[key] = next else pageCache.remove(key)
                }
            } else {
                val next = pageCache[key] ?: return newHomePageResponse(emptyList(), false)
                extractor.getPage(next).also {
                    val nextPage = it.nextPage
                    if (nextPage != null) pageCache[key] = nextPage else pageCache.remove(key)
                }
            }
        } catch (e: Exception) {
            return newHomePageResponse(emptyList(), false)
        }

        val results = pageData.items.mapNotNull { it.toSearchResponse() }

        return newHomePageResponse(
            listOf(HomePageList(request.name, results, true)),
            pageData.hasNextPage()
        )
    }

    // Pencarian hanya di video channel ini: pindai sampai 10 halaman lalu saring judulnya.
    override suspend fun search(query: String, page: Int): SearchResponseList {
        if (page > 1 || query.isBlank()) return newSearchResponseList(emptyList(), false)

        return try {
            val extractor = tabExtractor("videos")
                ?: return newSearchResponseList(emptyList(), false)
            extractor.fetchPage()

            val results = mutableListOf<SearchResponse>()
            var current = extractor.initialPage
            var loaded = 1

            while (true) {
                results.addAll(
                    current.items
                        .filter { it.name?.contains(query, ignoreCase = true) == true }
                        .mapNotNull { it.toSearchResponse() }
                )
                if (!current.hasNextPage() || loaded >= 10) break
                val next = current.nextPage ?: break
                current = extractor.getPage(next)
                loaded++
            }
            newSearchResponseList(results, false)
        } catch (e: Exception) {
            newSearchResponseList(emptyList(), false)
        }
    }

    private fun InfoItem.toSearchResponse(): SearchResponse? {
        val itemUrl = url?.takeIf { it.isNotBlank() } ?: return null
        val itemName = name ?: "Unknown"
        val poster = thumbnails?.lastOrNull()?.url

        return if (this is PlaylistInfoItem) {
            newTvSeriesSearchResponse(itemName, itemUrl, TvType.TvSeries) {
                posterUrl = poster
            }
        } else {
            newMovieSearchResponse(itemName, itemUrl, TvType.Others) {
                posterUrl = poster
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        return when (getUrlType(url)) {
            UrlType.Video -> loadVideo(url)
            UrlType.Playlist -> loadPlaylist(url)
            UrlType.Unknown -> throw RuntimeException("Unsupported YouTube URL: $url")
        }
    }

    private enum class UrlType { Video, Playlist, Unknown }

    private fun getUrlType(url: String): UrlType {
        return when {
            url.contains("/playlist?list=") -> UrlType.Playlist
            url.contains("/watch?v=") ||
                url.contains("youtu.be/") ||
                url.contains("/shorts/") -> UrlType.Video
            else -> UrlType.Unknown
        }
    }

    private suspend fun loadVideo(url: String): LoadResponse {
        val extractor = service.getStreamExtractor(url)
        extractor.fetchPage()

        val info = StreamInfo.getInfo(extractor)

        return newMovieLoadResponse(
            info.name ?: "Unknown",
            url,
            if (info.streamType?.name?.contains("LIVE") == true)
                TvType.Live else TvType.Others,
            url
        ) {
            plot = info.description?.content ?: ""
            posterUrl = info.thumbnails?.lastOrNull()?.url
            duration = (info.duration / 60).toInt().takeIf { it > 0 }

            info.uploaderName?.takeIf { it.isNotBlank() }?.let { uploader ->
                actors = listOf(
                    ActorData(
                        Actor(
                            uploader,
                            info.uploaderAvatars?.lastOrNull()?.url ?: ""
                        )
                    )
                )
            }

            tags = info.tags?.take(5)?.toList()
        }
    }

    private suspend fun loadPlaylist(url: String): LoadResponse {
        val extractor = service.getPlaylistExtractor(url)
        extractor.fetchPage()

        val playlistName = extractor.name ?: "Playlist"
        val playlistDescription = extractor.description?.content ?: ""
        val playlistThumbnail = extractor.thumbnails?.lastOrNull()?.url
        val uploaderName = extractor.uploaderName ?: ""

        val episodes = mutableListOf<Episode>()

        var page = extractor.initialPage
        episodes.addAll(page.items.mapNotNull { item ->
            val itemUrl = item.url?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            newEpisode(itemUrl) {
                name = item.name
                posterUrl = item.thumbnails?.lastOrNull()?.url
            }
        })

        var pagesLoaded = 1
        val maxPagesToLoad = 5

        while (page.hasNextPage() && pagesLoaded < maxPagesToLoad) {
            val next = page.nextPage ?: break
            page = extractor.getPage(next)
            episodes.addAll(page.items.mapNotNull { item ->
                val itemUrl = item.url?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                newEpisode(itemUrl) {
                    name = item.name
                    posterUrl = item.thumbnails?.lastOrNull()?.url
                }
            })
            pagesLoaded++
        }

        return newTvSeriesLoadResponse(
            playlistName,
            url,
            TvType.TvSeries,
            episodes
        ) {
            plot = playlistDescription
            posterUrl = playlistThumbnail
            tags = if (uploaderName.isNotBlank()) listOf("Channel: $uploaderName") else listOf("Playlist")
            if (uploaderName.isNotBlank()) {
                actors = listOf(
                    ActorData(
                        Actor(
                            uploaderName,
                            extractor.uploaderAvatars?.lastOrNull()?.url ?: ""
                        )
                    )
                )
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val url = if (data.startsWith("http")) data else "https://youtube.com/watch?v=$data"
        return loadExtractor(url, subtitleCallback, callback)
    }
}
