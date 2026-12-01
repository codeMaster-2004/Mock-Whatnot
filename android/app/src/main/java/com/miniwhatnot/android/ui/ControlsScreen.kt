package com.miniwhatnot.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.miniwhatnot.android.ui.theme.Lime
import com.miniwhatnot.android.ui.theme.Muted
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ControlsScreen(onBack: () -> Unit, vm: ControlsViewModel = viewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val c = s.controls
    var limit by remember(c?.dailySpendLimitCents) { mutableStateOf(c?.dailySpendLimitCents?.let { (it / 100).toString() } ?: "") }
    LaunchedEffect(Unit) { vm.load() }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Account controls") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(20.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("These apply to your very next bid. Nothing is cached.", color = Muted)
            s.message?.let { Text(it, color = Lime, fontSize = 13.sp) }

            Section("Daily spending limit", "Counts what you've won in the last 24h plus auctions you're currently winning, across every show.")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = limit, onValueChange = { limit = it.filter(Char::isDigit) }, label = { Text("$ per day") }, placeholder = { Text("No limit") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f),
                )
                Button(onClick = { vm.setLimit(limit) }, enabled = !s.saving) { Text("Save") }
            }
            HorizontalDivider()

            val pausedUntil = c?.biddingPausedUntilMs?.takeIf { it > System.currentTimeMillis() }
            Section("Take a break", pausedUntil?.let { "Bidding paused until ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it))}" } ?: "Pause bidding for a while. Watching and chatting still work.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(15 to "15m", 60 to "1h", 1440 to "24h").forEach { (m, label) -> OutlinedButton(onClick = { vm.pause(m) }) { Text(label) } }
                if (pausedUntil != null) Button(onClick = { vm.pause(0) }) { Text("Resume") }
            }
            HorizontalDivider()

            Section("Blocked sellers", "You won't be able to bid in their shows.")
            s.sellers.forEach { seller ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = c?.blockedSellerIds?.contains(seller.id) == true, onCheckedChange = { vm.toggleBlocked(seller.id) })
                    Text("@${seller.handle}")
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, subtitle: String) = Column {
    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Text(subtitle, color = Muted, fontSize = 13.sp)
}
