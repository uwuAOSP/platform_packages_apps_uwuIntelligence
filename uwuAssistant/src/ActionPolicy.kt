/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** A declaration is supplied by a local tool, never by the model or the page being read. */
internal enum class Capability(val title: Int, val reusable: Boolean = true) {
    LAUNCH(R.string.access_launch),
    SETTINGS(R.string.access_settings),
    VOLUME(R.string.access_volume),
    LIGHT(R.string.access_light),
    MEDIA(R.string.access_media),
    ALARM(R.string.access_alarm),
    TIMER(R.string.access_timer),
    SEARCH(R.string.access_search),
    READ(R.string.access_read),
    NAVIGATE(R.string.access_navigate),
    INPUT(R.string.access_input, false),
    CALCULATE(R.string.access_calculate),
    REVIEW(R.string.access_review, false),
}

internal data class ActionSpec(
    val capability: Capability = Capability.REVIEW,
    val intentAction: String? = null,
    val argument: String? = null,
    val screen: ScreenGoal? = null,
)

internal enum class Outcome {
    VERIFIED,
    REQUESTED,
    HANDOFF,
    CANCELLED,
    FAILED,
}

internal data class ActionReceipt(
    val outcome: Outcome,
    val text: String,
    val target: String? = null,
    val volume: Int? = null,
) {
    fun result() =
        StepResult(
            text,
            requested = outcome == Outcome.REQUESTED,
            actualVolume = volume,
            receipt = this,
        )
}

/** A grant does not survive uninstall/reinstall, a profile change or a different intent handler. */
internal data class ActionGrant(
    val capability: Capability,
    val pkg: String,
    val installed: Long,
    val uid: Int,
) {
    val key
        get() = listOf(capability.name, pkg, installed, uid).joinToString("|")

    fun current(context: Context): Boolean =
        runCatching { forPackage(context, capability, pkg) == this }.getOrDefault(false)

    fun describe(context: Context): String {
        val pm = context.packageManager
        val name =
            if (pkg == "android") context.getString(R.string.access_device)
            else
                runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }
                    .getOrDefault(pkg)
        return context.getString(R.string.access_scoped, name, context.getString(capability.title))
    }

    companion object {
        fun forPackage(context: Context, capability: Capability, pkg: String): ActionGrant {
            val info = context.packageManager.getPackageInfo(pkg, 0)
            val app = requireNotNull(info.applicationInfo)
            require(app.enabled && app.uid >= 0)
            return ActionGrant(capability, pkg, info.firstInstallTime, app.uid)
        }

        fun parse(value: String): ActionGrant? =
            runCatching {
                    val fields = value.split('|')
                    require(fields.size == 4 && fields[1].isNotBlank())
                    ActionGrant(
                            Capability.valueOf(fields[0]),
                            fields[1],
                            fields[2].toLong(),
                            fields[3].toInt(),
                        )
                        .also { require(it.capability.reusable) }
                }
                .getOrNull()
    }
}

internal class ActionAccess(context: Context) {
    private val prefs = context.getSharedPreferences("action_access", Context.MODE_PRIVATE)
    private val keys
        get() = prefs.getStringSet("grants", null).orEmpty().toSet()

    fun all() = keys.mapNotNull(ActionGrant::parse).sortedBy { it.key }

    fun allowed(grant: ActionGrant?) =
        grant != null && grant.capability.reusable && grant.key in keys

    fun remember(grants: Collection<ActionGrant>) {
        val additions = grants.filter { it.capability.reusable }.map { it.key }
        if (additions.isNotEmpty()) prefs.edit().putStringSet("grants", keys + additions).apply()
    }

    fun revoke(grant: ActionGrant) {
        prefs.edit().putStringSet("grants", keys - grant.key).apply()
    }

    fun clear() = prefs.edit().clear().apply()
}

@Composable
internal fun AccessSettings() {
    val context = LocalContext.current
    val access = remember { ActionAccess(context) }
    var grants by remember { mutableStateOf(access.all()) }
    if (grants.isEmpty()) {
        Text(stringResource(R.string.access_empty), style = MaterialTheme.typography.bodySmall)
    }
    for (grant in grants) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(grant.describe(context), style = MaterialTheme.typography.bodyMedium)
                Text(grant.pkg, style = MaterialTheme.typography.bodySmall)
            }
            TextButton({
                access.revoke(grant)
                grants = access.all()
            }) {
                Text(stringResource(R.string.access_revoke))
            }
        }
    }
}

@Composable
internal fun GrantChoice(grant: ActionGrant, checked: Boolean, select: (Boolean) -> Unit) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, select)
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            Text(
                stringResource(R.string.access_remember, grant.describe(context)),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(grant.pkg, style = MaterialTheme.typography.bodySmall)
        }
    }
}

internal fun Context.startTaskActivity(intent: Intent) {
    if (this !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    startActivity(intent)
}
