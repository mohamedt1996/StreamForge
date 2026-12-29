package com.mohamedt.streamforge.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision
import com.mohamedt.streamforge.R
import com.mohamedt.streamforge.core.tr

/**
 * The app's typeface everywhere: Plus Jakarta Sans, the one Stremio uses (SIL Open Font License, licence in
 * assets/licenses). It has no Arabic letters, so those come from the system.
 */
val AppFont = FontFamily(
    Font(R.font.jakarta_regular, FontWeight.Normal),
    Font(R.font.jakarta_medium, FontWeight.Medium),
    Font(R.font.jakarta_semibold, FontWeight.SemiBold),
    Font(R.font.jakarta_bold, FontWeight.Bold),
    Font(R.font.jakarta_extrabold, FontWeight.ExtraBold),
)

/** Titles. No letter spacing anywhere: it would pull joined Arabic letters apart. */
fun display(size: TextUnit, lineHeight: TextUnit = size * 1.15f) =
    TextStyle(fontFamily = AppFont, fontWeight = FontWeight.Bold, fontSize = size, lineHeight = lineHeight)

/** Height of the status bar on pages whose artwork runs underneath it; 0 where the shell already leaves room. */
val LocalTopInset = compositionLocalOf { 0.dp }

/** A thin light edge that separates dark artwork from the dark page. */
fun Modifier.hairline(shape: Shape) = border(1.dp, Color.White.copy(alpha = 0.09f), shape)

/** Artwork that dissolves into whatever is behind it, starting at [from] (0 = top, 1 = bottom). */
fun Modifier.fadeBottom(from: Float = 0.55f) = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    drawRect(Brush.verticalGradient(from to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
}

/** The same towards the side where the text stands. */
@Composable
fun Modifier.fadeStart(to: Float = 0.6f): Modifier {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen; if (rtl) scaleX = -1f }.drawWithContent {
        drawContent()
        drawRect(Brush.horizontalGradient(0f to Color.Transparent, to to Color.Black), blendMode = BlendMode.DstIn)
    }
}

/**
 * Colours the page with its artwork. The picture is decoded at 10 pixels and stretched, which blurs it
 * for the price of a tiny bitmap, so it also suits weak TV boxes.
 */
@Composable
fun Ambient(url: String?, modifier: Modifier = Modifier, strength: Float = 0.5f) {
    val context = LocalContext.current
    Box(modifier.background(Palette.background)) {
        if (url != null) {
            val request = remember(url) { ImageRequest.Builder(context).data(url).size(10).precision(Precision.EXACT).build() }
            AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = strength)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                0f to Palette.background.copy(alpha = 0.25f), 0.6f to Palette.background.copy(alpha = 0.55f), 1f to Palette.background)))
        }
    }
}

/**
 * Keeps the status bar (and the floating Back button, with [title]) readable once a page whose artwork
 * runs to the top edge has been scrolled.
 */
@Composable
fun BoxScope.TopScrim(visible: Boolean, title: String? = null) {
    val alpha by animateFloatAsState(if (visible) 1f else 0f, tween(200), label = "top-scrim")
    if (alpha == 0f) return
    Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(LocalTopInset.current + if (title != null) 76.dp else 18.dp).graphicsLayer { this.alpha = alpha }
        .background(Brush.verticalGradient(0f to Palette.background, 0.8f to Palette.background.copy(alpha = 0.94f), 1f to Color.Transparent)),
    ) {
        if (title != null) Text(title, Modifier.padding(top = LocalTopInset.current).padding(start = 64.dp, end = 20.dp, top = 20.dp), style = display(17.sp),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The title's own logo when there is one, else its name in the display lettering. */
@Composable
fun TitleArt(title: String, logo: String?, size: TextUnit, maxWidth: Dp, logoHeight: Dp, modifier: Modifier = Modifier) {
    if (logo != null) {
        AsyncImage(model = logo, contentDescription = title, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart,
            modifier = modifier.widthIn(max = maxWidth).height(logoHeight))
    } else {
        Text(title, modifier.widthIn(max = maxWidth), style = display(if (title.length > 24) size * 0.8f else size), maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

/** Icon over a short label, for the actions under a title's Play button. */
@Composable
fun LabelledAction(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Color.White) {
    Column(modifier.card(onClick, shape = RoundedCornerShape(14.dp)).padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(26.dp))
        Text(tr(label), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Color.White.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Round translucent button that stays readable on any artwork. */
@Composable
fun GlassButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.size(48.dp).card(onClick, shape = CircleShape), contentAlignment = Alignment.Center) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.38f)).hairline(CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, tr(label), tint = Color.White, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
fun BoxScope.PlayGlyph(size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.PlayArrow, null, tint = Palette.onFocus, modifier = Modifier.size(size * 0.68f))
    }
}

/** A chart position: the number stands behind the poster's edge. */
@Composable
fun Ranked(rank: Int, content: @Composable () -> Unit) {
    val poster = Dims.poster()
    val lead = poster * if (rank >= 10) 0.62f else 0.4f
    Box(Modifier.width(poster + lead)) {
        Box(Modifier.height(poster * 1.5f), contentAlignment = Alignment.BottomStart) {
            Text("$rank", maxLines = 1, softWrap = false, style = TextStyle(
                fontFamily = AppFont, fontWeight = FontWeight.ExtraBold, fontSize = (poster.value * 0.92f).sp, lineHeight = (poster.value * 0.92f).sp,
                letterSpacing = (poster.value * -0.07f).sp,
                brush = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.95f), Color.White.copy(alpha = 0.25f)))))
        }
        Box(Modifier.align(Alignment.TopEnd)) { content() }
    }
}

/** Filled search field for touch screens, with a clear button. */
@Composable
fun SearchField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    TextField(value, onChange, modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(14.dp),
        placeholder = { Text(tr(hint)) },
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = if (value.isEmpty()) null else ({ IconButton(onClick = { onChange("") }) { Icon(Icons.Filled.Close, tr("Clear")) } }),
        colors = filledFieldColors())
}

/** Every text field on a touch screen: a filled shape without an outline. */
@Composable
internal fun filledFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = Palette.surfaceHigh, unfocusedContainerColor = Palette.surfaceHigh,
    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = Palette.accent,
    focusedLeadingIconColor = Color.White, unfocusedLeadingIconColor = Palette.secondary,
    focusedLabelColor = Palette.secondary, unfocusedLabelColor = Palette.secondary,
    focusedPlaceholderColor = Palette.secondary, unfocusedPlaceholderColor = Palette.secondary)
