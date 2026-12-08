package com.devoid.keysync.ui.overlay

import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Shape

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.devoid.keysync.R

/**
 * 按键遮罩形状：默认圆形，可在设置里切成轻圆角方形。
 *
 * 落点区域跟着形状走：圆形时按内切圆取点，方形时按方遮罩取点——
 * 否则圆形按钮上会出现角落里的落点。
 */
internal object KeyVisuals {
    private val roundState = androidx.compose.runtime.mutableStateOf(true)
    private val gearState = androidx.compose.runtime.mutableStateOf(true)

    var round: Boolean
        get() = roundState.value
        set(value) { roundState.value = value }

    /** 编辑态是否显示齿轮（映射设置入口）。按钮太小、齿轮挡视线时可以临时关掉。 */
    var showGear: Boolean
        get() = gearState.value
        set(value) { gearState.value = value }
}

private val KeyShape: Shape
    get() = if (KeyVisuals.round) CircleShape else RoundedCornerShape(6.dp)


@Composable
fun CircularTextField(
    value: String,
    borderColor: Color = MaterialTheme.colorScheme.secondary,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(50.dp)
            .clip(KeyShape)
            .border(width = 1.dp, color = borderColor, KeyShape)
            .clickable(enabled = onClick != null, onClick = { onClick?.invoke() })
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f))

    ) {
        Text(
            value,
            modifier = Modifier
                .wrapContentSize()
                .padding(4.dp)
                .align(Alignment.Center), style = MaterialTheme.typography.bodyMedium.copy(
                color = MaterialTheme.colorScheme.inverseSurface,
            )
        )
    }
}

@Composable
fun IconKey(
    modifier: Modifier = Modifier,
    background:Color=MaterialTheme.colorScheme.surface,
    borderColor: Color,
    sizeDp: androidx.compose.ui.unit.Dp = 50.dp,
    onClick: (() -> Unit)?,
    icon: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .size(sizeDp), contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(KeyShape)
                .border(1.dp, borderColor, KeyShape)
                .background(background.copy(alpha = 0.5f))
                .clickable (enabled = onClick!=null, onClick = onClick?:{}),
            contentAlignment = Alignment.Center
        ) {
            icon()
        }
    }
}

@Composable
fun BagMapKey(
    modifier: Modifier = Modifier.padding(8.dp),
    borderColor: Color = MaterialTheme.colorScheme.primary,
    text: String = "ads",
    onClick: (() -> Unit)? = null,
) {
    IconKey(modifier = modifier, borderColor = borderColor, onClick = onClick) {
        Image(
            modifier = Modifier
                .alpha(0.6f)
                .fillMaxSize()
                .padding(2.dp),
            painter = painterResource(R.drawable.bag),
            contentDescription = "pointer",
            colorFilter = ColorFilter.tint(borderColor)
        )
        Text(
            text = text,
            color = MaterialTheme.colorScheme.inverseSurface
        )
    }
}

@Composable
fun CancelKey(
    modifier: Modifier = Modifier.padding(8.dp),
    borderColor: Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit
) {
    IconKey(modifier = modifier, onClick = onClick, borderColor = borderColor) {
        Image(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
            painter = painterResource(R.drawable.cancel),
            contentDescription = "pointer",
            colorFilter = ColorFilter.tint(borderColor)
        )
    }
}

@Composable
fun MousePointer(
    modifier: Modifier = Modifier.padding(8.dp),
    borderColor: Color = MaterialTheme.colorScheme.primary,
) {
    IconKey(modifier=modifier,borderColor = borderColor, onClick = null, icon = {
        Image(
            modifier = Modifier
                .fillMaxSize()
                .padding(4.dp),
            painter = painterResource(R.drawable.move),
            contentDescription = "pointer",
            colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.secondary)
        )
    })
}

@Composable
fun FireKey(
    modifier: Modifier = Modifier.padding(8.dp),
    borderColor: Color = MaterialTheme.colorScheme.primary,
) {

    IconKey(modifier=modifier, borderColor = borderColor, onClick = null) {
        Image(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
            painter = painterResource(R.drawable.bullet),
            colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurface),
            contentDescription = "fire"
        )
    }

}

/**
 * A single-key FixedKey with a short text label rendered as the icon.
 * Used for quick-action buttons (Jump/Reload/Crouch/...) that do not need a
 * dedicated vector drawable.
 *
 * @param pressed 该键对应的物理键当前是否正被按下；按下时高亮边框与背景。
 */
@Composable
fun GenericFixedKey(
    modifier: Modifier = Modifier.padding(8.dp),
    label: String,
    iconRes: Int? = null,
    pressed: Boolean = false,
    sizeDp: androidx.compose.ui.unit.Dp = 50.dp,
    borderColor: Color = MaterialTheme.colorScheme.primary,
) {
    IconKey(
        modifier = modifier,
        borderColor = if (pressed) Color.Cyan else borderColor,
        background = if (pressed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
        sizeDp = sizeDp,
        onClick = null
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            iconRes?.let {
                Icon(painterResource(it), contentDescription = null,
                    modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
            }
            Text(
                text = label,
                color = MaterialTheme.colorScheme.onSurface,
                style = if (iconRes != null || label.length > 4) MaterialTheme.typography.labelSmall
                    else MaterialTheme.typography.titleMedium,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun WASDKeysGroup(
    modifier: Modifier = Modifier,
    onPanIconDrag: (Offset) -> Unit,
    pressedKeys: Set<Int> = emptySet(),
    editable: Boolean = true
) {
    fun wasdBorder(keyCode: Int, fallback: Color): Color =
        if (pressedKeys.contains(keyCode)) Color.Cyan else fallback

    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                // WASD 只是逻辑摇杆，游玩时不需要画出 W/A/S/D 外观；
                // 保留透明布局是为了继续测量 center / w / a / s / d，
                // 编辑态仍显示，方便拖动和调大小。
                .alpha(if (editable) 1f else 0f)
                .clip(KeyShape)
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), KeyShape)
                .background(Color.Black.copy(alpha = 0.1f))
                .padding(8.dp)
        ) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
            ) {
                CircularTextField("W", borderColor = wasdBorder(KeyEvent.KEYCODE_W, MaterialTheme.colorScheme.secondary))
                Spacer(modifier = Modifier.size(22.dp))
                CircularTextField("S", borderColor = wasdBorder(KeyEvent.KEYCODE_S, MaterialTheme.colorScheme.secondary))
            }
            Row(
                modifier = Modifier
                    .align(Alignment.Center)
            ) {
                CircularTextField("A", borderColor = wasdBorder(KeyEvent.KEYCODE_A, MaterialTheme.colorScheme.secondary))
                Spacer(modifier = Modifier.size(22.dp))
                CircularTextField("D", borderColor = wasdBorder(KeyEvent.KEYCODE_D, MaterialTheme.colorScheme.secondary))
            }

        }
        if (editable) {
        IconButton(
            onClick = {}, modifier = Modifier
                .align(Alignment.Center)
                .offset(56.dp, 56.dp)
                .size(32.dp)
                .rotate(-90f)
                .pointerInput("wasd") {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onPanIconDrag(dragAmount)
                    }
                }
        ) {
            Icon(
                painter = painterResource(R.drawable.pan_zoom),
                contentDescription = stringResource(R.string.cd_scale),
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
        }
        }
    }
}

@Composable
fun KeyCircular(
    modifier: Modifier = Modifier,
    value: String,
    borderColor: Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit,
) {
    Box(modifier = modifier.padding(8.dp)) {
        CircularTextField(value = value, borderColor, onClick = onClick)
    }
}

@Preview(showBackground = true)
@Composable
private fun PreviewCancelKEy() {
    CancelKey(){}
}

@Preview(showBackground = true)
@Composable
private fun PreviewBagMap() {
    BagMapKey(onClick = {})
}

@Preview(showBackground = true)
@Composable
private fun PreviewMousePointer() {
    MousePointer()
}

@Preview(showBackground = true)
@Composable
private fun PreviewFireKey() {
    FireKey()
}

@Preview(showBackground = true)
@Composable
private fun WASDKeysGroupPreview() {
    MaterialTheme {
        WASDKeysGroup(onPanIconDrag = {})
    }
}

@Preview(showBackground = true)
@Composable
fun KeyPreview() {
    var text = remember { mutableStateOf("?") }
    MaterialTheme {
        KeyCircular(
            value = text.value,
            onClick = {}
        )
    }
}