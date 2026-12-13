/**
 * @file RgbLightCard.kt
 * @brief 设备页的板载彩灯控制卡片；显示设定色，提供常用色、自定义 RGB、亮度和开关。
 */
package com.foodcam.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.foodcam.app.model.RgbLightState
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun RgbLightCard(
    state: RgbLightState,
    connected: Boolean,
    supported: Boolean,
    ready: Boolean,
    status: String,
    onColor: (Int, Int, Int) -> Unit,
    onBrightness: (Int) -> Unit,
    onEnabled: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val available = connected && supported && ready
    val selectedColor = Color(state.red / 255f, state.green / 255f, state.blue / 255f)
    val hex = String.format(Locale.ROOT, "#%02X%02X%02X", state.red, state.green, state.blue)
    var customExpanded by rememberSaveable { mutableStateOf(false) }
    val presets = remember {
        listOf("柔白" to Triple(255, 255, 255), "珊瑚红" to Triple(255, 55, 55),
            "暖黄" to Triple(255, 186, 55), "叶绿" to Triple(40, 220, 95),
            "湖蓝" to Triple(30, 210, 230), "靛蓝" to Triple(60, 100, 255),
            "浅紫" to Triple(180, 70, 255))
    }

    Surface(color = Color(0xFFF0F1E8), shape = RoundedCornerShape(23.dp),
        modifier = Modifier.padding(top = 4.dp, bottom = 12.dp).fillMaxWidth()) {
        Column(Modifier.padding(18.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                Box(Modifier.size(43.dp).background(Color(0xFFDFE7D5), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Lightbulb, null, tint = colors.primary, modifier = Modifier.size(23.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text("板载彩灯", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("给设备添一点颜色", fontSize = 10.sp, color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = 3.dp))
                }
                Switch(checked = state.enabled, onCheckedChange = onEnabled, enabled = available,
                    modifier = Modifier.semantics { contentDescription = "彩灯开关" })
            }

            Row(Modifier.padding(top = 15.dp).fillMaxWidth()
                .background(Brush.horizontalGradient(listOf(selectedColor.copy(alpha = 0.28f), Color(0xFFFAF8F2))), RoundedCornerShape(15.dp))
                .border(1.dp, Color(0xFFE0E3D7), RoundedCornerShape(15.dp)).padding(14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(32.dp).background(selectedColor, CircleShape)
                    .border(1.dp, colors.onSurface.copy(alpha = 0.15f), CircleShape))
                Column(Modifier.weight(1f)) {
                    Text("设定色 $hex", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Text(if (state.enabled) "亮度设定 ${state.brightness}%" else "开灯后使用此颜色与亮度",
                        fontSize = 10.sp, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                }
            }

            Text("常用颜色", fontSize = 11.sp, color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp, bottom = 3.dp))
            // 横向滚动适配窄屏，保留每个颜色按钮的完整触摸区域。
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                presets.forEach { (name, rgb) ->
                    val chosen = state.red == rgb.first && state.green == rgb.second && state.blue == rgb.third
                    val swatch = Color(rgb.first / 255f, rgb.second / 255f, rgb.third / 255f)
                    IconButton(onClick = { onColor(rgb.first, rgb.second, rgb.third) }, enabled = available,
                        modifier = Modifier.size(48.dp).semantics { contentDescription = name; selected = chosen }) {
                        Box(Modifier.size(31.dp).background(swatch.copy(alpha = if (available) 1f else 0.35f), CircleShape)
                            .border(if (chosen) 2.dp else 1.dp,
                                if (chosen) colors.primary else colors.outline.copy(alpha = 0.5f), CircleShape),
                            contentAlignment = Alignment.Center) {
                            if (chosen) Icon(Icons.Outlined.Check, null, modifier = Modifier.size(17.dp),
                                tint = if (rgb.first + rgb.second + rgb.third > 550) Color(0xFF253D31) else Color.White)
                        }
                    }
                }
            }

            Row(Modifier.fillMaxWidth().padding(top = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("亮度", fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Text("${state.brightness}%", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.primary)
            }
            Slider(value = state.brightness.toFloat(), onValueChange = { onBrightness(it.roundToInt()) },
                valueRange = 0f..100f, steps = 99, enabled = available,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "彩灯亮度百分比" })

            TextButton(onClick = { customExpanded = !customExpanded }, contentPadding = PaddingValues(horizontal = 0.dp)) {
                Text("自定义 RGB", fontSize = 11.sp)
                Icon(if (customExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    null, modifier = Modifier.size(17.dp))
            }
            AnimatedVisibility(visible = customExpanded) {
                Column {
                    RgbChannelSlider("红色 R", state.red, Color(0xFFC56559), available) { onColor(it, state.green, state.blue) }
                    RgbChannelSlider("绿色 G", state.green, Color(0xFF52845C), available) { onColor(state.red, it, state.blue) }
                    RgbChannelSlider("蓝色 B", state.blue, Color(0xFF607EB5), available) { onColor(state.red, state.green, it) }
                }
            }
            Text(if (!connected) "先连接 FoodCam，再调节彩灯。" else status,
                fontSize = 11.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun RgbChannelSlider(label: String, value: Int, color: Color, enabled: Boolean, onValue: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, fontSize = 10.sp, color = color, modifier = Modifier.width(48.dp))
        Slider(value = value.toFloat(), onValueChange = { onValue(it.roundToInt()) }, valueRange = 0f..255f,
            steps = 254, enabled = enabled, modifier = Modifier.weight(1f).semantics { contentDescription = label },
            colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color))
        Text(value.toString(), fontSize = 10.sp, modifier = Modifier.width(25.dp))
    }
}
