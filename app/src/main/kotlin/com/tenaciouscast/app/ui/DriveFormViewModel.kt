package com.tenaciouscast.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenaciouscast.app.drives.Credentials
import com.tenaciouscast.app.drives.DriveInput
import com.tenaciouscast.app.drives.DriveRepository
import com.tenaciouscast.core.DriveDiscovery
import com.tenaciouscast.core.FoundDrive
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
    /** The result of "Show shares". */
    val shares: List<String>? = null,
) {
    val portNumber = port.toIntOrNull()?.takeIf { it in 1..65535 }
    val canConnect = !testing && host.isNotBlank() && portNumber != null &&
        (guest || (user.isNotBlank() && (password.isNotEmpty() || hasSavedPassword)))
    val canSave = canConnect && share.isNotBlank()

    /** Does not show the credentials. */
    override fun toString() = "DriveForm"
}

data class DriveSearch(val active: Boolean = false, val drives: List<FoundDrive> = emptyList(), val done: Boolean = false)

class DriveFormViewModel(
    private val repository: DriveRepository,
    private val discovery: DriveDiscovery,
    private val id: String?,
) : ViewModel() {
    val form = MutableStateFlow(DriveForm())
    val search = MutableStateFlow(DriveSearch())
    private var savedCredentials: Credentials? = null
    private var afterWarning: suspend () -> Unit = {}

    init {
        if (id != null) viewModelScope.launch { load(id) } else search()
    }

    fun search() {
        if (search.value.active) return
        search.value = DriveSearch(active = true)
        viewModelScope.launch {
            discovery.search().collect { found -> search.update { it.copy(drives = it.drives + found) } }
            search.update { it.copy(active = false, done = true) }
        }
    }

    /** Null [share] means that the drive needs a user name and password. */
    fun select(drive: FoundDrive, share: String?) = edit {
        it.copy(host = drive.host, port = drive.port.toString(), share = share.orEmpty(), guest = share != null, shares = null)
    }

    private suspend fun load(id: String) {
        try {
            val drive = repository.drive(id)
            form.value = DriveForm(drive.host, drive.port.toString(), drive.share, guest = drive.credentials == null)
            val credentials = repository.credentials(drive) ?: return
            savedCredentials = credentials
            form.update { it.copy(user = credentials.user, hasSavedPassword = true) }
        } catch (e: SourceException) {
            form.update { it.copy(error = e) }
        }
    }

    /** Discards a change while the test is active. */
    fun edit(change: (DriveForm) -> DriveForm) = form.update { if (it.testing) it else change(it).copy(error = null) }

    fun save() {
        if (form.value.canSave) connect(::test)
    }

    fun showShares() {
        if (form.value.canConnect) connect(::readShares)
    }

    /** Shows the warning before the app sends a password for the first time. */
    private fun connect(action: suspend () -> Unit) {
        viewModelScope.launch {
            if (repository.smb1WarningAccepted.first()) return@launch action()
            afterWarning = action
            form.update { it.copy(askWarning = true) }
        }
    }

    fun answerWarning(accepted: Boolean) {
        form.update { it.copy(askWarning = false) }
        if (!accepted) return
        viewModelScope.launch {
            repository.acceptSmb1Warning()
            afterWarning()
        }
    }

    private suspend fun readShares() {
        val value = form.value
        if (!value.canConnect) return
        form.update { it.copy(testing = true, error = null, shares = null) }
        val credentials = value.credentials()
        val result = try {
            val shares = discovery.shares(
                value.cleanHost(), value.portNumber!!, credentials?.user.orEmpty(), credentials?.password.orEmpty(),
            )
            value.copy(shares = shares)
        } catch (e: SourceException) {
            value.copy(error = e)
        }
        form.value = result
    }

    private fun DriveForm.cleanHost() = host.trim().removePrefix("smb://").trimEnd('/')

    private fun DriveForm.credentials() =
        if (guest) null else Credentials(user.trim(), password.ifEmpty { savedCredentials?.password.orEmpty() })

    private suspend fun test() {
        val value = form.value
        if (!value.canSave) return
        form.update { it.copy(testing = true, error = null) }
        val share = value.share.trim().trim('/')
        val input = DriveInput(id, value.cleanHost(), value.portNumber!!, share, value.credentials())
        val error = try {
            repository.testAndSave(input)
        } catch (e: SourceException) {
            e
        }
        form.update { it.copy(testing = false, error = error, saved = error == null) }
    }
}
