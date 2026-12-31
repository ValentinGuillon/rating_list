package com.valenting.ratinglist.data.reminders

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import android.util.Log
import com.valenting.ratinglist.MainActivity
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.PreferencesRepository
import com.valenting.ratinglist.ui.screens.card.formatCardValue
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

internal enum class ReminderInactiveReason { DISABLED, ARCHIVED, NEEDS_ACTIVATION, PERMISSIONS, INVALID_DATE, COMPLETED_OR_PAST, SCHEDULING_FAILED }
internal data class ReminderDisplay(val row: ReminderRow, val time: Long?, val reason: ReminderInactiveReason?)
internal data class ReminderView(val entries: List<ReminderDisplay>, val canNotify: Boolean, val canSchedule: Boolean)

/** One persisted next-alarm plan for the whole profile. All events with the same
 * scheduled instant form one notification. The local ledger is excluded from OS
 * backup by noBackupFilesDir; DB activation keys from another installation cannot match. */
internal class ReminderRuntime private constructor(private val context: Context) {
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file = AtomicFile(File(context.noBackupFilesDir, "reminders-state.json"))
    private val deviceFile = AtomicFile(File(context.noBackupFilesDir, "reminders-device"))
    val deviceId: String = readDeviceId()
    private val repository = CollectionRepository(RatingListDatabase.get(context), reminderDeviceId = deviceId)
    private val alarms = requireNotNull(context.getSystemService(AlarmManager::class.java))
    private val notifications = requireNotNull(context.getSystemService(NotificationManager::class.java))
    private val _changes = MutableStateFlow(0L)
    val changes = _changes.asStateFlow()
    private val _requestAccess = MutableStateFlow(false)
    val requestAccess = _requestAccess.asStateFlow()
    private var started = false

    private fun readDeviceId(): String = runCatching {
        deviceFile.readFully().toString(Charsets.UTF_8).also { require(UUID.fromString(it).toString() == it) }
    }.getOrElse {
        UUID.randomUUID().toString().also { id -> writeAtomic(deviceFile, id.toByteArray(Charsets.UTF_8)) }
    }

    private fun writeAtomic(target: AtomicFile, bytes: ByteArray) {
        val stream = target.startWrite()
        try { stream.write(bytes); target.finishWrite(stream) }
        catch (e: Exception) { target.failWrite(stream); throw e }
    }
    private fun state(): JSONObject = if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists())
        JSONObject(file.readFully().toString(Charsets.UTF_8)) else JSONObject()
    private fun store(state: JSONObject) = writeAtomic(file, state.toString().toByteArray(Charsets.UTF_8))
    private fun last(state: JSONObject, activation: String): LocalDateTime? = state.optJSONObject("last")
        ?.optString(activation)?.takeIf(String::isNotEmpty)?.let(LocalDateTime::parse)
    private fun JSONObject.objects(key: String): List<JSONObject> = optJSONArray(key)?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()
    private fun encode(occurrence: ReminderOccurrence) = JSONObject().put("activation", occurrence.activation)
        .put("at", occurrence.atMillis).put("event", occurrence.event.toString())
    private fun decode(j: JSONObject) = ReminderOccurrence(j.getString("activation"), j.getLong("at"), LocalDateTime.parse(j.getString("event")))

    fun canSchedule(): Boolean = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
    fun canNotify(): Boolean = (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        notifications.areNotificationsEnabled() && notifications.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    fun offerAccess() { if (!canNotify() || !canSchedule()) _requestAccess.value = true }
    fun closeAccess() { _requestAccess.value = false }

    @Synchronized fun start() {
        if (started) return
        started = true
        scope.launch {
            repository.reminderChanges.retryWhen { cause, _ ->
                if (cause is CancellationException) false else { Log.w(TAG, "Reminder observation failed", cause); delay(2000); true }
            }.collect { safeReconcile() }
        }
    }
    fun resume() { scope.launch { safeReconcile(force = true) } }
    suspend fun activate() {
        repository.activateReminders()
        safeReconcile(force = true)
        offerAccess()
    }
    suspend fun safeReconcile(force: Boolean = false, discardPending: Boolean = false) {
        try { withContext(Dispatchers.IO) { lock.withLock { reconcile(state(), force, discardPending) } } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Log.w(TAG, "Reminder reconciliation failed", e) }
        finally { _changes.update { it + 1 } }
    }

    private fun alarmIntent(token: String? = null): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).setAction(ACTION_ALARM)
        token?.let { intent.putExtra(EXTRA_TOKEN, it) }
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
    private fun cancelAlarm() { alarms.cancel(alarmIntent()) }
    private fun validOccurrence(row: ReminderRow, event: ReminderOccurrence, state: JSONObject, zone: ZoneId): Boolean =
        row.nextOccurrence(deviceId, Instant.ofEpochMilli(event.atMillis).minusMillis(1), zone, last(state, event.activation)) == event

    private suspend fun reconcile(state: JSONObject, force: Boolean = false, discardPending: Boolean = false) {
        val now = Instant.now(); val zone = ZoneId.systemDefault()
        val rows = reminderRows(repository.reminderSnapshots())
        val byActivation = rows.mapNotNull { row -> row.entry.activation?.let { it to row } }.toMap()
        val ledger = state.optJSONObject("last") ?: JSONObject()
        val stale = ledger.keys().asSequence().filter { it !in byActivation }.toList()
        stale.forEach(ledger::remove)
        state.put("last", ledger)
        // Remove stale notification batches after a profile replacement, deletion or configuration change.
        val batches = state.objects("batches")
        val retained = batches.filter { batch ->
            batch.objects("events").any { e -> byActivation[e.getString("activation")]?.let { !it.archived && it.activated(deviceId) } == true }
        }
        batches.filterNot { it in retained }.forEach { notifications.cancel(it.getString("id"), 1) }
        state.put("batches", JSONArray(retained))
        val previous = state.optJSONObject("plan")
        if (!canNotify() || !canSchedule()) {
            cancelAlarm(); state.remove("plan"); state.put("scheduled", false); store(state); return
        }
        val planned = rows.mapNotNull { row -> row.nextOccurrence(deviceId, now, zone, row.entry.activation?.let { last(state, it) }) }
            .associateBy { it.activation }.toMutableMap()
        if (!discardPending) previous?.objects("events")?.map(::decode)?.forEach { event ->
            val row = byActivation[event.activation] ?: return@forEach
            if (event.atMillis <= now.toEpochMilli() && event.atMillis >= now.toEpochMilli() - GRACE_MILLIS && validOccurrence(row, event, state, zone))
                planned[event.activation] = event
        }
        val events = planned.values.sortedWith(compareBy<ReminderOccurrence> { it.atMillis }.thenBy { it.activation })
        if (events.isEmpty()) { cancelAlarm(); state.remove("plan"); state.put("scheduled", false); store(state); return }
        val unchanged = !discardPending && previous?.objects("events")?.map(::decode) == events
        val token = if (unchanged) requireNotNull(previous).getString("token") else UUID.randomUUID().toString()
        state.put("plan", JSONObject().put("token", token).put("events", JSONArray(events.map(::encode))))
        val needsSchedule = !unchanged || force || !state.optBoolean("scheduled")
        if (needsSchedule) state.put("scheduled", false)
        store(state) // durable plan before system scheduling; startup/boot can repair interrupted scheduling.
        if (needsSchedule) {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(events.first().atMillis, now.toEpochMilli()), alarmIntent(token))
                state.put("scheduled", true)
                store(state)
            } catch (e: SecurityException) { cancelAlarm(); Log.w(TAG, "Exact alarm access changed", e) }
        }
    }

    suspend fun deliver(token: String?) {
        try { lock.withLock {
            val state = state()
            val plan = state.optJSONObject("plan") ?: return@withLock
            if (token != plan.getString("token")) return@withLock
            val now = Instant.now(); val zone = ZoneId.systemDefault()
            val rows = reminderRows(repository.reminderSnapshots()).mapNotNull { r -> r.entry.activation?.let { it to r } }.toMap()
            if (canNotify() && canSchedule()) {
                val due = plan.objects("events").map(::decode).filter { e ->
                    e.atMillis in (now.toEpochMilli() - GRACE_MILLIS)..now.toEpochMilli() &&
                        rows[e.activation]?.let { validOccurrence(it, e, state, zone) } == true
                }
                val ledger = state.optJSONObject("last") ?: JSONObject()
                val batches = state.objects("batches").toMutableList()
                for ((at, events) in due.groupBy { it.atMillis }.toSortedMap()) {
                    // Stable ID: retrying the same group replaces its notification rather than duplicating it.
                    val id = UUID.nameUUIDFromBytes(events.joinToString(";") { "${it.activation}:${it.event}" }.toByteArray()).toString()
                    val batch = JSONObject().put("id", id).put("at", at).put("events", JSONArray(events.map(::encode)))
                    batches.removeAll { it.getString("id") == id }; batches.add(batch)
                    state.put("batches", JSONArray(batches))
                    store(state) // route exists before notification can be tapped.
                    if (notify(id, events.mapNotNull { rows[it.activation] }))
                        events.forEach { ledger.put(it.activation, it.event.toString()) }
                    else { batches.remove(batch); state.put("batches", JSONArray(batches)) }
                    state.put("last", ledger)
                    store(state)
                }
                while (batches.size > MAX_BATCHES) notifications.cancel(batches.removeAt(0).getString("id"), 1)
                state.put("batches", JSONArray(batches))
            }
            // Recompute recurring events; old missed occurrences are not replayed.
            reconcile(state, force = true, discardPending = true)
        } } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Log.w(TAG, "Reminder delivery failed", e); safeReconcile(force = true) }
        finally { _changes.update { it + 1 } }
    }

    private suspend fun notify(id: String, rows: List<ReminderRow>): Boolean {
        if (rows.isEmpty()) return false
        val prefs = PreferencesRepository(context).preferences.first()
        val locale = Locale.forLanguageTag(prefs.language.tag)
        val localized = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(locale) })
        val resources = localized.resources
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, resources.getString(R.string.reminders_title), NotificationManager.IMPORTANCE_DEFAULT))
        if (!canNotify()) return false
        val cards = rows.distinctBy { it.card.id }
        val labels = cards.map { row ->
            val s = row.snapshot
            if (s.collection.hidden) return@map resources.getString(R.string.reminders_title)
            val primary = s.primaryField(); val raw = s.cardDraft(row.card.id)[primary.id].orEmpty()
            val name = formatCardValue(primary, raw, s.choiceOptions, resources, locale, use24HourClock = prefs.use24HourClock,
                dayLabel = resources.getString(R.string.date_component_day), presentLabel = resources.getString(R.string.period_present))
                .ifBlank { resources.getString(R.string.reminder_unnamed_card) }.replace('\n', ' ').take(120)
            "${s.collection.name.take(80)}: $name"
        }
        val title = resources.getQuantityString(R.plurals.reminder_notification_count, cards.size, cards.size)
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW).setData(Uri.parse("ratinglist://reminder/$id"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val style = Notification.InboxStyle()
        labels.take(5).forEach { style.addLine(it) }
        if (labels.size > 5) style.setSummaryText(resources.getString(R.string.reminder_more_cards, labels.size - 5))
        notifications.notify(id, 1, Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_reminder)
            .setContentTitle(title).setContentText(labels.first()).setStyle(style).setContentIntent(open)
            .setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build())
        return true
    }

    suspend fun view(batchId: String?): ReminderView = withContext(Dispatchers.IO) { lock.withLock {
        val state = state(); val now = Instant.now(); val zone = ZoneId.systemDefault()
        val notify = canNotify(); val exact = canSchedule()
        val rows = reminderRows(repository.reminderSnapshots())
        val planned = state.optJSONObject("plan")?.objects("events")?.map(::decode)?.associateBy { it.activation }.orEmpty()
        val entries = if (batchId != null) {
            val batch = state.objects("batches").firstOrNull { it.getString("id") == batchId }
            val map = rows.filter { !it.archived && it.activated(deviceId) }.associateBy { it.entry.activation }
            batch?.objects("events")?.map(::decode)?.mapNotNull { event -> map[event.activation]?.let { ReminderDisplay(it, event.atMillis, null) } }.orEmpty()
        } else rows.map { row ->
            val reason = when {
                !row.config.enabled -> ReminderInactiveReason.DISABLED
                row.archived -> ReminderInactiveReason.ARCHIVED
                !row.activated(deviceId) -> ReminderInactiveReason.NEEDS_ACTIVATION
                !row.config.matchesDate(row.date) -> ReminderInactiveReason.INVALID_DATE
                else -> null
            }
            val next = if (reason == null) row.nextOccurrence(deviceId, now, zone, row.entry.activation?.let { last(state, it) }) else null
            val plannedEvent = planned[row.entry.activation]
            val scheduled = state.optBoolean("scheduled") && plannedEvent != null &&
                plannedEvent.atMillis >= now.toEpochMilli() - GRACE_MILLIS && validOccurrence(row, plannedEvent, state, zone)
            val time = if (scheduled && notify && exact) plannedEvent?.atMillis else null
            ReminderDisplay(row, if (reason == null) time else null,
                reason ?: if (time != null) null else if (next == null) ReminderInactiveReason.COMPLETED_OR_PAST
                else if (!notify || !exact) ReminderInactiveReason.PERMISSIONS else ReminderInactiveReason.SCHEDULING_FAILED)
        }
        ReminderView(entries, notify, exact)
    } }

    companion object {
        const val ACTION_ALARM = "com.valenting.ratinglist.REMINDER_ALARM"
        const val EXTRA_TOKEN = "reminder-plan-token"
        const val CHANNEL = "date-reminders"
        private const val TAG = "RatingListReminders"
        private const val GRACE_MILLIS = 15 * 60 * 1000L
        private const val MAX_BATCHES = 100
        @Volatile private var instance: ReminderRuntime? = null
        fun get(context: Context): ReminderRuntime = instance ?: synchronized(this) {
            instance ?: ReminderRuntime(context.applicationContext).also { instance = it }
        }
    }
}
