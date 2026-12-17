package moe.ouom.neriplayer.navigation

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import moe.ouom.neriplayer.R as AppR

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.navigation/Destinations
 * Created: 2025/8/8
 */

sealed class Destinations(val route: String, val labelResId: Int) {
    // TAB
    data object Home : Destinations("home", AppR.string.nav_home)
    data object Explore : Destinations("explore", AppR.string.nav_explore)
    data object Library : Destinations("library", AppR.string.nav_library)
    data object Settings : Destinations("settings", AppR.string.nav_settings)
    data object Albums : Destinations("albums", AppR.string.nav_albums)
    data object Files : Destinations("files", AppR.string.nav_files)
    data object Notes : Destinations("notes", AppR.string.nav_notes)
    data object Her : Destinations("her", AppR.string.nav_her)

    // 相册多选操作栏（复用 CleanFloatingTabBar）
    data object PrologueAction0 : Destinations("prologue_action_0", AppR.string.prologue_action_delete)
    data object PrologueAction1 : Destinations("prologue_action_1", AppR.string.prologue_action_compress)
    data object PrologueAction2 : Destinations("prologue_action_2", AppR.string.prologue_action_share)
    data object PrologueAction3 : Destinations("prologue_action_3", AppR.string.prologue_action_new_album)
    data object PrologueAction4 : Destinations("prologue_action_4", AppR.string.prologue_action_move)
    data object PrologueAction5 : Destinations("prologue_action_5", AppR.string.prologue_action_export)
    data object PrologueViewer0 : Destinations("prologue_viewer_0", AppR.string.prologue_viewer_send)
    data object PrologueViewer1 : Destinations("prologue_viewer_1", AppR.string.prologue_viewer_edit)
    data object PrologueViewer2 : Destinations("prologue_viewer_2", AppR.string.prologue_viewer_fav)
    data object PrologueViewer3 : Destinations("prologue_viewer_3", AppR.string.prologue_viewer_delete)
    data object PrologueViewer4 : Destinations("prologue_viewer_4", AppR.string.prologue_viewer_more)
    data object PrologueEditor0 : Destinations("prologue_editor_0", AppR.string.prologue_editor_cancel)
    data object PrologueEditor1 : Destinations("prologue_editor_1", AppR.string.prologue_editor_undo)
    data object PrologueEditor2 : Destinations("prologue_editor_2", AppR.string.prologue_editor_draw)
    data object PrologueEditor3 : Destinations("prologue_editor_3", AppR.string.prologue_editor_text)
    data object PrologueEditor4 : Destinations("prologue_editor_4", AppR.string.prologue_editor_rotate)
    data object PrologueEditor5 : Destinations("prologue_editor_5", AppR.string.prologue_editor_flip_h)
    data object PrologueEditor6 : Destinations("prologue_editor_6", AppR.string.prologue_editor_flip_v)
    data object PrologueEditor7 : Destinations("prologue_editor_7", AppR.string.prologue_editor_save)

    object Recent {
        const val ROUTE = "recent"
        val route: String
            get() = ROUTE
    }

    object PlaybackStats {
        const val ROUTE = "playback_stats"
        val route: String
            get() = ROUTE
    }

    // DEBUG
    data object Debug : Destinations("debug", AppR.string.nav_debug)
    data object DebugListenTogether : Destinations("debug/listen_together", moe.ouom.neriplayer.common.R.string.listen_together_title)
    data object DebugUsbExclusive : Destinations("debug/usb_exclusive", AppR.string.debug_usb_exclusive_title)
    data object DebugYouTube : Destinations("debug/youtube", moe.ouom.neriplayer.common.R.string.common_youtube)
    data object DebugBili : Destinations("debug/bili", AppR.string.debug_bili_api)
    data object DebugNetease : Destinations("debug/netease", AppR.string.debug_netease_api)
    data object DebugSearch : Destinations("debug/search", AppR.string.debug_search_api)
    data object DebugLogsList : Destinations("debug_logs_list", AppR.string.log_list)
    data object DebugCrashLogsList : Destinations("debug_crash_logs_list", AppR.string.log_list)

    // 网易云歌单详情路由
    data object PlaylistDetail : Destinations("playlist_detail/{playlistJson}", moe.ouom.neriplayer.common.R.string.playlist_detail)

    // 网易云专辑详情路由
    data object NeteaseAlbumDetail : Destinations("netease_album_detail/{playlistJson}", moe.ouom.neriplayer.common.R.string.common_album_detail)

    // 网易云歌手详情路由
    data object NeteaseArtistDetail : Destinations("netease_artist_detail/{artistJson}", moe.ouom.neriplayer.common.R.string.artist_detail)

    // B 站收藏夹详情路由
    data object BiliPlaylistDetail : Destinations("bili_playlist_detail/{playlistJson}", moe.ouom.neriplayer.common.R.string.playlist_detail)

    // B 站 UP 主详情路由
    data object BiliUploaderDetail : Destinations("bili_uploader_detail/{uploaderJson}", moe.ouom.neriplayer.common.R.string.bili_uploader_detail)

    // YouTube Music 创作者详情路由
    data object YouTubeMusicCreatorDetail : Destinations("youtube_music_creator_detail/{creatorJson}", moe.ouom.neriplayer.common.R.string.artist_detail)

    // YouTube Music 播放列表或专辑详情路由
    data object YouTubeMusicPlaylistDetail : Destinations("youtube_music_playlist_detail/{playlistJson}", moe.ouom.neriplayer.common.R.string.playlist_detail)

    // 本地歌单详情路由
    data object LocalPlaylistDetail : Destinations("local_playlist_detail/{playlistId}", moe.ouom.neriplayer.common.R.string.playlist_local_detail)

    // 下载管理器路由
    data object DownloadManager : Destinations("download_manager", moe.ouom.neriplayer.common.R.string.download_manager)

    // 下载进度路由
    data object DownloadProgress : Destinations("download_progress", moe.ouom.neriplayer.common.R.string.download_progress)

    data object DebugLogViewer : Destinations("debug_log_viewer/{filePath}", AppR.string.log_view) {
        fun createRoute(filePath: String): String {
            val encodedPath = URLEncoder.encode(filePath, StandardCharsets.UTF_8.name())
            return "debug_log_viewer/$encodedPath"
        }
    }
}
