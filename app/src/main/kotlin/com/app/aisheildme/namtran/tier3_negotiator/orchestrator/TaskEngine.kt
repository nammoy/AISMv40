package com.app.aisheildme.namtran.tier3_negotiator.orchestrator

import com.app.aisheildme.namtran.tier3_negotiator.TaskState
import com.app.aisheildme.namtran.tier3_negotiator.TaskState.CANCELLED
import com.app.aisheildme.namtran.tier3_negotiator.TaskState.COMPLETED
import com.app.aisheildme.namtran.tier3_negotiator.TaskState.FAILED
import com.app.aisheildme.namtran.tier3_negotiator.TaskState.RUNNING
import com.app.aisheildme.namtran.tier3_negotiator.TaskState.WAITING_FOR_USER
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The task state machine:
 *
 * ```
 * RUNNING ──► WAITING_FOR_USER ──► RUNNING
 *    │               │
 *    ├──► COMPLETED  ├──► CANCELLED
 *    ├──► FAILED     └──► FAILED
 *    └──► CANCELLED
 * ```
 * COMPLETED, FAILED and CANCELLED are final.
 */
object TaskTransitions {
    private val allowed: Map<TaskState, Set<TaskState>> = mapOf(
        RUNNING to setOf(WAITING_FOR_USER, COMPLETED, FAILED, CANCELLED),
        WAITING_FOR_USER to setOf(RUNNING, CANCELLED, FAILED),
        COMPLETED to emptySet(),
        FAILED to emptySet(),
        CANCELLED to emptySet(),
    )

    fun isAllowed(from: TaskState, to: TaskState): Boolean = to in allowed.getValue(from)

    fun isFinal(state: TaskState): Boolean = allowed.getValue(state).isEmpty()
}

class IllegalTaskTransitionException(val taskId: String, val from: TaskState, val to: TaskState) :
    IllegalStateException("Task $taskId cannot go from $from to $to")

class TaskNotFoundException(val taskId: String) : NoSuchElementException("No task $taskId")

/**
 * Owns task state changes. Each task has its own lock, so two steps of the same task never run at
 * once, and every change is checked against [TaskTransitions] and saved before it takes effect.
 */
@Singleton
class TaskEngine @Inject constructor(
    private val store: TaskStore,
) {
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun create(userId: Long, title: String): TaskRecord {
        val record = TaskRecord(
            taskId = UUID.randomUUID().toString(),
            userId = userId,
            title = title,
            state = RUNNING,
        )
        store.insert(record)
        return record
    }

    /** Runs [block] holding [taskId]'s lock, with the task as currently saved. */
    suspend fun <T> withTask(taskId: String, block: suspend (TaskRecord) -> T): T {
        val lock = locks.getOrPut(taskId) { Mutex() }
        return lock.withLock {
            val record = store.get(taskId) ?: throw TaskNotFoundException(taskId)
            try {
                block(record)
            } finally {
                store.get(taskId)?.takeIf { TaskTransitions.isFinal(it.state) }?.let { locks.remove(taskId) }
            }
        }
    }

    /** Saves a change that keeps the state (routing result, context). */
    suspend fun update(record: TaskRecord, change: TaskRecord.() -> TaskRecord): TaskRecord {
        val changed = record.change()
        check(changed.state == record.state) { "Use transition() to change a task's state" }
        return store.save(changed)
    }

    /** Moves [record] to [to], applying [change] in the same save. Throws on a move the machine forbids. */
    suspend fun transition(
        record: TaskRecord,
        to: TaskState,
        change: TaskRecord.() -> TaskRecord = { this },
    ): TaskRecord {
        if (!TaskTransitions.isAllowed(record.state, to)) {
            throw IllegalTaskTransitionException(record.taskId, record.state, to)
        }
        return store.save(record.change().copy(state = to))
    }

    /**
     * After a restart: a task that was RUNNING when the app was closed can't pick up mid-step, so it
     * is marked FAILED. Tasks WAITING_FOR_USER keep their saved context and can still be answered.
     * Returns how many tasks were failed.
     */
    suspend fun recoverInterrupted(): Int {
        val interrupted = store.inState(RUNNING)
        interrupted.forEach { record ->
            withTask(record.taskId) { current ->
                if (current.state == RUNNING) {
                    transition(current, FAILED) { copy(failureReason = INTERRUPTED, pendingPrompt = null) }
                }
            }
        }
        return interrupted.size
    }

    companion object {
        const val INTERRUPTED = "The app closed before this finished. Please ask again."
    }
}
