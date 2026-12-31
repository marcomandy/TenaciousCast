package com.tenaciouscast.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenaciouscast.app.drives.Credentials
import com.tenaciouscast.app.drives.DriveInput
import com.tenaciouscast.app.drives.DriveRepository
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.smb.SmbConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DriveForm(
    val host: String = "",
    val port: String = SmbConfig.DEFAULT_PORT.toString(),
    val share: String = "",
    val guest: Boolean = true,
    val user: String = "",
    val password: String = "",
    /** An empty password field keeps the saved password. */
    val hasSavedPassword: Boolean = false,
    val testing: Boolean = false,
    val askWarning: Boolean = false,
    val error: SourceException? = null,
    val saved: Boolean = false,
) {
    val portNumber = port.toIntOrNull()?.takeIf { it in 1..65535 }
    val canSave = !testing && host.isNotBlank() && portNumber != null && share.isNotBlank() &&
        (guest || (user.isNotBlank() && (password.isNotEmpty() || hasSavedPassword)))

    /** Does not show the credentials. */
    override fun toString() = "DriveForm"
}

class DriveFormViewModel(private val repository: DriveRepository, private val id: String?) : ViewModel() {
    val form = MutableStateFlow(DriveForm())
    private var saved: Credentials? = null

    init {
        if (id != null) viewModelScope.launch { load(id) }
    }

    private suspend fun load(id: String) {
        try {
            val drive = repository.drive(id)
            form.value = DriveForm(drive.host, drive.port.toString(), drive.share, guest = drive.credentials == null)
            val credentials = repository.credentials(drive) ?: return
            saved = credentials
            form.update { it.copy(user = credentials.user, hasSavedPassword = true) }
        } catch (e: SourceException) {
            form.update { it.copy(error = e) }
        }
    }

    /** Discards a change while the test is active. */
    fun edit(change: (DriveForm) -> DriveForm) = form.update { if (it.testing) it else change(it).copy(error = null) }

    fun save() {
        if (!form.value.canSave) return
        viewModelScope.launch {
            if (repository.smb1WarningAccepted.first()) test() else form.update { it.copy(askWarning = true) }
        }
    }

    fun answerWarning(accepted: Boolean) {
        form.update { it.copy(askWarning = false) }
        if (!accepted) return
        viewModelScope.launch {
            repository.acceptSmb1Warning()
            test()
        }
    }

    private suspend fun test() {
        val value = form.value
        if (!value.canSave) return
        form.update { it.copy(testing = true, error = null) }
        val credentials = if (value.guest) null
        else Credentials(value.user.trim(), value.password.ifEmpty { saved?.password.orEmpty() })
        val host = value.host.trim().removePrefix("smb://").trimEnd('/')
        val input = DriveInput(id, host, value.portNumber!!, value.share.trim().trim('/'), credentials)
        val error = try {
            repository.testAndSave(input)
        } catch (e: SourceException) {
            e
        }
        form.update { it.copy(testing = false, error = error, saved = error == null) }
    }
}
