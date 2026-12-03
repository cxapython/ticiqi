// SPDX-License-Identifier: GPL-3.0-or-later
package com.wltechblog.teleprompter

internal enum class BeautyCameraRoute {
    DIRECT, GPU, M3;

    companion object {
        fun select(settings: BeautySettings, editing: Boolean, beautyEnabled: Boolean,
                   allowBeauty: Boolean, preferM3: Boolean): BeautyCameraRoute = when {
            !beautyEnabled || !allowBeauty || (!editing && !settings.enabled) -> DIRECT
            preferM3 -> M3
            else -> GPU
        }
    }
}
