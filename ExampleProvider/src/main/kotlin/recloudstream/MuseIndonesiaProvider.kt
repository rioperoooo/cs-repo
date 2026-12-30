package recloudstream

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabExtractor
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.stream.StreamInfo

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

    private val pageCache = mutableMapOf<String, Page?>()
    private var cachedTabs: List<ListLinkHandler>? = null

    private suspend fun tabExtractor(part: String): ChannelTabExtractor? {
        val tabs = cachedTabs ?: run {
            val channel = service.getChannelExtractor(channelUrl)
            channel.fetchPage()
            channel.tabs.also { cachedTabs = it }
        }
        val tab = tabs.firstOrNull { it.url.contains("/$part") } ?: return null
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
            null
        } ?: return newHomePageResponse(emptyList(), false)

        val pageData = try {
            extractor.fetchPage()
            if (page == 1) {
                extractor.initialPage.also { pageCache[key] = it.nextPage }
            } else {
                val next = pageCache[key] ?: return newHomePageResponse(emptyList(), false)
                extractor.getPage(next).also { pageCache[key] = it.nextPage }
            }
        } catch (e: Exception) {
            return newHomePageResponse(emptyList(), false)
        }

        val results = pageData.items.map { it.toSearchResponse() }

        return newHomePageResponse(
            listOf(HomePageList(request.name, results, true)),
            pageData.hasNextPage()
        )
    }

    // Pencarian hanya di video channel ini: pindai sampai 10 halaman lalu saring judulnya.
    override suspend fun search(query: String, page: Int): SearchResponseList {
        if (page > 1) return newSearchResponseList(emptyList(), false)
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
                    .map { it.toSearchResponse() }
            )
            if (!current.hasNextPage() || loaded >= 10) break
            current = extractor.getPage(current.nextPage)
            loaded++
        }
        return newSearchResponseList(results, false)
    }

    private fun InfoItem.toSearchResponse(): SearchResponse {
        return newMovieSearchResponse(
            name ?: "Unknown",
            url ?: "",
            TvType.Others
        ) {
            posterUrl = thumbnails.lastOrNull()?.url
        }
    }

    override suspend fun load(url: String): LoadResponse {
        return when (getUrlType(url)) {
            UrlType.Video -> loadVideo(url)
            UrlType.Playlist -> loadPlaylist(url)
            UrlType.Unknown -> throw RuntimeException("Unsupported YouTube URL")
        }
    }

    private enum class UrlType { Video, Playlist, Unknown }

    private fun getUrlType(url: String): UrlType {
        return when {
            url.contains("/playlist?list=") -> UrlType.Playlist
            url.contains("/watch?v=") || url.contains("youtu.be/") -> UrlType.Video
            else -> UrlType.Unknown
        }
    }

    private suspend fun loadVideo(url: String): LoadResponse {
        val extractor = service.getStreamExtractor(url)
        extractor.fetchPage()

        val info = StreamInfo.getInfo(extractor)

        return newMovieLoadResponse(
            info.name,
            url,
            if (info.streamType?.name?.contains("LIVE") == true)
                TvType.Live else TvType.Others,
            url
        ) {
            plot = info.description.content.toString()
            posterUrl = info.thumbnails.lastOrNull()?.url
            duration = info.duration.toInt()

            info.uploaderName?.takeIf { it.isNotBlank() }?.let { uploader ->
                actors = listOf(
                    ActorData(
                        Actor(
                            uploader,
                            info.uploaderAvatars.lastOrNull()?.url ?: ""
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

        val playlistName = extractor.name
        val playlistDescription = extractor.description.content.toString()
        val playlistThumbnail = extractor.thumbnails.lastOrNull()?.url
        val uploaderName = extractor.uploaderName

        val episodes = mutableListOf<Episode>()

        var page = extractor.getInitialPage()
        episodes.addAll(page.items.map { item ->
            newEpisode(item.url) {
                name = item.name
                posterUrl = item.thumbnails.lastOrNull()?.url
            }
        })

        var pagesLoaded = 1
        val maxPagesToLoad = 5

        while (page.hasNextPage() && pagesLoaded < maxPagesToLoad) {
            page = extractor.getPage(page.nextPage)
            episodes.addAll(page.items.map { item ->
                newEpisode(item.url) {
                    name = item.name
                    posterUrl = item.thumbnails.lastOrNull()?.url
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
                            extractor.uploaderAvatars.lastOrNull()?.url ?: ""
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
