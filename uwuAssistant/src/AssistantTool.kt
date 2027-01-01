/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.view.View
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

internal fun Context.unlocked(): Boolean {
    val keyguard = getSystemService(KeyguardManager::class.java) ?: return false
    return !keyguard.isDeviceLocked && !keyguard.isKeyguardLocked
}

// Allow user-initiated still screenshots without putting the assistant in task
// thumbnails. Android protects sensitive views during a media projection.
internal fun Activity.protectTaskAndScreenSharing() {
    setRecentsScreenshotEnabled(false)
    window.decorView.contentSensitivity = View.CONTENT_SENSITIVITY_SENSITIVE
}

@Composable
internal fun ToolTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme =
        if (isSystemInDarkTheme()) dynamicDarkColorScheme(context)
        else dynamicLightColorScheme(context)
    MaterialTheme(colorScheme = scheme) { Surface(Modifier.fillMaxSize()) { content() } }
}

// Only foreground user input can open these tools. No model response, OCR result or
// restored message is interpreted as consent to capture or upload content.
internal enum class AssistantTool(val label: Int) {
    SCREEN(R.string.tool_screen),
    CAMERA(R.string.tool_photo),
    PICK(R.string.tool_gallery),
    MUSIC(R.string.tool_music);

    fun open(context: Context) {
        val intent =
            when (this) {
                CAMERA -> Intent(context, PhotoActivity::class.java).putExtra("identify", true)
                MUSIC -> Intent(context, MusicRecognitionActivity::class.java)
                SCREEN,
                PICK ->
                    Intent(context, VisionActivity::class.java).putExtra("screen", this == SCREEN)
            }
        context.startActivity(intent)
    }

    companion object {
        private val prefix = Regex("""^(?:(?:麻烦|请)?(?:你)?(?:帮我|给我|请)|please\s+|can you\s+)""")
        private val screen =
            Regex(
                """(?:圈(?:画|选|一圈)?(?:识图|搜图|搜索)|圈画(?:试图|视图)|画圈识图|圈一下|识别(?:一下)?(?:当前)?屏幕(?:上的(?:内容|文字|东西))?|提取屏幕文字|屏幕识图|circle to search|circle (?:this|the screen)|read (?:my |the )?screen|what['’]?s on (?:my |the )?screen)"""
            )
        private val camera =
            Regex(
                """(?:用相机看看这是什么|拍(?:张)?照(?:片)?(?:识[图物]|识别(?:物品)?|看看(?:这是什么)?|认一认)|打开相机识物|识别物体|看看这是什么|这是什么东西|identify (?:this|an object)|what is this|what['’]?s this|scan (?:this|an object)|(?:open |use )?(?:the )?camera to identify)"""
            )
        private val gallery =
            Regex(
                """(?:相册识图|从相册(?:选图|识图|选择图片)|识别(?:相册)?(?:照片|图片)(?:中的文字)?|提取图片文字|recognize (?:a |an )?(?:photo|image)|pick (?:a |an )?(?:photo|image)|read text from (?:a |an )?(?:photo|image))"""
            )
        private val music =
            Regex(
                """(?:听歌识曲|听一下这首歌叫什么|识别(?:一下)?(?:这首)?(?:歌|歌曲|音乐)|这(?:首歌)?是(?:哪首|什么)歌|这首歌叫什么(?:名字)?|(?:现在|正在|当前)(?:放|播放)的(?:是)?(?:哪首|什么)歌|(?:听听|听一下)这是什么歌|what(?: is|['’]?s) (?:this song|playing)|what song is (?:this|playing)|identify (?:this |the )?(?:song|music)|name (?:this |that )?(?:song|tune))"""
            )

        fun parse(input: String): AssistantTool? {
            if (input.length > 90) return null
            val text =
                input
                    .trim()
                    .trimEnd('。', '？', '?', '!', '！', '.')
                    .lowercase()
                    .replace(Regex("""\s+"""), " ")
                    .replaceFirst(prefix, "")
                    .trim()
            return when {
                screen.matches(text) -> SCREEN
                camera.matches(text) -> CAMERA
                gallery.matches(text) -> PICK
                music.matches(text) -> MUSIC
                else -> null
            }
        }
    }
}
