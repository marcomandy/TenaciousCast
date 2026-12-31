package com.tenaciouscast.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenaciouscast.app.R

@Composable
fun DriveFormScreen(model: DriveFormViewModel, isNew: Boolean, onBack: () -> Unit) {
    val form by model.form.collectAsStateWithLifecycle()
    LaunchedEffect(form.saved) { if (form.saved) onBack() }

    AppScreen(stringResource(if (isNew) R.string.add_drive else R.string.edit_drive), onBack) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Field(form.host, R.string.host, KeyboardType.Uri) { model.edit { form -> form.copy(host = it) } }
            Field(form.port, R.string.port, KeyboardType.Number, isError = form.portNumber == null) {
                model.edit { form -> form.copy(port = it) }
            }
            Field(form.share, R.string.share, KeyboardType.Text) { model.edit { form -> form.copy(share = it) } }
            Row(
                Modifier.fillMaxWidth().toggleable(form.guest, role = Role.Switch) {
                    model.edit { form -> form.copy(guest = it) }
                },
                Arrangement.SpaceBetween,
                Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.guest))
                Switch(form.guest, null)
            }
            if (!form.guest) {
                Field(form.user, R.string.user, KeyboardType.Text) { model.edit { form -> form.copy(user = it) } }
                Field(
                    form.password,
                    if (form.hasSavedPassword) R.string.keep_password else R.string.password,
                    KeyboardType.Password,
                    PasswordVisualTransformation(),
                ) { model.edit { form -> form.copy(password = it) } }
            }
            form.error?.let { Text(errorText(it), color = MaterialTheme.colorScheme.error) }
            if (form.testing) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(model::save, Modifier.fillMaxWidth(), enabled = form.canSave) {
                Text(stringResource(if (form.testing) R.string.testing else R.string.test_and_save))
            }
        }
    }

    if (form.askWarning) {
        AlertDialog(
            onDismissRequest = { model.answerWarning(false) },
            title = { Text(stringResource(R.string.smb1_title)) },
            text = { Text(stringResource(R.string.smb1_text)) },
            confirmButton = { TextButton({ model.answerWarning(true) }) { Text(stringResource(R.string.continue_)) } },
            dismissButton = { TextButton({ model.answerWarning(false) }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun Field(
    value: String,
    label: Int,
    type: KeyboardType,
    transformation: VisualTransformation = VisualTransformation.None,
    isError: Boolean = false,
    onChange: (String) -> Unit,
) = OutlinedTextField(
    value = value,
    onValueChange = onChange,
    modifier = Modifier.fillMaxWidth(),
    label = { Text(stringResource(label)) },
    singleLine = true,
    isError = isError,
    visualTransformation = transformation,
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = type),
)
