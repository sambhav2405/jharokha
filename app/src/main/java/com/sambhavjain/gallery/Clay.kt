package com.sambhavjain.gallery

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Colours of the clay look: warm cream, coral, mint and butter yellow. */
object Clay {
    val cream = Color(0xFFFFF2EA)
    val card = Color(0xFFFFFAF6)
    val coral get() = Look.accent
    val coralLight = Color(0xFFFF9B7A)
    val mint = Color(0xFF22B59A)
    val butter = Color(0xFFFFC857)
    val shadowTint = Color(0xFFC9764F)
    val ink = Color(0xFF4A2A22)
}

/** Soft, puffy surface: tinted drop shadow, gentle top-to-bottom gradient and a light rim on top. */
fun Modifier.clay(shape: Shape = RoundedCornerShape(28.dp), color: Color = Clay.card, elevation: Dp = 10.dp): Modifier = this
    .shadow(elevation, shape, ambientColor = Clay.shadowTint.copy(alpha = .35f), spotColor = Clay.shadowTint.copy(alpha = .55f))
    .background(Brush.verticalGradient(listOf(lighter(color), color, darker(color))), shape)
    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = .95f), Color.White.copy(alpha = 0f))), shape)

private fun lighter(c: Color) = Color(minOf(1f, c.red + .04f), minOf(1f, c.green + .04f), minOf(1f, c.blue + .04f), c.alpha)
private fun darker(c: Color) = Color(maxOf(0f, c.red - .045f), maxOf(0f, c.green - .05f), maxOf(0f, c.blue - .05f), c.alpha)

@Composable
fun ClayChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(50)
    Box(modifier.padding(vertical = 6.dp).clay(shape, if (selected) Clay.coral else Clay.card, if (selected) 8.dp else 5.dp)
        .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 9.dp), contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides if (selected) Color.White else Clay.ink) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)) { label() }
        }
    }
}

@Composable
fun ClayButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Clay.coral, content: @Composable RowScope.() -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(modifier.heightIn(min = 52.dp).clay(shape, if (enabled) color else Color(0xFFD9CFC9), if (enabled) 10.dp else 2.dp)
        .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 22.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        CompositionLocalProvider(LocalContentColor provides Color.White) { ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, fontSize = 15.sp)) { content() } }
    }
}

/** Bottom bar: tabs, order, labels and style come from Look. */
@Composable
fun ClayNavBar(tab: Int, onTab: (Int) -> Unit) {
    val items = Look.visible
    val floating = Look.style == 0
    val rowMod = if (floating) Modifier.fillMaxWidth().clay(RoundedCornerShape(34.dp), Clay.card, 14.dp).padding(6.dp)
        else Modifier.fillMaxWidth().background(Clay.card).padding(horizontal = 6.dp, vertical = 4.dp)
    Box(Modifier.fillMaxWidth().then(if (floating) Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp) else Modifier.background(Clay.card).navigationBarsPadding())) {
        Row(rowMod, horizontalArrangement = Arrangement.SpaceBetween) {
            items.forEach { t ->
                val on = tab == t.id
                val showLabel = Look.labels == 0 || (Look.labels == 1 && on)
                val tint = if (on && floating) Color.White else if (on) Clay.coral else Color(0xFF8A6A5E)
                Column(Modifier.weight(1f).padding(horizontal = 2.dp).then(if (on && floating) Modifier.clay(RoundedCornerShape(28.dp), Clay.coral, 8.dp) else Modifier)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onTab(t.id) }.padding(vertical = if (showLabel) 8.dp else 12.dp).animateContentSize(),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(if (on) t.on else t.off, t.label, tint = tint)
                    if (showLabel) Text(t.label, fontSize = 11.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, color = tint, maxLines = 1)
                }
            }
        }
    }
}
