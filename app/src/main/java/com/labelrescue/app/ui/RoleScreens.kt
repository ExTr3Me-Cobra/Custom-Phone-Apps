package com.labelrescue.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.labelrescue.app.data.UserRole

/**
 * First run (DORMANT until UserRole.ROLES_ENABLED): pick Carrier or Clerk. The choice is locked;
 * only developer settings can change it, so the screen says so before confirming.
 */
@Composable
fun RoleChooserScreen(onChosen: (UserRole) -> Unit) {
    var pick by remember { mutableStateOf<UserRole?>(null) }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
        Text("How will you use Label Rescue?", style = MaterialTheme.typography.headlineSmall)
        for (r in UserRole.entries) {
            OutlinedButton(onClick = { pick = r }, modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp)) {
                Column(Modifier.fillMaxWidth()) {
                    Text(r.title, style = MaterialTheme.typography.titleLarge)
                    Text(r.blurb, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        pick?.let { r ->
            Text("This can't be changed later. Continue as ${r.title}?", style = MaterialTheme.typography.bodyLarge)
            Button(onClick = { onChosen(r) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Continue as ${r.title}") }
        }
    }
}

/** Developer settings (DORMANT): the only place the role can be changed. Clerk on the left, Carrier on the right. */
@Composable
fun RoleSetting(current: UserRole, onChange: (UserRole) -> Unit) {
    Column {
        Text("User role", style = MaterialTheme.typography.titleLarge)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Clerk", style = MaterialTheme.typography.titleMedium,
                color = if (current == UserRole.CLERK) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.material3.Switch(
                checked = current == UserRole.CARRIER,
                onCheckedChange = { onChange(if (it) UserRole.CARRIER else UserRole.CLERK) },
            )
            Text("Carrier", style = MaterialTheme.typography.titleMedium,
                color = if (current == UserRole.CARRIER) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(current.blurb, style = MaterialTheme.typography.bodySmall)
    }
}
