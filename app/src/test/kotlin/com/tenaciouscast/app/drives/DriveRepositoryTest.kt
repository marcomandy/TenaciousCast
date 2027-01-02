package com.tenaciouscast.app.drives

import com.tenaciouscast.app.ui.DriveFormViewModel
import com.tenaciouscast.app.ui.FolderState
import com.tenaciouscast.app.ui.FolderViewModel
import com.tenaciouscast.core.DriveDiscovery
import com.tenaciouscast.core.FakeNetworkSource
import com.tenaciouscast.core.FoundDrive
import com.tenaciouscast.core.ListLog
import com.tenaciouscast.core.NetworkSource
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.SourceHealth
import com.tenaciouscast.smb.SmbConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.GeneralSecurityException
import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@OptIn(ExperimentalCoroutinesApi::class)
class DriveRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** The PC has no Android Keystore. Thus the test uses a normal AES key. */
    private var key: SecretKey? = newKey()
    private val log = ListLog()
    private val configs = mutableListOf<SmbConfig>()
    private val drive = FakeNetworkSource()
    private var health: SourceHealth = SourceHealth.Healthy
    private val file by lazy { folder.root.resolve("drives.json") }
    private val repository by lazy {
        DriveRepository(driveSettingsStore(log) { file }, AesGcmCipher { key ?: throw KeyStoreException("test") }, log) {
            configs += it
            object : NetworkSource by drive {
                override suspend fun check() = health
            }
        }
    }

    private val found = listOf(
        FoundDrive("192.168.1.2", 445, "NAS", listOf("videos", "music")),
        FoundDrive("192.168.1.3", 445, null, null),
    )
    private val discovery = object : DriveDiscovery {
        override fun search() = found.asFlow()
        override suspend fun shares(host: String, port: Int, user: String, password: String): List<String> {
            if (user != "secret-user") throw SourceException.AccessDenied("test")
            return listOf("$host/$port")
        }
    }

    private fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Before
    fun start() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun stop() = Dispatchers.resetMain()

    private fun input(id: String? = null, password: String = "secret-password") =
        DriveInput(id, "192.168.1.2", 445, "videos", Credentials("secret-user", password))

    @Test
    fun savesOnlyEncryptedCredentials() = runBlocking {
        assertNull(repository.testAndSave(input()))
        val text = file.readText()
        assertTrue("192.168.1.2" in text)
        assertFalse("secret" in text)
        assertFalse(log.lines.any { "secret" in it })
        val saved = repository.drives.first().single()
        assertEquals("secret-password", repository.credentials(saved)!!.password)
        repository.source(saved.id)
        assertEquals("secret-user", configs.last().user)
        assertFalse("secret" in configs.last().toString() + input().credentials)
    }

    @Test
    fun doesNotSaveAfterAFailedTest() = runBlocking {
        health = SourceHealth.Failed(SourceException.AccessDenied("test"))
        assertTrue(repository.testAndSave(input()) is SourceException.AccessDenied)
        assertEquals(emptyList<Drive>(), repository.drives.first())
    }

    @Test
    fun changesAndRemovesADrive() = runBlocking {
        repository.testAndSave(input())
        repository.testAndSave(DriveInput(null, "192.168.1.3", 1445, "other", null))
        val (first, second) = repository.drives.first()
        assertNull(second.credentials)
        repository.source(first.id)
        repository.testAndSave(input(first.id, "new"))
        assertEquals(listOf(first.id, second.id), repository.drives.first().map { it.id })
        repository.source(first.id)
        assertEquals("new", configs.last().password)
        repository.remove(first.id)
        assertEquals(listOf(second), repository.drives.first())
    }

    @Test
    fun theConsentStaysOnlyForTheSameShare() = runBlocking {
        repository.testAndSave(input())
        val id = repository.drives.first().single().id
        assertNull(repository.drives.first().single().writes)
        assertFalse(repository.canWrite(id))
        repository.setWrites(id, true)
        repository.testAndSave(input(id, "new"))
        assertTrue(repository.canWrite(id))
        repository.testAndSave(DriveInput(id, "192.168.1.2", 445, "other", null))
        assertNull(repository.drives.first().single().writes)
        assertFalse(repository.canWrite(id))
        assertFalse(repository.canWrite("unknown"))
    }

    @Test
    fun aLostKeyGivesAccessDenied() = runBlocking {
        repository.testAndSave(input())
        key = newKey()
        try {
            repository.source(repository.drives.first().single().id)
            throw AssertionError("Expected an error")
        } catch (e: SourceException.AccessDenied) {
            // Coroutines can copy the exception. Then the cause is one level lower.
            assertTrue(generateSequence<Throwable>(e) { it.cause }.any { it is GeneralSecurityException })
        }
    }

    @Test
    fun anErrorOfTheKeystoreDoesNotSaveTheDrive() = runBlocking {
        key = null
        try {
            repository.testAndSave(input())
            throw AssertionError("Expected an error")
        } catch (e: SourceException.Other) {
            assertEquals(emptyList<Drive>(), repository.drives.first())
        }
    }

    @Test
    fun unreadableSettingsDoNotStopTheApp() = runBlocking {
        file.writeText("{not valid")
        assertEquals(emptyList<Drive>(), repository.drives.first())
        assertTrue(log.lines.any { "drive settings are not readable" in it })
        assertNull(repository.testAndSave(input()))
        assertEquals(1, repository.drives.first().size)
    }

    @Test
    fun theFormShowsTheWarningOnlyOnce() = runBlocking {
        val first = DriveFormViewModel(repository, discovery, null)
        assertFalse(first.form.value.canSave)
        first.edit { it.copy(host = " smb://192.168.1.2/ ", share = "/videos/") }
        first.save()
        withTimeout(5000) { first.form.first { it.askWarning } }
        first.answerWarning(true)
        withTimeout(5000) { first.form.first { it.saved } }
        assertEquals("192.168.1.2", repository.drives.first().single().host)
        assertEquals("videos", repository.drives.first().single().share)
        val second = DriveFormViewModel(repository, discovery, null)
        second.edit { it.copy(host = "192.168.1.3", share = "a") }
        second.save()
        withTimeout(5000) { second.form.first { it.saved } }
        assertEquals(2, repository.drives.first().size)
    }

    @Test
    fun theFormKeepsTheSavedPassword() = runBlocking {
        repository.acceptSmb1Warning()
        repository.testAndSave(input())
        val model = DriveFormViewModel(repository, discovery, repository.drives.first().single().id)
        withTimeout(5000) { model.form.first { it.hasSavedPassword } }
        assertEquals("", model.form.value.password)
        model.edit { it.copy(share = "new") }
        model.save()
        withTimeout(5000) { model.form.first { it.saved } }
        val saved = repository.drives.first().single()
        assertEquals("new", saved.share)
        assertEquals("secret-password", repository.credentials(saved)!!.password)
    }

    @Test
    fun aFoundShareFillsInTheForm() = runBlocking {
        val model = DriveFormViewModel(repository, discovery, null)
        withTimeout(5000) { model.search.first { it.done } }
        assertEquals(found, model.search.value.drives)
        model.select(found[0], "music")
        assertTrue(model.form.value.canSave)
        assertEquals("music", model.form.value.share)
        model.select(found[1], null)
        assertFalse(model.form.value.guest)
        assertFalse(model.form.value.canConnect)
    }

    @Test
    fun showsTheSharesOnlyAfterTheWarning() = runBlocking {
        val model = DriveFormViewModel(repository, discovery, null)
        model.select(found[1], null)
        model.edit { it.copy(user = "secret-user", password = "secret-password") }
        model.showShares()
        withTimeout(5000) { model.form.first { it.askWarning } }
        assertNull(model.form.value.shares)
        model.answerWarning(true)
        val form = withTimeout(5000) { model.form.first { it.shares != null } }
        assertEquals(listOf("192.168.1.3/445"), form.shares)
        assertFalse(form.saved)
        model.edit { it.copy(user = "other") }
        model.showShares()
        assertTrue(withTimeout(5000) { model.form.first { it.error != null } }.error is SourceException.AccessDenied)
    }

    @Test
    fun aFolderShowsFoldersThenVideos() = runBlocking {
        listOf("b.mkv", "A.MP4", "notes.txt", ".b.mkv.progress.json", ".hidden/a.mkv", "Season/a.mkv").forEach {
            drive.put(it, ByteArray(1))
        }
        repository.testAndSave(input())
        val model = FolderViewModel(repository, log, repository.drives.first().single().id, "")
        val state = withTimeout(5000) { model.state.first { it != FolderState.Loading } }
        assertEquals(listOf("Season", "A.MP4", "b.mkv"), (state as FolderState.Content).entries.map { it.name })
        val missing = FolderViewModel(repository, log, repository.drives.first().single().id, "missing")
        val failed = withTimeout(5000) { missing.state.first { it != FolderState.Loading } }
        assertTrue((failed as FolderState.Failed).error is SourceException.NotFound)
    }
}
