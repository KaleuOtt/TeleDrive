package com.teledisco.explorer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderSpecial
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.teledisco.explorer.index.Node

fun iconFor(n: Node, isChannelRoot: Boolean = false): Pair<ImageVector, Color> {
    if (n.isDir) {
        return if (isChannelRoot) Icons.Filled.FolderSpecial to TdPalette.AccentBlue
        else Icons.Filled.Folder to TdPalette.AccentBlue
    }
    return when (n.name.substringAfterLast('.', "").lowercase()) {
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif" -> Icons.Filled.Image to Color(0xFFEA4335)
        "mp4", "mkv", "avi", "mov", "webm", "3gp", "m4v", "ts" -> Icons.Filled.Movie to Color(0xFFE8710A)
        "mp3", "wav", "flac", "ogg", "m4a", "aac", "opus" -> Icons.Filled.MusicNote to Color(0xFFA142F4)
        "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz", "jar", "iso" ->
            Icons.Filled.FolderZip to TdPalette.WarningAmber
        "apk" -> Icons.Filled.Android to TdPalette.SuccessGreen
        "exe", "msi", "bat", "appimage", "deb" -> Icons.Filled.Apps to TdPalette.AccentBlue
        "dll", "so", "bin", "dat", "rom" -> Icons.Filled.Extension to Color(0xFF78909C)
        "pdf" -> Icons.Filled.PictureAsPdf to Color(0xFFEA4335)
        "xlsx", "ods", "csv", "tsv", "xls" -> Icons.Filled.TableChart to Color(0xFF34A853)
        "pptx", "odp", "ppt" -> Icons.Filled.Slideshow to Color(0xFFFB8C00)
        "docx", "odt", "rtf", "doc" -> Icons.AutoMirrored.Filled.Article to Color(0xFF4285F4)
        "epub" -> Icons.Filled.MenuBook to Color(0xFF9C27B0)
        "obj", "stl", "ply", "glb", "gltf" -> Icons.Filled.ViewInAr to Color(0xFF26A69A)
        "tcl", "py", "js", "jsx", "tsx", "kt", "kts", "java", "cs", "c", "cpp", "h", "hpp",
        "lua", "rs", "go", "sh", "bash", "zsh", "ps1", "sql", "yaml", "yml", "toml", "gradle",
        "html", "htm", "css", "scss", "svg", "php", "rb", "swift", "dart" ->
            Icons.Filled.Code to Color(0xFF00897B)
        "txt", "log", "md", "markdown", "json", "xml", "vdf", "ini", "cfg", "conf", "info", "config", "properties", "env" ->
            Icons.Filled.Description to TdPalette.AccentBlue
        else -> Icons.Filled.InsertDriveFile to Color(0xFF78909C)
    }
}

@Composable
fun FileIcon(node: Node, size: Dp, isChannelRoot: Boolean = false) {
    val (vec, tint) = iconFor(node, isChannelRoot)
    Box(
        Modifier.size(size).clip(RoundedCornerShape(TdRadius.md)).background(tint.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(vec, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.56f))
    }
}
