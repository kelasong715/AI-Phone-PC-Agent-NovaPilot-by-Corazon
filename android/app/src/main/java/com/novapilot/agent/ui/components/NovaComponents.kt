package com.novapilot.agent.ui.components

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.novapilot.agent.ui.theme.NovaCardShape
import com.novapilot.agent.ui.theme.NovaColors
import com.novapilot.agent.ui.theme.NovaFieldShape
import com.novapilot.agent.ui.theme.NovaGradients
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

@Composable
fun NovaBackground(modifier: Modifier = Modifier) {
    val stars = remember {
        val random = Random(20261219)
        List(95) {
            Triple(random.nextFloat(), random.nextFloat(), random.nextFloat())
        }
    }
    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        drawRect(brush = Brush.verticalGradient(listOf(Color(0xFF050814), Color(0xFF0A1026), Color(0xFF060913))))
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x335FE8FF), Color(0x145FE8FF), Color.Transparent),
                center = Offset(w * 0.08f, h * 0.08f),
                radius = w * 0.85f
            ),
            radius = w * 0.85f,
            center = Offset(w * 0.08f, h * 0.08f)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x338B7CFF), Color(0x148B7CFF), Color.Transparent),
                center = Offset(w * 0.98f, h * 0.34f),
                radius = w * 0.75f
            ),
            radius = w * 0.75f,
            center = Offset(w * 0.98f, h * 0.34f)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x26FF7AD9), Color(0x10FF7AD9), Color.Transparent),
                center = Offset(w * 0.5f, h * 1.02f),
                radius = w * 0.9f
            ),
            radius = w * 0.9f,
            center = Offset(w * 0.5f, h * 1.02f)
        )
        val baseDot = 1.dp.toPx()
        for ((fx, fy, fr) in stars) {
            val radius = (0.55f + fr * 1.25f) * baseDot
            val alpha = 0.14f + fr * 0.42f
            val color = if (fr > 0.78f) NovaColors.Cyan.copy(alpha = alpha) else Color.White.copy(alpha = alpha)
            drawCircle(color = color, radius = radius, center = Offset(w * fx, h * fy))
        }
    }
}

@Composable
fun StarLogo(size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension
        val center = Offset(s * 0.5f, s * 0.5f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFF3FE9FF), Color(0xFF7C6BFF), Color(0xFF1A2148)),
                center = Offset(s * 0.34f, s * 0.28f),
                radius = s * 0.82f
            ),
            radius = s * 0.5f,
            center = center
        )
        drawCircle(color = Color(0xFF091023), radius = s * 0.41f, center = center)
        val outer = s * 0.31f
        val inner = s * 0.085f
        val path = Path()
        for (i in 0 until 8) {
            val angle = Math.toRadians((-90 + i * 45).toDouble())
            val radius = if (i % 2 == 0) outer else inner
            val x = center.x + (radius * cos(angle)).toFloat()
            val y = center.y + (radius * sin(angle)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        drawPath(
            path = path,
            brush = Brush.linearGradient(
                colors = listOf(NovaColors.Cyan, Color.White, NovaColors.Violet),
                start = Offset(center.x - outer, center.y - outer),
                end = Offset(center.x + outer, center.y + outer)
            )
        )
        drawCircle(
            color = NovaColors.Pink,
            radius = s * 0.045f,
            center = Offset(s * 0.77f, s * 0.22f)
        )
        drawCircle(
            color = NovaColors.Cyan.copy(alpha = 0.8f),
            radius = s * 0.025f,
            center = Offset(s * 0.2f, s * 0.74f)
        )
    }
}

@Composable
fun NovaCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    var cardModifier = modifier
        .fillMaxWidth()
        .clip(NovaCardShape)
        .background(Brush.verticalGradient(listOf(NovaColors.CardTop, NovaColors.CardBottom)))
        .border(
            width = 1.dp,
            brush = Brush.linearGradient(
                listOf(Color(0x4D5FE8FF), Color(0x1FFFFFFF), Color(0x338B7CFF))
            ),
            shape = NovaCardShape
        )
    if (onClick != null) {
        cardModifier = cardModifier.clickable(onClick = onClick)
    }
    Column(
        modifier = cardModifier.padding(contentPadding),
        content = content
    )
}

@Composable
fun GradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    height: Dp = 52.dp
) {
    val shape = RoundedCornerShape(16.dp)
    val background = if (enabled) {
        Brush.horizontalGradient(NovaGradients.primary)
    } else {
        Brush.horizontalGradient(listOf(Color(0xFF27324C), Color(0xFF222B42)))
    }
    Row(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(background)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) NovaColors.OnGradient else NovaColors.TextMuted,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            color = if (enabled) NovaColors.OnGradient else NovaColors.TextMuted,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
fun OutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    tint: Color = NovaColors.TextPrimary,
    borderColor: Color = Color(0x44FFFFFF),
    height: Dp = 46.dp
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(Color(0x14FFFFFF))
            .border(1.dp, if (enabled) borderColor else Color(0x22FFFFFF), shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) tint else NovaColors.TextMuted,
                modifier = Modifier.size(17.dp)
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = text,
            color = if (enabled) tint else NovaColors.TextMuted,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
fun StatusPill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    showDot: Boolean = true
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.32f), RoundedCornerShape(999.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showDot) {
            Box(
                Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Spacer(Modifier.width(5.dp))
        }
        Text(text = text, color = color, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
fun NovaSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        modifier = modifier.alpha(if (enabled) 1f else 0.5f),
        colors = SwitchDefaults.colors(
            checkedThumbColor = NovaColors.OnGradient,
            checkedTrackColor = NovaColors.Cyan,
            checkedBorderColor = NovaColors.Cyan,
            uncheckedThumbColor = NovaColors.TextSecondary,
            uncheckedTrackColor = Color(0xFF1B2742),
            uncheckedBorderColor = Color(0x44FFFFFF)
        )
    )
}

@Composable
fun NovaTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    supportingText: String? = null,
    singleLine: Boolean = true,
    maxLines: Int = 1,
    enabled: Boolean = true,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    minHeight: Dp? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .fillMaxWidth()
            .then(if (minHeight != null) Modifier.heightIn(min = minHeight) else Modifier),
        enabled = enabled,
        label = { Text(label, fontSize = 12.5.sp) },
        placeholder = if (placeholder.isNotBlank()) {
            { Text(placeholder, color = NovaColors.TextMuted, fontSize = 14.sp) }
        } else null,
        supportingText = if (!supportingText.isNullOrBlank()) {
            { Text(supportingText, fontSize = 11.sp, lineHeight = 15.sp) }
        } else null,
        singleLine = singleLine,
        maxLines = maxLines,
        isError = isError,
        visualTransformation = visualTransformation,
        trailingIcon = trailingIcon,
        leadingIcon = leadingIcon,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        shape = NovaFieldShape,
        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.5.sp, color = NovaColors.TextPrimary),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = NovaColors.TextPrimary,
            unfocusedTextColor = NovaColors.TextPrimary,
            disabledTextColor = NovaColors.TextMuted,
            focusedContainerColor = NovaColors.InputBg,
            unfocusedContainerColor = NovaColors.InputBg,
            disabledContainerColor = Color(0x6609101F),
            cursorColor = NovaColors.Cyan,
            focusedBorderColor = NovaColors.Cyan,
            unfocusedBorderColor = Color(0x33FFFFFF),
            disabledBorderColor = Color(0x1AFFFFFF),
            errorBorderColor = NovaColors.Danger,
            focusedLabelColor = NovaColors.Cyan,
            unfocusedLabelColor = NovaColors.TextSecondary,
            disabledLabelColor = NovaColors.TextMuted,
            errorLabelColor = NovaColors.Danger,
            focusedPlaceholderColor = NovaColors.TextMuted,
            unfocusedPlaceholderColor = NovaColors.TextMuted,
            disabledPlaceholderColor = NovaColors.TextMuted,
            focusedSupportingTextColor = NovaColors.TextMuted,
            unfocusedSupportingTextColor = NovaColors.TextMuted,
            errorSupportingTextColor = NovaColors.Danger
        )
    )
}

@Composable
fun GlassDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(
                Brush.horizontalGradient(
                    listOf(Color.Transparent, Color(0x44FFFFFF), Color.Transparent)
                )
            )
    )
}

@Composable
fun PulsingDot(color: Color = NovaColors.Cyan, size: Dp = 8.dp) {
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "novaPulse")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(650),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse
        ),
        label = "novaPulseAlpha"
    )
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(color.copy(alpha = alpha))
    )
}

@Composable
fun GradientTitle(
    text: String,
    modifier: Modifier = Modifier,
    fontSize: Int = 28,
    fontWeight: FontWeight = FontWeight.ExtraBold
) {
    Text(
        text = text,
        modifier = modifier,
        style = androidx.compose.ui.text.TextStyle(
            brush = NovaGradients.accentBrush,
            fontSize = fontSize.sp,
            fontWeight = fontWeight,
            lineHeight = (fontSize * 1.2f).sp
        )
    )
}