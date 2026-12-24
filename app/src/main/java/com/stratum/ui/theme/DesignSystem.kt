package com.stratum.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.stratum.transport.ConnectivityState

val Gutter = 22.dp
val Gap = 12.dp
val Touch = 48.dp

fun countLabel(count: Int, noun: String) = "$count $noun${if (count == 1) "" else "s"}"

enum class Tone(val foreground: Color, val background: Color) {
    Plain(Steel, Panel), Info(Action, Selection), Good(Success, SuccessFill),
    Warning(Caution, CautionFill), Urgent(Danger, DangerFill)
}

@Composable
fun WorkspaceHeader(
    title: String,
    onBack: (() -> Unit)? = null,
    subtitle: String? = null,
    leading: @Composable (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding()
            .heightIn(min = 76.dp).padding(start = if (onBack == null) Gutter else 12.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CompositionLocalProvider(LocalContentColor provides Ink) {
            if (onBack != null) {
                RoundTool(Icons.AutoMirrored.Outlined.ArrowBack, "Back", onBack)
                Spacer(Modifier.width(8.dp))
            }
            leading?.invoke()
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall, color = Ink)
                if (subtitle != null) Text(subtitle, color = Steel, style = MaterialTheme.typography.bodySmall)
            }
            actions()
        }
    }
}

@Composable
fun ToolIcon(icon: ImageVector, description: String, onClick: () -> Unit, tint: Color = LocalContentColor.current) {
    IconButton(onClick, Modifier.size(Touch)) {
        Icon(icon, description, tint = tint, modifier = Modifier.size(23.dp))
    }
}

@Composable
fun Primary(
    label: String, modifier: Modifier = Modifier, icon: ImageVector? = null,
    enabled: Boolean = true, busy: Boolean = false, color: Color = Action, onClick: () -> Unit
) {
    val touches = remember { MutableInteractionSource() }
    Button(
        onClick, modifier.pressScale(touches).heightIn(min = 52.dp), enabled = enabled && !busy,
        interactionSource = touches, shape = CircleShape, contentPadding = PaddingValues(12.dp, 10.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Workspace,
            disabledContainerColor = Line, disabledContentColor = Steel)
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = Steel, strokeWidth = 2.dp)
        else if (icon != null) Icon(icon, null, Modifier.size(20.dp))
        if (busy || icon != null) Spacer(Modifier.width(8.dp))
        Text(label, textAlign = TextAlign.Center)
    }
}

@Composable
fun Secondary(
    label: String, modifier: Modifier = Modifier, icon: ImageVector? = null,
    enabled: Boolean = true, color: Color = Ink, onClick: () -> Unit
) {
    val touches = remember { MutableInteractionSource() }
    OutlinedButton(
        onClick, modifier.pressScale(touches).heightIn(min = Touch), enabled = enabled,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = color, containerColor = Panel),
        interactionSource = touches, shape = CircleShape, contentPadding = PaddingValues(8.dp, 10.dp),
        border = BorderStroke(1.dp, Line)
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(19.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(label, textAlign = TextAlign.Center)
    }
}

@Composable
fun Entry(
    label: String, value: String, modifier: Modifier = Modifier, error: String? = null,
    keyboard: KeyboardType = KeyboardType.Text, lines: Int = 1, onChange: (String) -> Unit
) {
    val secret = keyboard == KeyboardType.Password
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value, onValueChange = onChange, modifier = modifier.fillMaxWidth(),
        label = { Text(label) }, shape = MaterialTheme.shapes.medium,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Field, unfocusedContainerColor = Field, errorContainerColor = Field,
            unfocusedBorderColor = Line, focusedBorderColor = Signal
        ),
        singleLine = lines == 1, maxLines = lines,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        visualTransformation = if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        isError = error != null, supportingText = error?.let { { Text(it) } },
        trailingIcon = if (secret) ({
            ToolIcon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                if (visible) "Hide password" else "Show password", { visible = !visible })
        }) else null
    )
}

@Composable
fun Status(label: String, tone: Tone = Tone.Plain) {
    Text(label, Modifier.background(tone.background, CircleShape)
        .padding(horizontal = 8.dp, vertical = 4.dp), color = tone.foreground,
        style = MaterialTheme.typography.labelSmall)
}

@Composable
fun GatewayStatus(state: ConnectivityState) {
    val (title, color) = when (state) {
        ConnectivityState.CONNECTED -> "Connected" to Success
        ConnectivityState.LIMITED_CONNECTIVITY -> "Limited" to Caution
        ConnectivityState.OFFLINE -> "Offline" to Steel
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Box(Modifier.size(7.dp).background(color, androidx.compose.foundation.shape.CircleShape))
        Text(title, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

@Composable
fun Disclosure(
    label: String, expanded: Boolean, onClick: () -> Unit,
    body: @Composable ColumnScope.() -> Unit
) {
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = Touch).clickable(onClick = onClick),
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = Ink)
            ExpandArrow(expanded)
        }
        Reveal(expanded) {
            Column(Modifier.fillMaxWidth().padding(bottom = Gap),
                verticalArrangement = Arrangement.spacedBy(8.dp), content = body)
        }
    }
}

@Composable
fun BlankSlate(icon: ImageVector, title: String, hint: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(36.dp), tint = Action)
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(hint, color = Steel, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
}

@Composable
fun Notice(message: String, tone: Tone = Tone.Info, dismiss: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().background(tone.background).padding(horizontal = 16.dp)
        .semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        Text(message, Modifier.weight(1f).padding(vertical = 12.dp), color = tone.foreground,
            style = MaterialTheme.typography.bodyMedium)
        if (dismiss != null) ToolIcon(Icons.Outlined.Close, "Dismiss", dismiss, tone.foreground)
    }
}

@Composable
fun SectionTitle(title: String, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Gutter).heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), color = Signal, style = MaterialTheme.typography.labelMedium)
        trailing()
    }
}

@Composable
fun Detail(text: String, modifier: Modifier = Modifier, color: Color = Steel) {
    Text(text, modifier, color = color, style = MaterialTheme.typography.bodySmall)
}

@Composable
fun EmptyState(title: String, description: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(description, color = Steel, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun Loading(label: String) {
    Row(Modifier.fillMaxWidth().padding(Gutter), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(label, Modifier.padding(start = Gap), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun Choice(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = CircleShape
    val fill by animateColorAsState(if (selected) Action else Panel, tween(Motion.Quick), label = "Choice fill")
    val text by animateColorAsState(if (selected) Workspace else Ink, tween(Motion.Quick), label = "Choice text")
    Box(modifier.heightIn(min = Touch).background(fill, shape)
        .border(1.dp, if (selected) Action else Line, shape)
        .selectable(selected, role = Role.RadioButton, onClick = onClick).padding(8.dp),
        contentAlignment = Alignment.Center) {
        Text(label, color = text, style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center)
    }
}

@Composable
fun ConfirmAction(title: String, detail: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = { Text(detail) }, confirmButton = { Primary(action, color = Danger, onClick = onConfirm) },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

// The light falls behind the content so controls always have a solid, high-contrast surface.
fun Modifier.ambientSurface() = background(Workspace).drawWithCache {
    val top = Brush.radialGradient(
        0f to Color(0xFF292052), .55f to Color(0xFF0A1120), 1f to Workspace,
        center = Offset(size.width, -20.dp.toPx()), radius = 238.dp.toPx()
    )
    val reflection = Brush.radialGradient(
        listOf(Signal.copy(alpha = .13f), Color.Transparent),
        center = Offset(size.width * .56f, -12.dp.toPx()), radius = 151.dp.toPx()
    )
    onDrawBehind {
        drawRect(top)
        drawRect(reflection)
    }
}

// Clip opposing corners on the main panel. Lists and controls keep their softer outlines.
private object PanelShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val w = size.width
        val h = size.height
        val r = minOf(with(density) { 17.dp.toPx() }, size.minDimension / 2)
        return Outline.Generic(Path().apply {
            moveTo(r, 0f)
            lineTo(w - r, 0f)
            lineTo(w, r)
            lineTo(w, h - r)
            quadraticBezierTo(w, h, w - r, h)
            lineTo(r, h)
            lineTo(0f, h - r)
            lineTo(0f, r)
            quadraticBezierTo(0f, 0f, r, 0f)
            close()
        })
    }
}

fun Modifier.inspectionPanel() = clip(PanelShape)
    .background(Brush.linearGradient(listOf(Color(0xFF0B191B), Field, Color(0xFF0B0D18))))
    .border(1.dp, Brush.linearGradient(
        0f to Signal.copy(alpha = .55f), .35f to Line, .74f to Line, 1f to Violet.copy(alpha = .6f)
    ), PanelShape)

fun Modifier.darkRow(expanded: Boolean = false) = clip(RoundedCornerShape(14.dp)).background(Field)
    .border(1.dp, if (expanded) Signal.copy(alpha = .5f) else Line, RoundedCornerShape(14.dp))

@Composable
fun RoundTool(icon: ImageVector, label: String, action: () -> Unit) {
    IconButton(action, Modifier.size(Touch)) {
        Box(Modifier.size(38.dp).background(Ink.copy(alpha = .12f), CircleShape)
            .border(1.dp, Ink.copy(alpha = .12f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(20.dp), tint = Ink)
        }
    }
}

@Composable
fun RowSymbol(icon: ImageVector, tint: Color = Action) {
    Box(Modifier.size(40.dp).background(tint.copy(alpha = .09f), CircleShape),
        contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(20.dp), tint = tint)
    }
}
