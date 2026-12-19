package com.blocklauncher.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Background = Color(0xFF111A16)
private val Panel = Color(0xFF233D2B)
private val Accent = Color(0xFF438C4C)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                BlockLauncherScreen()
            }
        }
    }
}

@Composable
private fun BlockLauncherScreen() {
    val versions = remember {
        mutableStateListOf("1.21.4", "1.21.1", "1.20.1", "1.19.4", "1.16.5")
    }
    var selectedVersion by remember { mutableStateOf("1.20.1") }
    var showAddVersion by remember { mutableStateOf(false) }
    var newVersion by remember { mutableStateOf("") }

    if (showAddVersion) {
        AlertDialog(
            onDismissRequest = { showAddVersion = false },
            title = { Text("Добавить версию") },
            text = {
                OutlinedTextField(
                    value = newVersion,
                    onValueChange = { newVersion = it },
                    label = { Text("Версия Minecraft") },
                    placeholder = { Text("Например, 1.21.5") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val version = newVersion.trim()
                        if (version.isNotEmpty() && version !in versions) {
                            versions.add(version)
                            selectedVersion = version
                        }
                        newVersion = ""
                        showAddVersion = false
                    }
                ) {
                    Text("Добавить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddVersion = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("🟩", fontSize = 32.sp)
                Column(modifier = Modifier.padding(start = 12.dp)) {
                    Text(
                        text = "BlockLauncher",
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "MINECRAFT JAVA LAUNCHER",
                        color = Color(0xFFB7C9BA),
                        fontSize = 10.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "Привет, игрок!",
                color = Color.White,
                fontSize = 29.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Твоя игра начинается здесь.",
                color = Color(0xFFB7C9BA),
                fontSize = 15.sp
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = Panel)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text(
                        text = "ВЫБРАННАЯ ВЕРСИЯ",
                        color = Color(0xFFB7C9BA),
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Minecraft $selectedVersion",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        versions.forEach { version ->
                            Button(
                                onClick = { selectedVersion = version },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (selectedVersion == version) Accent else Color(0xFF34463A)
                                )
                            ) {
                                Text(version, fontSize = 11.sp)
                            }
                        }
                        Button(
                            onClick = { showAddVersion = true },
                            colors = ButtonDefaults.buttonColors(containerColor = Accent),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("+", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            Button(
                onClick = { /* Game runtime will be integrated in a later milestone. */ },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Accent)
            ) {
                Text(
                    text = "ИГРАТЬ",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            Text(
                text = "Главная     •     Версии     •     Настройки",
                modifier = Modifier.align(Alignment.CenterHorizontally),
                color = Color(0xFFB7C9BA),
                fontSize = 13.sp
            )
            Text(
                text = "BlockLauncher 0.1.0 • Первый прототип",
                modifier = Modifier.align(Alignment.CenterHorizontally),
                color = Color(0xFF718477),
                fontSize = 11.sp
            )
        }
    }
}
