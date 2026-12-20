package org.mdpeds.logbook.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mdpeds.logbook.domain.logic.MonthlyPriority
import org.mdpeds.logbook.domain.logic.RotationPlan
import org.mdpeds.logbook.domain.logic.RotationRow
import org.mdpeds.logbook.domain.model.Competency
import org.mdpeds.logbook.ui.hod.nextCompetencyCode
import java.io.File

class RotationPlanTest {
    private val bundled by lazy {
        val dir = listOf(File("../../reference-data"), File("../reference-data"), File("reference-data")).first { it.isDirectory }
        val docs = Json.parseToJsonElement(File(dir, "documents.json").readText()).jsonObject["documents"] as JsonArray
        docs.map { it.jsonObject }.first { it["code"].toString() == "\"ROTATION_PLAN\"" }["content"]!!.jsonObject
    }

    @Test fun bundledPlanRoundTripsWithoutLoss() {
        val plan = RotationPlan.from(bundled)
        assertEquals(15, plan.rows.size)
        assertEquals(9, plan.priorities.size)
        assertTrue(plan.problems().isEmpty())
        assertEquals(plan, RotationPlan.from(plan.toJson()))
    }

    @Test fun unmanagedKeysArePreservedAndPrioritiesSorted() {
        val content = Json.parseToJsonElement(
            """{"type":"ROTATION_PLAN","rows":[],"monthlyPriorities":[{"year":"PGY-2","fromMonth":13,"toMonth":18,"priority":"b"},{"year":"PGY-1","fromMonth":1,"toMonth":3,"priority":"a"}],"notes":["kept"]}""",
        ).jsonObject
        val json = RotationPlan.from(content).toJson()
        assertEquals("""["kept"]""", json["notes"].toString())
        assertEquals(listOf(1, 13), RotationPlan.from(json).priorities.map { it.fromMonth })
    }

    @Test fun problemsCatchIncompleteRowsAndBackwardMonths() {
        val bad = RotationPlan(
            rows = listOf(RotationRow("PGY-1", "", "4 weeks", "")),
            priorities = listOf(MonthlyPriority("PGY-1", 5, 3, "x"), MonthlyPriority("PGY-3", 30, 40, "y"), MonthlyPriority("PGY-1", 1, 1, " ")),
        )
        val p = bad.problems(maxMonth = 36)
        assertEquals(4, p.size)
        assertFalse(RotationPlan(emptyList(), emptyList()).problems().isEmpty())
    }

    @Test fun pgYearOfMonth() {
        assertEquals("PGY-1", RotationPlan.yearOf(12))
        assertEquals("PGY-2", RotationPlan.yearOf(13))
        assertEquals("PGY-3", RotationPlan.yearOf(36))
        assertEquals("PGY-3", RotationPlan.yearOf(48))
    }

    @Test fun nextCompetencyCodeFollowsDepartmentSeries() {
        val list = (1..22).map { Competency("PG-PED-%02d".format(it), "t", "d") } + Competency("EXTRA", "t", "d")
        assertEquals("PG-PED-23", nextCompetencyCode(list))
        assertEquals("", nextCompetencyCode(listOf(Competency("ABC", "t", "d"))))
    }
}
