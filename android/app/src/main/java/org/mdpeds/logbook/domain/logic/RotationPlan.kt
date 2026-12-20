package org.mdpeds.logbook.domain.logic

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** One posting of the three-year rotation plan. */
data class RotationRow(val year: String, val area: String, val duration: String, val focus: String)

/**
 * Editable form of the ROTATION_PLAN academic document. Keys the editor does not manage
 * (for example `notes`) are carried through unchanged so a publish never drops content.
 */
data class RotationPlan(
    val rows: List<RotationRow>,
    val priorities: List<MonthlyPriority>,
    private val extra: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
) {
    /** Problems that would make the published plan inconsistent; empty when it can be published. */
    fun problems(maxMonth: Int = 72): List<String> = buildList {
        if (rows.isEmpty()) add("Add at least one rotation.")
        rows.forEachIndexed { i, r ->
            if (r.year.isBlank() || r.area.isBlank()) add("Rotation ${i + 1}: year and area are required.")
        }
        priorities.forEachIndexed { i, p ->
            if (p.priority.isBlank()) add("Priority ${i + 1}: the priority text is required.")
            if (p.fromMonth !in 1..maxMonth || p.toMonth !in 1..maxMonth || p.fromMonth > p.toMonth) {
                add("Priority ${i + 1}: months must run forwards within 1–$maxMonth.")
            }
        }
    }

    fun toJson(): JsonObject = JsonObject(
        extra + mapOf(
            "type" to JsonPrimitive(TYPE),
            "rows" to buildJsonArray {
                rows.forEach { r ->
                    add(buildJsonObject { put("year", r.year.trim()); put("area", r.area.trim()); put("duration", r.duration.trim()); put("focus", r.focus.trim()) })
                }
            },
            "monthlyPriorities" to buildJsonArray {
                priorities.sortedWith(compareBy({ it.fromMonth }, { it.toMonth })).forEach { p ->
                    add(buildJsonObject { put("year", p.year.trim()); put("fromMonth", p.fromMonth); put("toMonth", p.toMonth); put("priority", p.priority.trim()) })
                }
            },
        ),
    )

    companion object {
        const val TYPE = "ROTATION_PLAN"
        val YEARS = listOf("PGY-1", "PGY-2", "PGY-3")

        fun from(content: JsonObject?): RotationPlan {
            val c = content ?: JsonObject(emptyMap())
            val rows = c.objectList("rows").map {
                RotationRow(it.string("year").orEmpty(), it.string("area").orEmpty(), it.string("duration").orEmpty(), it.string("focus").orEmpty())
            }
            val priorities = (c["monthlyPriorities"] as? JsonArray).orEmpty().mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val from = (o["fromMonth"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
                val to = (o["toMonth"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
                MonthlyPriority(o.string("year").orEmpty(), from, to, o.string("priority").orEmpty())
            }
            return RotationPlan(rows, priorities, c - setOf("type", "rows", "monthlyPriorities"))
        }

        /** The PG year a programme month falls in (months 1–12 → PGY-1, …). */
        fun yearOf(month: Int): String = "PGY-${((month - 1) / 12 + 1).coerceIn(1, 3)}"
    }
}
