package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.LocalFlorist
import androidx.compose.material.icons.outlined.MotionPhotosOn
import androidx.compose.material.icons.outlined.Panorama
import androidx.compose.material.icons.outlined.SlowMotionVideo
import androidx.compose.material.icons.outlined.Timelapse
import androidx.compose.material.icons.outlined.Water
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.camera.model.CameraDeviceInfo
import com.example.camera.model.MoreSubMode
import com.example.ui.theme.CrispOffWhite
import com.example.ui.theme.MutedSlate
import com.example.ui.theme.StudioAmber

private data class MoreTileSpec(
    val subMode: MoreSubMode,
    val title: String,
    val icon: ImageVector
)

private val MORE_TILES = listOf(
    MoreTileSpec(MoreSubMode.MULTI_VIDEO, "MULTI-VIDEO", Icons.Outlined.MotionPhotosOn),
    MoreTileSpec(MoreSubMode.SLOW_MO, "SLOW-MO", Icons.Outlined.SlowMotionVideo),
    MoreTileSpec(MoreSubMode.PANORAMA, "PANORAMA", Icons.Outlined.Panorama),
    MoreTileSpec(MoreSubMode.TIME_LAPSE, "TIME-LAPSE", Icons.Outlined.Timelapse),
    MoreTileSpec(MoreSubMode.UNDERWATER, "UNDERWATER", Icons.Outlined.Water),
    MoreTileSpec(MoreSubMode.SUPER_MACRO, "SUPER MACRO", Icons.Outlined.LocalFlorist),
    MoreTileSpec(MoreSubMode.HIGH_RES, "HIGH-RES", Icons.Outlined.HighQuality),
    MoreTileSpec(MoreSubMode.SCAN_DOCUMENT, "SCAN DOCUMENT", Icons.Outlined.DocumentScanner)
)

@Composable
fun MoreModesOverlay(
    activeCamera: CameraDeviceInfo?,
    onSelectSubMode: (MoreSubMode) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xC2141518))
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("more_modes_grid"),
            verticalArrangement = Arrangement.spacedBy(26.dp)
        ) {
            val rows = MORE_TILES.chunked(3)
            rows.forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    rowItems.forEach { item ->
                        val badgeText = when {
                            item.subMode == MoreSubMode.HIGH_RES && activeCamera?.canUseFullResToggle != true -> "MAX RES"
                            item.subMode == MoreSubMode.SLOW_MO && activeCamera?.supportsConstrainedHighSpeed != true -> "60FPS"
                            item.subMode == MoreSubMode.MULTI_VIDEO && activeCamera?.supportsConcurrentDualCamera != true -> "SINGLE"
                            else -> null
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 84.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { onSelectSubMode(item.subMode) }
                                .padding(horizontal = 4.dp, vertical = 8.dp)
                                .testTag("more_tile_${item.subMode.name.lowercase()}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = item.title,
                                tint = CrispOffWhite,
                                modifier = Modifier.size(34.dp)
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.labelMedium,
                                color = CrispOffWhite,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                lineHeight = 14.sp
                            )
                            if (badgeText != null) {
                                Text(
                                    text = badgeText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioAmber.copy(alpha = 0.8f),
                                    fontSize = 9.sp
                                )
                            }
                        }
                    }
                    if (rowItems.size < 3) {
                        repeat(3 - rowItems.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}
