package r3.quorum

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import r3.quorum.core.diag.TestProfiles
import r3.quorum.ui.GenerateScreen
import r3.quorum.ui.ScanDiagnoseScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                QuorumLabApp()
            }
        }
    }
}

@Composable
private fun QuorumLabApp() {
    var selectedTab by remember { mutableIntStateOf(0) }
    var inFullScreenCamera by remember { mutableStateOf(true) }
    var selectedProfile by remember { mutableStateOf(TestProfiles.SCREEN_HEX_RGB8_MED) }

    val hideBottomBar = selectedTab == 0 && inFullScreenCamera

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            if (!hideBottomBar) {
                NavigationBar {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = {
                            if (selectedTab == 0 && !inFullScreenCamera) {
                                inFullScreenCamera = true
                            } else {
                                selectedTab = 0
                            }
                        },
                        icon = { Text("◎") },
                        label = { Text("Scan & Diagnose") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = {
                            inFullScreenCamera = false
                            selectedTab = 1
                        },
                        icon = { Text("✦") },
                        label = { Text("Generate") }
                    )
                }
            }
        }
    ) { innerPadding ->
        val contentModifier = if (hideBottomBar) {
            Modifier.fillMaxSize()
        } else {
            Modifier
                .fillMaxSize()
                .padding(innerPadding)
        }
        Column(modifier = contentModifier) {
            if (selectedTab == 0) {
                ScanDiagnoseScreen(
                    selectedProfile = selectedProfile,
                    onSelectProfile = { selectedProfile = it },
                    inFullScreenCamera = inFullScreenCamera,
                    onSetFullScreenCamera = { inFullScreenCamera = it },
                    onSwitchToGenerate = {
                        inFullScreenCamera = false
                        selectedTab = 1
                    },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                GenerateScreen(
                    selectedProfile = selectedProfile,
                    onSelectProfile = { selectedProfile = it },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}
