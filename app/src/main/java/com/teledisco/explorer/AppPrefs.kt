package com.teledisco.explorer

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import java.security.MessageDigest

enum class AccentPreset(val label: String, val darkHex: Long, val lightHex: Long) {
    TELEGRAM_BLUE("Azul TeleDrive", 0xFF5CA4E6, 0xFF2A85D6),
    MINT_CYAN("Ciano Menta", 0xFF3FD9C4, 0xFF009B8A),
    INDIGO("Índigo", 0xFF8C9EFF, 0xFF4F60E6),
    EMERALD("Esmeralda", 0xFF4CD489, 0xFF1F9D59),
    AMBER("Âmbar", 0xFFF2AE49, 0xFFC77700),
    CORAL("Coral", 0xFFF07178, 0xFFC9444B),
}

enum class ListDensity(val label: String) {
    COMPACT("Compacta"),
    NORMAL("Padrão"),
    COMFORTABLE("Confortável"),
}

enum class ThumbSizePreset(val label: String, val gridMinDp: Int, val galleryCols: Int, val listDp: Int) {
    SMALL("Pequeno", 96, 4, 38),
    MEDIUM("Médio", 116, 3, 44),
    LARGE("Grande", 150, 2, 54),
}

enum class StartTabOption(val label: String, val tab: Tab, val openRecent: Boolean = false) {
    FILES("Arquivos", Tab.FILES),
    RECENT("Recentes", Tab.FILES, openRecent = true),
    GALLERY("Galeria", Tab.GALLERY),
    DASHBOARD("Dashboard", Tab.DASHBOARD),
}

enum class FileTypeFilter(val label: String) {
    ALL("Tudo"),
    IMAGES("Fotos"),
    VIDEOS("Vídeos"),
    AUDIO("Áudios"),
    DOCS("Documentos"),
    FOLDERS("Pastas"),
}

data class UserPrefsState(
    val themeMode: Int = 0,
    val accentPreset: AccentPreset = AccentPreset.TELEGRAM_BLUE,
    val listDensity: ListDensity = ListDensity.NORMAL,
    val thumbSize: ThumbSizePreset = ThumbSizePreset.MEDIUM,
    val defaultSort: SortMode = SortMode.NAME,
    val defaultGrid: Boolean = false,
    val startTab: StartTabOption = StartTabOption.FILES,
    val animationsEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val hideSecondaryInfo: Boolean = false,
    val maxConcurrentUploads: Int = 7,
    val maxConcurrentDownloads: Int = 1,
    val speedLimitKbps: Int = 0,
    val trashRetentionDays: Int = 30,
    val backgroundIndexingEnabled: Boolean = true,
    val remoteAvailabilityCheckEnabled: Boolean = true,
    val pinHash: String? = null,
    val biometricEnabled: Boolean = false,
    val showHiddenFiles: Boolean = false,
    val favoritePaths: Set<String> = emptySet(),
    val folderShortcuts: Set<String> = emptySet(),
    val favoriteAlbums: Set<String> = emptySet(),
    val hiddenPaths: Set<String> = emptySet(),
) {
    val hasAppLock: Boolean get() = !pinHash.isNullOrBlank() || biometricEnabled
}

object AppPrefsStore {
    private val prefs by lazy { App.instance.getSharedPreferences("prefs", Context.MODE_PRIVATE) }

    val state = MutableStateFlow(load())

    fun load(): UserPrefsState {
        val p = prefs
        val accent = AccentPreset.entries.firstOrNull { it.name == p.getString("accent_preset", "") }
            ?: AccentPreset.TELEGRAM_BLUE
        val density = ListDensity.entries.firstOrNull { it.name == p.getString("list_density", "") }
            ?: ListDensity.NORMAL
        val thumb = ThumbSizePreset.entries.firstOrNull { it.name == p.getString("thumb_size", "") }
            ?: ThumbSizePreset.MEDIUM
        val sort = SortMode.entries.firstOrNull { it.name == p.getString("default_sort", "") }
            ?: SortMode.NAME
        val start = StartTabOption.entries.firstOrNull { it.name == p.getString("start_tab", "") }
            ?: StartTabOption.FILES

        return UserPrefsState(
            themeMode = p.getInt("theme", 0),
            accentPreset = accent,
            listDensity = density,
            thumbSize = thumb,
            defaultSort = sort,
            defaultGrid = p.getBoolean("default_grid", false),
            startTab = start,
            animationsEnabled = p.getBoolean("animations_enabled", true),
            hapticsEnabled = p.getBoolean("haptics_enabled", true),
            hideSecondaryInfo = p.getBoolean("hide_secondary_info", false),
            maxConcurrentUploads = p.getInt("max_concurrent_uploads", 7).coerceIn(1, 7),
            maxConcurrentDownloads = p.getInt("max_concurrent_downloads", 1).coerceIn(1, 3),
            speedLimitKbps = p.getInt("speed_limit_kbps", 0).coerceAtLeast(0),
            trashRetentionDays = p.getInt("trash_retention_days", 30).coerceIn(1, 365),
            backgroundIndexingEnabled = p.getBoolean("bg_indexing", true),
            remoteAvailabilityCheckEnabled = p.getBoolean("remote_avail_check", true),
            pinHash = p.getString("pin_hash", null)?.takeIf { it.isNotBlank() },
            biometricEnabled = p.getBoolean("biometric_enabled", false),
            showHiddenFiles = p.getBoolean("show_hidden", false),
            favoritePaths = p.getStringSet("favorite_paths", emptySet()).orEmpty().toSet(),
            folderShortcuts = p.getStringSet("folder_shortcuts", emptySet()).orEmpty().toSet(),
            favoriteAlbums = p.getStringSet("favorite_albums", emptySet()).orEmpty().toSet(),
            hiddenPaths = p.getStringSet("hidden_paths", emptySet()).orEmpty().toSet(),
        )
    }

    fun update(transform: (UserPrefsState) -> UserPrefsState) {
        val next = transform(state.value)
        state.value = next
        prefs.edit()
            .putInt("theme", next.themeMode)
            .putString("accent_preset", next.accentPreset.name)
            .putString("list_density", next.listDensity.name)
            .putString("thumb_size", next.thumbSize.name)
            .putString("default_sort", next.defaultSort.name)
            .putBoolean("default_grid", next.defaultGrid)
            .putString("start_tab", next.startTab.name)
            .putBoolean("animations_enabled", next.animationsEnabled)
            .putBoolean("haptics_enabled", next.hapticsEnabled)
            .putBoolean("hide_secondary_info", next.hideSecondaryInfo)
            .putInt("max_concurrent_uploads", next.maxConcurrentUploads.coerceIn(1, 7))
            .putInt("max_concurrent_downloads", next.maxConcurrentDownloads.coerceIn(1, 3))
            .putInt("speed_limit_kbps", next.speedLimitKbps.coerceAtLeast(0))
            .putInt("trash_retention_days", next.trashRetentionDays.coerceIn(1, 365))
            .putBoolean("bg_indexing", next.backgroundIndexingEnabled)
            .putBoolean("remote_avail_check", next.remoteAvailabilityCheckEnabled)
            .putString("pin_hash", next.pinHash)
            .putBoolean("biometric_enabled", next.biometricEnabled)
            .putBoolean("show_hidden", next.showHiddenFiles)
            .putStringSet("favorite_paths", next.favoritePaths)
            .putStringSet("folder_shortcuts", next.folderShortcuts)
            .putStringSet("favorite_albums", next.favoriteAlbums)
            .putStringSet("hidden_paths", next.hiddenPaths)
            .apply()
    }

    fun hashPin(pin: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest("td-pin:$pin".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun verifyPin(pin: String): Boolean {
        val expected = state.value.pinHash ?: return true
        return expected == hashPin(pin)
    }
}
