package moe.ouom.neriplayer.data.model.settings.appearance

/**
 * Whole-app visual language. Material You has been removed: [Clean] (neutral surfaces, continuous
 * corners and glass chrome) is the only style the app ships. [Material] stays in the enum so old
 * persisted values and source references keep compiling; every storage lookup resolves to [Clean].
 */
enum class UiStyle(val storageValue: String) {
    Material("material"),
    Clean("clean");

    companion object {
        const val DEFAULT_STORAGE_VALUE = "clean"

        /** 旧安装可能存过 "material" 或未知值，一律回到简洁风格 */
        fun fromStorage(value: String?): UiStyle = Clean
    }
}
