package org.jarsi.betascout.ui.account

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jarsi.betascout.R
import org.jarsi.betascout.ui.components.SupportLink
import org.jarsi.betascout.ui.components.open

@Composable
internal fun SupportSection() {
    val context = LocalContext.current
    fun open(link: SupportLink) {
        if (!link.open(context)) Toast.makeText(context, R.string.support_failed, Toast.LENGTH_LONG).show()
    }

    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button) { open(SupportLink.INSTAGRAM) }.padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_feedback_instagram), null, tint = MaterialTheme.colorScheme.primary)
        Column {
            Text(stringResource(R.string.feedback_instagram), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.feedback_instagram_desc), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.support_title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.support_text), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for ((link, label) in listOf(
                    SupportLink.GITHUB to R.string.support_github,
                    SupportLink.COFFEE to R.string.support_coffee,
                    SupportLink.PAYPAL to R.string.support_paypal,
                )) {
                    OutlinedButton({ open(link) }, Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(label))
                    }
                }
            }
        }
    }
}
