package com.mendelev.mpos.feature.staff

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.mendelev.mpos.core.ui.MposNotice
import com.mendelev.mpos.core.ui.MposPosControl
import com.mendelev.mpos.core.ui.MposWebActions
import com.mendelev.mpos.core.ui.MposWebField
import com.mendelev.mpos.core.ui.MposWebModal
import com.mendelev.mpos.core.ui.PosControl

@Composable
internal fun EmployeeEditorDialog(
    isNew: Boolean,
    name: String,
    phone: String,
    onNameChange: (String) -> Unit,
    onPhoneChange: (String) -> Unit,
    onClose: () -> Unit,
    onSave: () -> Unit,
    enabled: Boolean,
    error: String?,
    identityEditable: Boolean = true,
    onDelete: (() -> Unit)? = null,
    extraFields: @Composable ColumnScope.() -> Unit = {},
) {
    MposWebModal(if (isNew) "Новый сотрудник" else "Сотрудник", onClose, enabled, wide = true) {
        error?.let { MposNotice(it, true) }
        MposWebField(name, onNameChange, "ФИО", "employeeName", enabled && identityEditable,
            placeholder = "Иванов Иван Иванович")
        MposWebField(phone, onPhoneChange, "Номер телефона", "employeePhone", enabled && identityEditable,
            placeholder = "+375 XX XXX-XX-XX")
        extraFields()
        MposWebActions(onClose, if (isNew) "Добавить" else "Сохранить", onSave,
            enabled, saveEnabled = name.isNotBlank(), tag = "employeeSave")
        onDelete?.let { delete ->
            MposPosControl("Удалить", delete, Modifier.fillMaxWidth().padding(top = 10.dp).testTag("employeeDelete"),
                enabled, PosControl.Delete, height = 48.dp, radius = 16.dp)
        }
    }
}
