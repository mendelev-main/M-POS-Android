package com.mendelev.mpos.core.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable internal fun TerminalJsonBody(sections: List<Pair<String, String>>) {
    Column(Modifier.fillMaxWidth().heightIn(max=340.dp).verticalScroll(rememberScrollState()),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        sections.forEach { (title, json) ->
            Text(title, style=MaterialTheme.typography.titleSmall)
            Surface(shape=MaterialTheme.shapes.medium, color=MaterialTheme.colorScheme.surfaceVariant) {
                Text(json, Modifier.fillMaxWidth().padding(12.dp), style=MaterialTheme.typography.bodySmall,
                    fontFamily=androidx.compose.ui.text.font.FontFamily.Monospace)
            }
        }
    }
}
