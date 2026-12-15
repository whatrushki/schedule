package app.what.schedule.features.settings.presentation.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.what.data.ui.InstitutionFavicon
import app.what.foundation.data.settings.PreferenceStorage
import app.what.foundation.data.settings.types.asDialog
import app.what.foundation.ui.Gap
import app.what.foundation.ui.Show
import app.what.foundation.ui.bclick
import app.what.foundation.ui.controllers.rememberDialogController
import app.what.schedule.data.remote.api.insts

fun PreferenceStorage.Value<String>.asInstitutionChoice(
    onBeforeChange: (String?) -> Unit = {},
    sideEffect: (String?) -> Unit
) = asDialog { value, set ->
    val dialog = rememberDialogController()
    val selected by value.collect()
    
    Column(Modifier.padding(8.dp)) {
        insts.forEach {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .bclick {
                        val targetId = it.metadata.id
                        if (selected != targetId) {
                            onBeforeChange(targetId)
                            set(targetId)
                            sideEffect(targetId)
                        }
                        dialog.close()
                    }
                    .padding(12.dp, 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                InstitutionFavicon(
                    institutionId = it.metadata.id,
                    fallbackName = it.metadata.name,
                    modifier = Modifier.size(26.dp)
                )
                Gap(12)
                Text(
                    text = it.metadata.name,
                    modifier = Modifier.weight(1f)
                )
                Gap(8)
                RadioButton(selected = selected == it.metadata.id, onClick = null)
            }
        }
    }
}