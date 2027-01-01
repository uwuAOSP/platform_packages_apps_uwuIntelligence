/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.animation.ValueAnimator
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.view.RoundedCorner
import android.view.Surface
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*

// The reveal is measured from the hardware key. The steady light is a field of
// independently moving colours with a narrow bright rim and a wider soft falloff.
private const val LIGHT =
    """
uniform float2 bounds;
uniform float2 origin;
uniform float radius;
uniform float time;
uniform float closing;
half4 main(float2 p) {
    float t = time;
    float s = min(bounds.x, bounds.y);
    float2 uv = p / bounds;
    float2 q = abs(p - bounds * .5) - bounds * .5 + radius;
    float d = (radius - length(max(q, float2(0.))) - min(max(q.x,q.y),0.)) / s;
    if (d < -0.001 || (t > 1.12 && d > .16)) return half4(0.);
    d = max(0., d) / (1. - .75*closing);
    float2 fromKey = (p - origin) / s;
    float reach = length(fromKey);
    float front = smoothstep(.035, .54, t) * (length(max(origin, bounds-origin)) / s + .24);
    float reveal = smoothstep(-.23,.14,front-reach) * smoothstep(0.,.09,t);
    float burst = (1. - smoothstep(.38,.96,t)) * smoothstep(.11,.37,t);
    float2 axis = bounds.x < bounds.y ? fromKey : fromKey.yx;
    float2 streak = axis * float2(2.2,.68);
    float seed = (1.-smoothstep(.17,.44,t)) * exp(-dot(streak,streak) / (.004 + .36*t));
    float phase = max(0., t-.47);
    float2 w = uv + float2(.22*sin(phase*1.52+uv.y*5.), .16*sin(phase*1.83+uv.x*4.));
    float pulse = .5+.5*sin(phase*3.2 + 5.7*w.x - 7.8*w.y + sin(phase*1.35));
    float wave = .5+.5*sin(5.*w.x+6.8*w.y-phase*1.8+1.3*sin(phase*1.6+w.y*5.));
    float warm = smoothstep(.1,1.1, w.x*.69 + .54*cos(4.4*w.y-phase*1.55) + .2*wave);
    float3 cool = mix(float3(.06,.67,1.),float3(.57,.22,1.),wave);
    float3 hot = mix(float3(1.,.025,.37),float3(1.,.65,.23),smoothstep(.53,1.,pulse));
    float3 c = mix(cool,hot,warm);
    // Broad colour washes drift apart as the initial flash recedes.
    float3 top = mix(float3(1.,.63,.26),float3(1.,.02,.36),smoothstep(.05,.89,uv.x));
    float3 bottom = mix(float3(.74,.18,1.),float3(.03,.68,1.),smoothstep(.25,1.,uv.x));
    float3 opening = mix(top,bottom,smoothstep(.03,.73,uv.y));
    opening = mix(opening,float3(.86,.25,1.),smoothstep(.68,1.04,uv.y));
    c = mix(opening,c,smoothstep(.55,1.65,t));
    c = mix(c,float3(1.,.01,.6),clamp(seed*1.45,0.,1.));
    float settle = smoothstep(.36,.84,t);
    float line = .0045 + .0055*pulse;
    float halo = .018 + .026*pulse + .012*wave;
    float rim = 1.-smoothstep(line*.52,line+.002,d);
    float blur = exp(-d/halo);
    float fog = exp(-d/(.014+.32*burst));
    float alpha = reveal * max(.9*seed, max((.57+.1*pulse)*fog*burst,
        settle*(.83*rim + (.41+.32*pulse)*blur)));
    c = mix(c, float3(1.), .12*burst + settle*(.09*blur + .26*rim));
    alpha = clamp(alpha,0.,1.) * (1.-smoothstep(.095,.16,d)*smoothstep(.69,1.1,t));
    alpha *= 1. - smoothstep(.05,1.,closing);
    return half4(c*alpha,alpha);
}
"""

@Composable
internal fun wakeClock(invocation: Int): State<Float> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val clock = remember(invocation) { mutableFloatStateOf(0f) }
    var visible by remember { mutableStateOf(false) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            visible = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(invocation, visible) {
        if (!visible) return@LaunchedEffect
        val scale = ValueAnimator.getDurationScale()
        if (scale <= 0f) {
            clock.floatValue = 1.2f
            return@LaunchedEffect
        }
        val start = withFrameNanos { it }
        val offset = clock.floatValue
        while (true) withFrameNanos { clock.floatValue = offset + (it - start) / (1e9f * scale) }
    }
    return clock
}

@Composable
internal fun Modifier.wakeLight(clock: State<Float>, exit: () -> Float = { 0f }): Modifier {
    val view = LocalView.current
    val shader = remember { RuntimeShader(LIGHT) }
    val keyY = remember {
        runCatching {
                val res =
                    view.context.packageManager.getResourcesForApplication("com.android.systemui")
                res.getDimension(
                    res.getIdentifier(
                        "physical_power_button_center_screen_location_y",
                        "dimen",
                        "com.android.systemui",
                    )
                )
            }
            .getOrNull()
    }
    return drawWithCache {
        val w = size.width
        val h = size.height
        val key = keyY?.takeIf { it in 1f..maxOf(w, h) } ?: (maxOf(w, h) * .433f)
        val radius =
            view.rootWindowInsets
                ?.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)
                ?.radius
                ?.toFloat() ?: 44.dp.toPx()
        shader.setFloatUniform("bounds", w, h)
        shader.setFloatUniform("radius", radius)
        when (view.display?.rotation) {
            Surface.ROTATION_90 -> shader.setFloatUniform("origin", key, 0f)
            Surface.ROTATION_180 -> shader.setFloatUniform("origin", 0f, h - key)
            Surface.ROTATION_270 -> shader.setFloatUniform("origin", w - key, h)
            else -> shader.setFloatUniform("origin", w, key)
        }
        val paint = Paint().apply { this.shader = shader }
        val edge = minOf(w, h) * .17f
        onDrawWithContent {
            drawContent()
            val t = clock.value
            shader.setFloatUniform("time", t)
            shader.setFloatUniform("closing", exit())
            val canvas = drawContext.canvas.nativeCanvas
            val save = canvas.save()
            if (t > 1.12f) canvas.clipOutRect(edge, edge, w - edge, h - edge)
            canvas.drawRect(0f, 0f, w, h, paint)
            canvas.restoreToCount(save)
        }
    }
}

@Composable
internal fun assistantExit(
    invocation: Int,
    settings: Boolean,
    closing: Boolean,
    dismiss: () -> Unit,
    finish: () -> Unit,
    predictiveBack: Boolean = true,
): Animatable<Float, AnimationVector1D> {
    val exit = remember(invocation) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val exiting by rememberUpdatedState(closing)
    LaunchedEffect(closing, invocation) {
        if (closing) {
            exit.animateTo(1f, tween(235, easing = FastOutSlowInEasing))
            withFrameNanos {}
            finish()
        }
    }
    if (predictiveBack) {
        PredictiveBackHandler(!settings && !closing) { events ->
            try {
                events.collect { exit.snapTo(it.progress.coerceIn(0f, 1f) * .86f) }
                dismiss()
            } catch (cancel: CancellationException) {
                if (!exiting) scope.launch { exit.animateTo(0f, tween(170)) }
                throw cancel
            }
        }
    }
    return exit
}

@Composable
internal fun Modifier.swipeDismiss(
    exit: Animatable<Float, AnimationVector1D>,
    closing: Boolean,
    dismiss: () -> Unit,
): Modifier {
    val scope = rememberCoroutineScope()
    val close by rememberUpdatedState(dismiss)
    if (closing) return this
    return pointerInput(exit) {
        var distance = 0f
        detectVerticalDragGestures(
            onDragStart = { distance = 0f },
            onDragCancel = { if (distance > 0f) scope.launch { exit.animateTo(0f, tween(170)) } },
            onDragEnd = {
                if (distance > 72.dp.toPx()) close()
                else scope.launch { exit.animateTo(0f, tween(170)) }
            },
        ) { change, delta ->
            distance = (distance + delta).coerceAtLeast(0f)
            val progress = (distance / 152.dp.toPx()).coerceIn(0f, .88f)
            scope.launch { exit.snapTo(progress) }
            change.consume()
        }
    }
}

internal fun Modifier.assistantFade(
    clock: State<Float>,
    exit: Animatable<Float, AnimationVector1D>,
) = graphicsLayer {
    val amount = FastOutSlowInEasing.transform(((clock.value - .39f) / .36f).coerceIn(0f, 1f))
    // Only the entrance scales. Shrinking on exit makes the top of a tall reply drop.
    scaleX = .98f + .02f * amount
    scaleY = scaleX
    alpha = amount * (1f - exit.value * 1.45f).coerceIn(0f, 1f)
}
