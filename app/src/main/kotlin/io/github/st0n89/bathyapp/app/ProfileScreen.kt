package io.github.st0n89.bathyapp.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun ProfileScreen(vm: AppViewModel, state: AppUiState) {
    val pts = state.profile ?: return
    val st = state.profileStats ?: return
    if (pts.size < 2) return
    val context = LocalContext.current

    val csvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri -> uri?.let { vm.exportProfileCsv(context, it) } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Depth profile", style = MaterialTheme.typography.titleLarge)
        Text(
            state.gridNote ?: "Bathymetry grid",
            style = MaterialTheme.typography.labelSmall,
            maxLines = 2,
        )
        val a = state.pointA
        val b = state.pointB
        if (a != null && b != null) {
            Text(
                "A: %.5f°, %.5f°   B: %.5f°, %.5f°".format(a[0], a[1], b[0], b[1]),
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Text("Grid width: ${state.widthPx} px", style = MaterialTheme.typography.labelSmall)

        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Stat("Length", "%.1f km".format(st.lengthKm))
                Stat("Min elevation", "%.0f m".format(st.minElevation))
                Stat("Max elevation", "%.0f m".format(st.maxElevation))
                Stat("Mean", "%.0f m".format(st.meanElevation))
                Stat("Points", "${st.nValid}")
            }
        }

        ProfileChart(
            pts = pts,
            stats = st,
            modifier = Modifier.fillMaxWidth().weight(1f),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { vm.startTool(MapMode.PROFILE) },
                modifier = Modifier.weight(1f),
            ) { Text("Edit line") }
            OutlinedButton(
                onClick = { vm.startTool(MapMode.NAVIGATE) },
                modifier = Modifier.weight(1f),
            ) { Text("Map") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { csvLauncher.launch("bathyapp_profile.csv") },
                modifier = Modifier.weight(1f),
            ) { Text("CSV") }
            OutlinedButton(
                onClick = { vm.useProfileLineForSurvey() },
                modifier = Modifier.weight(1f),
            ) { Text("Use line for survey") }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color(0xFF757575))
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    }
}
