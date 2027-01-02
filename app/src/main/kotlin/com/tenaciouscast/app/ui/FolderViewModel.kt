package com.tenaciouscast.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenaciouscast.app.drives.DriveRepository
import com.tenaciouscast.core.Log
import com.tenaciouscast.core.NaturalOrder
import com.tenaciouscast.core.RemoteEntry
import com.tenaciouscast.core.Retry
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.VideoFiles
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration

sealed interface FolderState {
    data object Loading : FolderState
    data class Content(val entries: List<RemoteEntry>) : FolderState
    data class Failed(val error: SourceException) : FolderState
}

class FolderViewModel(
    private val repository: DriveRepository,
    private val log: Log,
    private val driveId: String,
    private val path: String,
) : ViewModel() {
    val state = MutableStateFlow<FolderState>(FolderState.Loading)
    private var work: Job? = null

    init {
        load()
    }

    fun load() {
        work?.cancel()
        state.value = FolderState.Loading
        work = viewModelScope.launch {
            state.value = try {
                // The drive can close an idle connection. Thus one immediate new try is necessary.
                val entries = Retry(limit = Duration.ZERO).run({ log.error("Folder list failed", it) }) {
                    repository.source(driveId).list(path)
                }
                FolderState.Content(visible(entries))
            } catch (e: SourceException) {
                FolderState.Failed(e)
            }
        }
    }

    companion object {
        /** Shows folders first, then videos. Does not show hidden files and other files. */
        fun visible(entries: List<RemoteEntry>) = entries
            .filter { !it.name.startsWith(".") && (it.isDirectory || VideoFiles.isVideo(it.name, it.sizeBytes)) }
            .sortedWith(compareByDescending<RemoteEntry> { it.isDirectory }.thenBy(NaturalOrder) { it.name })
    }
}
