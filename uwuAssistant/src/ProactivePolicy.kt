/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import org.json.JSONObject

internal const val MINUTE_MS = 60_000L
internal const val HOUR_MS = 60 * MINUTE_MS

/**
 * The detail never crosses an IPC boundary. Time bounds also expire cards after clock rollbacks.
 */
internal data class AlertCard(
    val id: String,
    val kind: CardKind,
    val detail: String,
    val created: Long,
    val expires: Long,
) {
    init {
        require(id.matches(Regex("[a-z0-9_-]{1,48}")))
        require(
            detail.length <= 512 &&
                created > 0 &&
                expires in (created + 1)..(created + 24 * HOUR_MS)
        )
    }

    val key
        get() = "card_$id"

    fun active(now: Long) = now in created until expires

    fun encode(): String =
        JSONObject()
            .put("id", id)
            .put("kind", kind.name)
            .put("detail", detail)
            .put("created", created)
            .put("expires", expires)
            .toString()

    companion object {
        const val LIMIT = 8

        fun decode(value: String) =
            runCatching {
                    val o = JSONObject(value)
                    AlertCard(
                        o.getString("id"),
                        CardKind.valueOf(o.getString("kind")),
                        o.getString("detail"),
                        o.getLong("created"),
                        o.getLong("expires"),
                    )
                }
                .getOrNull()

        fun visible(cards: Collection<AlertCard>, now: Long): List<AlertCard> =
            cards
                .filter { it.active(now) }
                .sortedWith(
                    compareByDescending<AlertCard> { it.kind.priority }
                        .thenByDescending { it.created }
                )
                .distinctBy { it.id }
                .take(LIMIT)
    }
}

internal data class BusySlot(val start: Long, val end: Long) {
    fun active(at: Long) = at in start until end

    val warnAt
        get() = start - 10 * MINUTE_MS

    fun relevant(at: Long) = at in warnAt until end

    companion object {
        /** Only busy time is used. Merge touching meetings to avoid a brief volume spike. */
        fun ongoing(slots: List<BusySlot>, now: Long): BusySlot? {
            var result: BusySlot? = null
            for (slot in slots.sortedBy { it.start }) {
                val current = result
                if (current == null) {
                    if (slot.active(now)) result = slot
                } else if (slot.start <= current.end)
                    result = current.copy(end = maxOf(current.end, slot.end))
                else break
            }
            return result
        }
    }
}

internal data class VolumeLease(
    val from: Int,
    val applied: Int,
    val speaker: Int,
    val boot: Int,
    val until: Long,
) {
    fun canRestore(now: Long, volume: Int, route: Int, currentBoot: Int) =
        boot >= 0 &&
            boot == currentBoot &&
            speaker == route &&
            volume == applied &&
            from > applied &&
            applied >= 0 &&
            now <= until + HOUR_MS

    fun encode() = "$from,$applied,$speaker,$boot,$until"

    companion object {
        fun decode(raw: String?) =
            runCatching {
                    val v = requireNotNull(raw).split(',')
                    require(v.size == 5)
                    VolumeLease(
                        v[0].toInt(),
                        v[1].toInt(),
                        v[2].toInt(),
                        v[3].toInt(),
                        v[4].toLong(),
                    )
                }
                .getOrNull()
    }
}

internal data class InboxCount(val messages: Int, val emails: Int, val reminders: Int) {
    val total
        get() = messages + emails + reminders

    companion object {
        // Never consult titles, text, people, senders or remote inputs for a digest.
        fun count(categories: Sequence<String?>): InboxCount {
            var messages = 0
            var emails = 0
            var reminders = 0
            for (category in categories) {
                when (category) {
                    android.app.Notification.CATEGORY_MESSAGE -> messages++
                    android.app.Notification.CATEGORY_EMAIL -> emails++
                    android.app.Notification.CATEGORY_REMINDER -> reminders++
                }
            }
            return InboxCount(messages, emails, reminders)
        }
    }
}
