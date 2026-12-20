package org.mdpeds.logbook.ui.hod

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.mdpeds.logbook.data.LogbookRepository
import org.mdpeds.logbook.domain.logic.MonthlyPriority
import org.mdpeds.logbook.domain.logic.RotationPlan
import org.mdpeds.logbook.domain.logic.RotationRow
import org.mdpeds.logbook.domain.model.Competency
import org.mdpeds.logbook.ui.common.BaseViewModel
import org.mdpeds.logbook.ui.common.userMessage
import org.mdpeds.logbook.ui.components.Banner
import org.mdpeds.logbook.ui.components.CollectMessages
import org.mdpeds.logbook.ui.components.ConfirmDialog
import org.mdpeds.logbook.ui.components.DropdownField
import org.mdpeds.logbook.ui.components.EmptyState
import org.mdpeds.logbook.ui.components.ErrorBox
import org.mdpeds.logbook.ui.components.InfoCard
import org.mdpeds.logbook.ui.components.LoadingBox
import org.mdpeds.logbook.ui.components.ScreenList
import org.mdpeds.logbook.ui.components.SectionTitle
import org.mdpeds.logbook.ui.components.TextInput
import org.mdpeds.logbook.ui.components.Tone
import org.mdpeds.logbook.ui.nav.AppScreen
import org.mdpeds.logbook.ui.nav.appNav
import javax.inject.Inject

// ================================================================== rotation plan editor

/** Editable draft of the three-year rotation plan; published as a new document version. */
@HiltViewModel
class RotationPlanViewModel @Inject constructor(repo: LogbookRepository) : BaseViewModel(repo) {
    sealed interface Load {
        data object Loading : Load
        data class Failed(val message: String) : Load
        data class Ready(val versionNo: Int) : Load
    }

    private val _load = MutableStateFlow<Load>(Load.Loading)
    val load = _load.asStateFlow()
    private val _plan = MutableStateFlow(RotationPlan(emptyList(), emptyList()))
    val plan = _plan.asStateFlow()
    private val _dirty = MutableStateFlow(false)
    val dirty = _dirty.asStateFlow()
    private var maxMonth = 36

    fun start() {
        if (_load.value is Load.Ready) return
        action {
            try {
                val ref = repo.refreshReference()
                maxMonth = repo.settings().programmeDurationMonths.coerceAtLeast(12)
                val doc = ref.documents.firstOrNull { it.code == RotationPlan.TYPE }
                _plan.value = RotationPlan.from(doc?.content)
                _load.value = Load.Ready(doc?.versionNo ?: 0)
            } catch (e: Exception) {
                _load.value = Load.Failed(e.userMessage())
            }
        }
    }

    fun retry() {
        _load.value = Load.Loading
        start()
    }

    private fun update(transform: (RotationPlan) -> RotationPlan) {
        _plan.value = transform(_plan.value)
        _dirty.value = true
    }

    fun saveRow(index: Int?, row: RotationRow) = update { p ->
        val rows = p.rows.toMutableList()
        if (index == null) rows += row else rows[index] = row
        p.copy(rows = rows.sortedBy { RotationPlan.YEARS.indexOf(it.year).let { i -> if (i < 0) 99 else i } })
    }

    fun deleteRow(index: Int) = update { p -> p.copy(rows = p.rows.filterIndexed { i, _ -> i != index }) }

    fun savePriority(index: Int?, priority: MonthlyPriority) = update { p ->
        val list = p.priorities.toMutableList()
        if (index == null) list += priority else list[index] = priority
        p.copy(priorities = list.sortedWith(compareBy({ it.fromMonth }, { it.toMonth })))
    }

    fun deletePriority(index: Int) = update { p -> p.copy(priorities = p.priorities.filterIndexed { i, _ -> i != index }) }

    fun problems(): List<String> = _plan.value.problems(maxMonth)

    fun publish(notes: String?, onDone: () -> Unit) = action(success = "Rotation plan published", onSuccess = onDone) {
        val issues = problems()
        require(issues.isEmpty()) { issues.first() }
        repo.online { publishDocument(RotationPlan.TYPE, _plan.value.toJson(), null, null, notes ?: "Rotation plan updated") }
        repo.refreshReference()
        _dirty.value = false
    }

    val programmeMonths: Int get() = maxMonth
}

@Composable
fun RotationPlanEditorScreen() {
    val nav = appNav
    val vm: RotationPlanViewModel = hiltViewModel()
    LaunchedEffect(Unit) { vm.start() }
    CollectMessages(vm.messages) { nav.snackbar.showSnackbar(it) }
    val load by vm.load.collectAsStateWithLifecycle()
    val plan by vm.plan.collectAsStateWithLifecycle()
    val dirty by vm.dirty.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var rowEdit by remember { mutableStateOf<Pair<Int?, RotationRow>?>(null) }
    var priorityEdit by remember { mutableStateOf<Pair<Int?, MonthlyPriority>?>(null) }
    var publishing by rememberSaveable { mutableStateOf(false) }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = dirty) { confirmLeave = true }

    AppScreen(
        "Edit rotation plan",
        subtitle = (load as? RotationPlanViewModel.Load.Ready)?.let { "Current version ${it.versionNo}" },
        onBack = { if (dirty) confirmLeave = true else nav.back() },
    ) { pad ->
        Box(Modifier.padding(pad)) {
            when (val l = load) {
                RotationPlanViewModel.Load.Loading -> LoadingBox()
                is RotationPlanViewModel.Load.Failed -> ErrorBox(l.message, offline = false, onRetry = vm::retry)
                is RotationPlanViewModel.Load.Ready -> ScreenList {
                    item {
                        Text(
                            "Changes stay on this screen until you publish. Publishing creates a new version for all users; earlier versions are kept for the audit trail.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SectionTitle("Rotations", Modifier.weight(1f))
                            OutlinedButton(onClick = { rowEdit = null to RotationRow("PGY-1", "", "", "") }, enabled = !busy, modifier = Modifier.testTag("addRotation")) {
                                Icon(Icons.Filled.Add, null); Text("Add rotation")
                            }
                        }
                    }
                    if (plan.rows.isEmpty()) item { EmptyState("No rotations yet", "Add the postings for each PG year.") }
                    plan.rows.withIndex().groupBy { it.value.year.ifBlank { "Unassigned" } }.forEach { (year, rows) ->
                        item(key = "year:$year") {
                            InfoCard {
                                SectionTitle(year)
                                rows.forEach { (i, r) ->
                                    TextButton(onClick = { rowEdit = i to r }, modifier = Modifier.fillMaxWidth()) {
                                        Column(Modifier.fillMaxWidth()) {
                                            Text(r.area, style = MaterialTheme.typography.titleSmall)
                                            Text(listOf(r.duration, r.focus).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SectionTitle("Month-wise priorities", Modifier.weight(1f))
                            OutlinedButton(
                                onClick = {
                                    val next = (plan.priorities.maxOfOrNull { it.toMonth } ?: 0) + 1
                                    val from = next.coerceAtMost(vm.programmeMonths)
                                    priorityEdit = null to MonthlyPriority(RotationPlan.yearOf(from), from, from, "")
                                },
                                enabled = !busy, modifier = Modifier.testTag("addPriority"),
                            ) { Icon(Icons.Filled.Add, null); Text("Add") }
                        }
                    }
                    if (plan.priorities.isEmpty()) item { EmptyState("No month-wise priorities", "Residents see these on their monthly assessment.") }
                    plan.priorities.forEachIndexed { i, p ->
                        item(key = "pr:$i") {
                            InfoCard(onClick = { priorityEdit = i to p }) {
                                Text("${p.year} · Months ${p.fromMonth}–${p.toMonth}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                Text(p.priority, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    item {
                        val issues = vm.problems()
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (dirty && issues.isNotEmpty()) Banner(issues.joinToString("\n"), Tone.RETURNED, title = "Fix before publishing")
                            Button(
                                onClick = { publishing = true }, enabled = !busy && dirty && issues.isEmpty(),
                                modifier = Modifier.fillMaxWidth().testTag("publishRotation"),
                            ) { Text(if (dirty) "Publish new version" else "No changes to publish") }
                        }
                    }
                }
            }
        }
    }

    rowEdit?.let { (index, row) ->
        RotationRowDialog(
            row, isNew = index == null, onDismiss = { rowEdit = null },
            onDelete = index?.let { i -> { vm.deleteRow(i); rowEdit = null } },
        ) { vm.saveRow(index, it); rowEdit = null }
    }
    priorityEdit?.let { (index, p) ->
        PriorityDialog(
            p, maxMonth = vm.programmeMonths, isNew = index == null, onDismiss = { priorityEdit = null },
            onDelete = index?.let { i -> { vm.deletePriority(i); priorityEdit = null } },
        ) { vm.savePriority(index, it); priorityEdit = null }
    }
    if (publishing) {
        var notes by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { publishing = false },
            title = { Text("Publish rotation plan?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Residents and faculty will see the new version after their next refresh.")
                    TextInput("Version note (optional, HOD only)", notes, { notes = it })
                }
            },
            confirmButton = {
                Button(onClick = { vm.publish(notes.trim().ifBlank { null }) { publishing = false } }, enabled = !busy) { Text("Publish") }
            },
            dismissButton = { TextButton(onClick = { publishing = false }) { Text("Cancel") } },
        )
    }
    if (confirmLeave) {
        ConfirmDialog(
            "Discard changes?", "Your unpublished changes to the rotation plan will be lost.", "Discard",
            onDismiss = { confirmLeave = false },
        ) { confirmLeave = false; nav.back() }
    }
}

@Composable
private fun RotationRowDialog(row: RotationRow, isNew: Boolean, onDismiss: () -> Unit, onDelete: (() -> Unit)?, onConfirm: (RotationRow) -> Unit) {
    var year by rememberSaveable { mutableStateOf(row.year.ifBlank { RotationPlan.YEARS.first() }) }
    var area by rememberSaveable { mutableStateOf(row.area) }
    var duration by rememberSaveable { mutableStateOf(row.duration) }
    var focus by rememberSaveable { mutableStateOf(row.focus) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Add rotation" else "Edit rotation") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DropdownField("PG year", year, (RotationPlan.YEARS + year).distinct().map { it to it }, { year = it })
                TextInput("Posting / area", area, { area = it }, error = if (area.isBlank()) "Required" else null)
                TextInput("Duration", duration, { duration = it }, supporting = "For example: 6–8 weeks")
                TextInput("Focus", focus, { focus = it }, singleLine = false)
                if (onDelete != null) {
                    TextButton(onClick = onDelete, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Remove rotation") }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(RotationRow(year, area.trim(), duration.trim(), focus.trim())) }, enabled = area.isNotBlank()) { Text(if (isNew) "Add" else "Done") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PriorityDialog(p: MonthlyPriority, maxMonth: Int, isNew: Boolean, onDismiss: () -> Unit, onDelete: (() -> Unit)?, onConfirm: (MonthlyPriority) -> Unit) {
    var from by rememberSaveable { mutableStateOf(p.fromMonth.toString()) }
    var to by rememberSaveable { mutableStateOf(p.toMonth.toString()) }
    var text by rememberSaveable { mutableStateOf(p.priority) }
    val f = from.toIntOrNull()
    val t = to.toIntOrNull()
    val rangeError = when {
        f == null || f !in 1..maxMonth -> "Month must be 1–$maxMonth"
        t == null || t !in 1..maxMonth -> "Month must be 1–$maxMonth"
        f > t -> "‘To’ must not be before ‘From’"
        else -> null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Add month-wise priority" else "Edit month-wise priority") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextInput("From month", from, { from = it.filter(Char::isDigit).take(2) }, Modifier.width(130.dp), keyboardType = KeyboardType.Number)
                    TextInput("To month", to, { to = it.filter(Char::isDigit).take(2) }, Modifier.width(130.dp), keyboardType = KeyboardType.Number)
                }
                rangeError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                f?.takeIf { rangeError == null }?.let { Text("PG year: ${RotationPlan.yearOf(it)}", style = MaterialTheme.typography.bodySmall) }
                TextInput("Priority", text, { text = it }, singleLine = false, minLines = 3, error = if (text.isBlank()) "Required" else null)
                if (onDelete != null) {
                    TextButton(onClick = onDelete, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Remove priority") }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(MonthlyPriority(RotationPlan.yearOf(f!!), f, t!!, text.trim())) },
                enabled = rangeError == null && text.isNotBlank(),
            ) { Text(if (isNew) "Add" else "Done") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ================================================================== competency index

/** Next free code in the department's PG-PED-nn series (or blank when codes follow another pattern). */
internal fun nextCompetencyCode(existing: List<Competency>): String {
    // Count prefixes of codes that end in a number ("PG-PED-07" -> "PG-PED-", 7, width 2).
    val counts = HashMap<String, Int>()
    val highest = HashMap<String, Int>()
    val widths = HashMap<String, Int>()
    for (c in existing) {
        val m = CODE_SERIES.matchEntire(c.code) ?: continue
        val prefix = m.groupValues[1]
        val digits = m.groupValues[2]
        counts[prefix] = (counts[prefix] ?: 0) + 1
        highest[prefix] = maxOf(highest[prefix] ?: 0, digits.toInt())
        widths[prefix] = maxOf(widths[prefix] ?: 0, digits.length)
    }
    var best: String? = null
    for ((prefix, n) in counts) if (best == null || n > (counts[best] ?: 0)) best = prefix
    if (best == null) return ""
    val next = (highest[best] ?: 0) + 1
    return best + next.toString().padStart(widths[best] ?: 1, '0')
}

private val CODE_SERIES = Regex("^(.*?)(\\d+)$")

/** Adds a competency ([existing] == null) or edits one, with retire / restore for existing ones. */
@Composable
internal fun CompetencyDialog(
    existing: Competency?,
    suggestedCode: String,
    domains: List<String>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSetActive: (Boolean) -> Unit,
    onConfirm: (code: String, title: String, domain: String, progression: String?) -> Unit,
) {
    var code by rememberSaveable { mutableStateOf(existing?.code ?: suggestedCode) }
    var title by rememberSaveable { mutableStateOf(existing?.title.orEmpty()) }
    var domain by rememberSaveable { mutableStateOf(existing?.domain.orEmpty()) }
    var progression by rememberSaveable { mutableStateOf(existing?.progression ?: "PS → PI") }
    var confirmRetire by rememberSaveable { mutableStateOf(false) }
    val codeOk = existing != null || Regex("^[A-Za-z0-9][A-Za-z0-9._-]{1,31}$").matches(code.trim())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(existing?.code ?: "Add competency") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (existing == null) {
                    TextInput("Code", code, { code = it.uppercase() }, error = if (!codeOk) "2–32 letters, digits, dots, dashes or underscores" else null)
                    Text("Added to the sign-off sheet of every resident currently in training.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (!existing.active) {
                    Banner("This competency is retired. It is hidden from the index and does not count towards certification.", Tone.DRAFT)
                }
                TextInput("Title", title, { title = it }, singleLine = false)
                TextInput("Domain", domain, { domain = it }, supporting = domains.take(6).joinToString(" · ").ifBlank { null })
                TextInput("Expected progression", progression, { progression = it })
                if (existing != null) {
                    if (existing.active) {
                        TextButton(onClick = { confirmRetire = true }, enabled = !busy, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                            Text("Retire competency")
                        }
                    } else {
                        TextButton(onClick = { onSetActive(true) }, enabled = !busy) { Text("Restore competency") }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(code.trim(), title.trim(), domain.trim(), progression.trim().ifBlank { null }) },
                enabled = !busy && codeOk && title.isNotBlank() && domain.isNotBlank(),
                modifier = Modifier.testTag("saveCompetency"),
            ) { Text(if (existing == null) "Add" else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    if (confirmRetire && existing != null) {
        ConfirmDialog(
            "Retire ${existing.code}?",
            "It will be removed from the competency index and from certification requirements. Existing sign-off records are kept and it can be restored later.",
            "Retire",
            onDismiss = { confirmRetire = false },
        ) { confirmRetire = false; onSetActive(false) }
    }
}
