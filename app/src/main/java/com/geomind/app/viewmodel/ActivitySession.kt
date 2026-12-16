package com.geomind.app.viewmodel

import com.geomind.app.GeoMindApplication
import com.geomind.app.data.TaskRepository
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.domain.OperationLocks
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.OcrImportCoordinator
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.PrivacyMasker
import com.geomind.app.engine.TaskUpdateResult
import com.geomind.app.service.TaskReminderScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import dagger.hilt.android.ActivityRetainedLifecycle
import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** Shared across the activity's feature ViewModels, including configuration changes. */
@ActivityRetainedScoped
internal class ActivitySession @Inject constructor(
    app: android.app.Application,
    lifecycle: ActivityRetainedLifecycle
) {
    val application = app as GeoMindApplication
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        lifecycle.addOnClearedListener { scope.cancel() }
    }

    private val db = application.database
    val masker = PrivacyMasker()
    val localParser = LocalTaskParser(masker)
    val repository = TaskRepository(db)
    val drafts = com.geomind.app.data.DraftRepository(db)
    val confirmProposal = com.geomind.app.domain.ConfirmProposalUseCase(db, repository, localParser)
    val tasks: StateFlow<List<TaskEntity>> = repository.observeTasks()
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val places: StateFlow<List<PlaceEntity>> = repository.observePlaces()
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val _pendingProposals = MutableStateFlow<List<ParsedProposalItem>>(emptyList())
    val locks = OperationLocks()
    val taskWrites = locks.writes
    val imports = locks.imports
    val ocrImports = OcrImportCoordinator(scope, imports)
    val _selectedTaskIds = MutableStateFlow<Set<Long>>(emptySet())
    val _selectedDestinationId = MutableStateFlow<Long?>(null)
    val _toastMessage = MutableStateFlow<String?>(null)

    val refreshRequests = Channel<Unit>(Channel.CONFLATED)

    suspend fun syncTaskReminder(result: TaskUpdateResult) {
        reconcileTaskReminders()
        val id = result.updatedTask.id
        if (id in _selectedTaskIds.value) {
            if (result.placeBindingCleared || result.updatedTask.isCompleted) _selectedTaskIds.value -= id
            refreshRequests.trySend(Unit)
        }
    }

    suspend fun reconcileTaskReminders() {
        if (!TaskReminderScheduler.reconcilePendingReminders(application)) {
            _toastMessage.value = "事项变更已保存，闹钟待同步"
        }
    }

}
