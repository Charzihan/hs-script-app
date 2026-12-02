package club.xiaojiawei.hsscript.enums

import club.xiaojiawei.hsscript.platform.OS

/**
 * 鼠标控制模式
 * @author 肖嘉威
 * @date 2025/3/4 20:09
 */
enum class MouseControlModeEnum(val code: Int, val comment: String) {

    MESSAGE(0, "不真实控制鼠标"),

    EVENT(1, "真实控制鼠标"),

    DRIVE(2, "通过驱动真实控制鼠标"),

    ;


    companion object {
        private val fallback: MouseControlModeEnum
            get() = if (OS.isMac) EVENT else MESSAGE

        fun fromString(tagEnumName: String?): MouseControlModeEnum {
            if (tagEnumName.isNullOrBlank()) return fallback
            return try {
                MouseControlModeEnum.valueOf(tagEnumName.uppercase())
            } catch (_: IllegalArgumentException) {
                fallback
            }
        }
    }

}