package moe.ouom.neriplayer.ui.viewmodel.tab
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
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.viewmodel.tab/ExploreRecognitionState
 * Created: 2026-10-16
 */

import moe.ouom.neriplayer.data.model.SongItem

/**
 * 听歌识曲阶段状态。录音 / 指纹 / 匹配三个子阶段由 :platform 内部一次挂起调用完成，
 * UI 层只区分"进行中"与"已结束"；子阶段进度走 NPLogger 定位。
 */
enum class RecognitionPhase { Idle, Recording, Done }

/**
 * 识曲状态。
 *
 * 与 [ExploreUiState] 的 search* 字段刻意分离：搜索结果区由外部 hoist 的
 * `searchQuery` 防抖驱动，LaunchedEffect 会周期性调用 vm.search(...) 覆盖 searchItems。
 * 把识曲结果塞进 searchItems 会被这条链路冲掉；两种交互共用一条渲染管线不成立。
 */
data class ExploreRecognitionState(
    val phase: RecognitionPhase = RecognitionPhase.Idle,
    val error: String? = null,
    val songs: List<SongItem> = emptyList(),
    /** 只有用户点下方状态条的“查看”才打开结果弹层，识别完成不自动弹 */
    val resultSheetVisible: Boolean = false,
) {
    /** 进行中：禁用重复触发，并把麦克风图标换成进度指示 */
    val inProgress: Boolean
        get() = phase == RecognitionPhase.Recording

    /** 结果弹层仅在识别结束且用户主动点开时显示；识别结束本身只更新下方状态条 */
    val resultSheetOpen: Boolean
        get() = phase == RecognitionPhase.Done && resultSheetVisible
}
