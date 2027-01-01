package com.teledisco.explorer.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.teledisco.explorer.ThumbLoader
import com.teledisco.explorer.index.Node
import com.teledisco.explorer.index.isMedia
import com.teledisco.explorer.index.isVideo

@Composable
fun MediaThumb(node: Node, modifier: Modifier, corner: Dp = 0.dp, showBadge: Boolean = true, fallbackSize: Dp = 44.dp) {
    val gen by ThumbLoader.generation.collectAsStateWithLifecycle()
    var bmp by remember(node.path, gen) { mutableStateOf(ThumbLoader.peek(node.path)) }
    LaunchedEffect(node.path, gen) { if (bmp == null) bmp = ThumbLoader.load(node) }
    val isMedia = node.isMedia()
    Box(
        modifier.clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        if (b != null) {
            Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else if (isMedia) {
            Icon(
                if (node.isVideo()) Icons.Filled.Movie else Icons.Filled.Image, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            FileIcon(node, fallbackSize)
        }
        if (showBadge && node.isVideo()) {
            Box(
                Modifier.align(Alignment.BottomStart).padding(4.dp)
                    .background(Color(0x99000000), RoundedCornerShape(8.dp)).padding(horizontal = 4.dp),
            ) {
                Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(14.dp))
            }
        }
    }
}

/** Miniatura real para imagens, vídeos, primeira página de PDFs e ícone de APKs; ícone colorido para o resto. */
@Composable
fun ListThumb(node: Node, size: Dp = 44.dp, isChannelRoot: Boolean = false) {
    val ext = node.name.substringAfterLast('.', "").lowercase()
    if (node.isMedia() || ext == "pdf" || ext == "apk") {
        MediaThumb(node, Modifier.size(size), TdRadius.md, fallbackSize = size)
    } else {
        FileIcon(node, size, isChannelRoot = isChannelRoot)
    }
}
