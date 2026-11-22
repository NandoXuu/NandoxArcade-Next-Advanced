package com.nandox.arcade.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.view.Surface
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nandox.arcade.cover.CoverRepository
import com.nandox.arcade.data.GameEntity
import kotlin.math.exp
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Estado da capa de um jogo: [loading] enquanto procura na internet; [image] quando achou. */
@Stable
class CoverUi(val loading: Boolean, val image: ImageBitmap?)

private fun decodeCover(path: String): ImageBitmap? =
    runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()

/**
 * Capa do jogo: usa o cache; se não houver, espera [debounceMs] (para não buscar a cada passo da roda)
 * e procura na internet.
 */
@Composable
fun rememberCover(game: GameEntity?, debounceMs: Long = 0L): CoverUi {
    val context = LocalContext.current
    val version = CoverRepository.version
    val state by produceState(
        initialValue = CoverUi(loading = false, image = null),
        game?.uri,
        game?.title,
        version,
    ) {
        if (game == null) {
            value = CoverUi(false, null)
            return@produceState
        }
        val cachedFile = withContext(Dispatchers.IO) { CoverRepository.cached(context, game) }
        if (cachedFile != null) {
            value = CoverUi(false, withContext(Dispatchers.IO) { decodeCover(cachedFile.absolutePath) })
            return@produceState
        }
        value = CoverUi(loading = true, image = null)
        if (debounceMs > 0) delay(debounceMs)
        val file = CoverRepository.fetch(context, game)
        value = CoverUi(false, file?.let { withContext(Dispatchers.IO) { decodeCover(it.absolutePath) } })
    }
    return state
}

/** Capa só do cache (sem rede), para as miniaturas da roda. */
@Composable
fun rememberCachedCover(game: GameEntity): ImageBitmap? {
    val context = LocalContext.current
    val version = CoverRepository.version
    val bmp by produceState<ImageBitmap?>(null, game.uri, version) {
        value = withContext(Dispatchers.IO) {
            CoverRepository.cached(context, game)?.let { decodeCover(it.absolutePath) }
        }
    }
    return bmp
}

/**
 * Inclinação do aparelho, de -1 a 1 nos dois eixos, pelo giroscópio. Integra a velocidade angular e
 * volta devagar ao centro quando o aparelho para, então funciona em qualquer posição. Sem giroscópio
 * (ex.: Android TV) o fundo flutua sozinho, bem de leve.
 */
@Composable
fun rememberTilt(): State<Offset> {
    val context = LocalContext.current
    val tilt = remember { mutableStateOf(Offset.Zero) }
    val rate = remember { floatArrayOf(0f, 0f) }
    val hasGyro = remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val gyro = sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        @Suppress("DEPRECATION")
        fun currentRotation(): Int =
            (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val wx = e.values[0]
                val wy = e.values[1]
                val (h, v) = when (currentRotation()) {
                    Surface.ROTATION_90 -> -wy to wx
                    Surface.ROTATION_180 -> -wy to -wx
                    Surface.ROTATION_270 -> wy to -wx
                    else -> wy to wx
                }
                rate[0] = h
                rate[1] = v
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (sm != null && gyro != null) {
            hasGyro.value = sm.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME)
        }
        onDispose { sm?.unregisterListener(listener) }
    }

    LaunchedEffect(Unit) {
        var last = 0L
        var x = 0f
        var y = 0f
        while (true) {
            val now = androidx.compose.runtime.withFrameNanos { it }
            val dt = if (last == 0L) 0.016f else ((now - last) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
            last = now
            if (hasGyro.value) {
                x += rate[0] * dt * 1.6f
                y += rate[1] * dt * 1.6f
                val decay = exp(-dt * 0.9f)
                x = (x * decay).coerceIn(-1f, 1f)
                y = (y * decay).coerceIn(-1f, 1f)
            } else {
                val t = now / 1_000_000_000f
                x = sin(t * 0.21f) * 0.55f
                y = sin(t * 0.17f + 1.3f) * 0.4f
            }
            tilt.value = Offset(x, y)
        }
    }
    return tilt
}

/** Capa em tela cheia, desfocada, que se mexe com o giroscópio como se tivesse profundidade. */
@Composable
fun CoverLayer(cover: ImageBitmap?, modifier: Modifier = Modifier, strength: Float = 0.7f) {
    val tilt = rememberTilt()
    val canBlur = Build.VERSION.SDK_INT >= 31
    Crossfade(cover, animationSpec = tween(700), modifier = modifier.fillMaxSize(), label = "cover") { img ->
        if (img != null) {
            Box(Modifier.fillMaxSize()) {
                Image(
                    bitmap = img,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val o = tilt.value
                            this.alpha = if (canBlur) strength else strength * 0.8f
                            scaleX = 1.28f
                            scaleY = 1.28f
                            translationX = -o.x * size.width * 0.045f
                            translationY = -o.y * size.height * 0.045f
                            rotationY = o.x * 5f
                            rotationX = -o.y * 5f
                            cameraDistance = 14f * density
                        }
                        .blur(if (canBlur) 26.dp else 0.dp),
                )
                // brilho que acompanha a inclinação: dá a sensação de superfície 3D
                Box(
                    Modifier.fillMaxSize().drawBehind {
                        val o = tilt.value
                        drawRect(
                            Brush.radialGradient(
                                listOf(Color(0x30FFFFFF), Color.Transparent),
                                center = Offset(size.width * (0.5f + o.x * 0.35f), size.height * (0.38f + o.y * 0.3f)),
                                radius = size.width * 0.7f,
                            ),
                        )
                    },
                )
            }
        }
    }
}

/** Tela de carregamento enquanto a capa é procurada na internet. */
@Composable
fun CoverLoadingOverlay(visible: Boolean, title: String, modifier: Modifier = Modifier) {
    AnimatedVisibility(visible, enter = fadeIn(tween(150)), exit = fadeOut(tween(450)), modifier = modifier) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color(0xF2090A10), Color(0xF20E0F18))))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                CircularProgressIndicator(Modifier.size(40.dp), strokeWidth = 3.dp, color = Color(0xFFB9A2FF))
                Spacer(Modifier.height(22.dp))
                Text(
                    title,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                Text("Procurando a capa na internet…", fontSize = 13.sp, color = Color(0xFFA4A5AD))
            }
        }
    }
}
