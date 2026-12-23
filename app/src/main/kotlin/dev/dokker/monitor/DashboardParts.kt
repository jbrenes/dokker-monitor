package dev.dokker.monitor

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** How a card stands out. A warning always comes with a symbol, never with color alone. */
enum class Alarm { NONE, ATTENTION, DANGER }

/** The colors of one card. [old] cards are gray, and keep only an outline of their warning. */
class CardColors(val background: Color, val number: Color, val text: Color, val border: Color?, val accent: Color)

@Composable
fun cardColors(alarm: Alarm, old: Boolean): CardColors {
    val c = MaterialTheme.colorScheme
    val gray = c.onSurfaceVariant.copy(alpha = 0.8f).compositeOver(c.surfaceContainerHigh)
    return when {
        old -> CardColors(
            c.surfaceContainerHigh, gray, gray,
            when (alarm) { Alarm.NONE -> null; Alarm.ATTENTION -> c.tertiary; Alarm.DANGER -> c.error }, gray,
        )
        alarm == Alarm.DANGER -> CardColors(c.error, c.onError, c.onError, null, c.onError)
        alarm == Alarm.ATTENTION -> CardColors(c.tertiary, c.onTertiary, c.onTertiary, null, c.onTertiary)
        else -> CardColors(c.surfaceContainerHigh, c.onSurface, c.onSurfaceVariant, null, c.primary)
    }
}

/** Text whose size follows the layout, not the font setting, because it is already very large. */
@Composable
fun fixedSize(size: Dp): TextStyle {
    val sp = with(LocalDensity.current) { size.toSp() }
    return MaterialTheme.typography.displayLarge.tabular().copy(
        fontSize = sp, lineHeight = sp, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold,
    )
}

@Composable
fun ValueWithUnit(value: String, unit: String, style: TextStyle, unitStyle: TextStyle, color: Color, unitColor: Color, modifier: Modifier = Modifier) = Row(modifier) {
    Text(value, Modifier.alignByBaseline(), color = color, style = style, maxLines = 1, softWrap = false)
    Text(unit, Modifier.alignByBaseline().padding(start = 6.dp), color = unitColor, style = unitStyle, maxLines = 1, softWrap = false)
}

/** The look that every card of the Live tab shares. */
val CardShape = RoundedCornerShape(12.dp)
val CARD_GAP = 12.dp
val CARD_PADDING = 16.dp

/** The numbers on Engine health and All values, which show many more cards than Driving. */
val MANY_CARDS_NUMBER = 32.sp

@Composable
fun CardTitle(text: String, colors: CardColors, modifier: Modifier = Modifier, maxLines: Int = 1) =
    Text(text, modifier, color = colors.text, style = MaterialTheme.typography.titleSmall, maxLines = maxLines, overflow = TextOverflow.Ellipsis)

fun Modifier.card(colors: CardColors): Modifier =
    clip(CardShape).background(colors.background).then(colors.border?.let { Modifier.border(BorderStroke(2.dp, it), CardShape) } ?: Modifier)

/** One card on Driving. TalkBack reads [spoken] as a single sentence. */
@Composable
fun DashboardCard(
    title: String,
    spoken: String,
    alarm: Alarm,
    old: Boolean,
    modifier: Modifier = Modifier,
    corner: String? = null,
    content: @Composable ColumnScope.(CardColors) -> Unit,
) {
    val colors = cardColors(alarm, old)
    // Four cards next to each other on a small phone need every bit of width.
    val narrow = LocalConfiguration.current.screenWidthDp in 600..800
    Column(
        modifier
            .card(colors)
            .padding(horizontal = if (narrow) 12.dp else CARD_PADDING, vertical = 12.dp)
            .clearAndSetSemantics { contentDescription = spoken },
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CardTitle(title, colors, Modifier.weight(1f))
            corner?.let { Text(it, Modifier.padding(start = 6.dp), color = colors.text, style = MaterialTheme.typography.bodyMedium, maxLines = 1) }
            if (alarm != Alarm.NONE) {
                Icon(
                    painterResource(R.drawable.ic_warning), contentDescription = null, tint = colors.border ?: colors.accent,
                    modifier = Modifier.padding(start = 6.dp).size(22.dp),
                )
            }
        }
        content(colors)
    }
}

@Composable
fun CardNumber(value: String, unit: String, colors: CardColors, modifier: Modifier = Modifier, size: TextUnit = 42.sp) = ValueWithUnit(
    value, unit,
    style = MaterialTheme.typography.displayMedium.tabular().copy(fontSize = size, lineHeight = size * 1.1f, letterSpacing = 0.sp, fontWeight = FontWeight.SemiBold),
    unitStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Normal),
    color = colors.number, unitColor = colors.text, modifier = modifier,
)

@Composable
fun CardStatus(text: String, colors: CardColors) =
    Text(text, color = colors.text, style = MaterialTheme.typography.bodyMedium.tabular(), maxLines = 2, overflow = TextOverflow.Ellipsis)

@Composable
fun Symbol(@DrawableRes icon: Int, color: Color, size: Dp, modifier: Modifier = Modifier) =
    Icon(painterResource(icon), contentDescription = null, tint = color, modifier = modifier.size(size))
