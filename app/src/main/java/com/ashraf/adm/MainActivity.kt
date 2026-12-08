package com.ashraf.adm

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Background = Color(0xFF0B1020)
private val Panel = Color(0xFF151D31)
private val PanelLight = Color(0xFF1D2940)
private val Accent = Color(0xFF5B8CFF)
private val Muted = Color(0xFF91A0B8)
private val White = Color(0xFFF4F7FF)
private val Green = Color(0xFF36D69A)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Accent,
                    background = Background,
                    surface = Panel,
                    onBackground = White,
                    onSurface = White
                )
            ) {
                AdmHomeScreen()
            }
        }
    }
}

@Composable
private fun AdmHomeScreen() {
    var url by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf("All") }
    var selectedTab by remember { mutableStateOf("Downloads") }
    var message by remember { mutableStateOf<String?>(null) }

    val filters = listOf("All", "Downloading", "Completed")

    Scaffold(
        containerColor = Background,
        snackbarHost = {
            SnackbarHost(hostState = remember { SnackbarHostState() })
        },
        bottomBar = {
            NavigationBar(
                containerColor = Panel,
                contentColor = White
            ) {
                listOf(
                    "Downloads" to "↓",
                    "Browser" to "◎",
                    "Files" to "▤",
                    "Settings" to "⚙"
                ).forEach { (name, symbol) ->
                    NavigationBarItem(
                        selected = selectedTab == name,
                        onClick = {
                            selectedTab = name
                            if (name != "Downloads") {
                                message = "$name section will be added in a later step"
                            }
                        },
                        icon = {
                            Text(symbol, fontSize = 21.sp)
                        },
                        label = {
                            Text(name, fontSize = 11.sp)
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Accent,
                            selectedTextColor = Accent,
                            indicatorColor = Accent.copy(alpha = 0.15f),
                            unselectedIconColor = Muted,
                            unselectedTextColor = Muted
                        )
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Background)
                .padding(padding)
                .padding(horizontal = 18.dp)
        ) {
            Spacer(Modifier.height(18.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .background(Accent, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "A",
                        color = Color.White,
                        fontSize = 27.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "ADM 2.0",
                        color = White,
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Advanced Download Manager",
                        color = Muted,
                        fontSize = 12.sp
                    )
                }

                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .background(Panel, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text("⚙", color = White, fontSize = 20.sp)
                }
            }

            Spacer(Modifier.height(24.dp))

            Text(
                "Your downloads",
                color = White,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(13.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SummaryCard(
                    title = "ACTIVE",
                    value = "0",
                    detail = "No active downloads",
                    modifier = Modifier.weight(1f),
                    accent = Accent
                )
                SummaryCard(
                    title = "IN QUEUE",
                    value = "0",
                    detail = "Waiting to start",
                    modifier = Modifier.weight(1f),
                    accent = Green
                )
            }

            Spacer(Modifier.height(22.dp))

            Text(
                "Add new download",
                color = White,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Panel, RoundedCornerShape(16.dp))
                    .padding(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("↗", color = Muted, fontSize = 21.sp)
                Spacer(Modifier.width(8.dp))

                TextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            "Paste download URL",
                            color = Muted,
                            fontSize = 14.sp
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri
                    ),
                    colors = TextFieldDefaults.colors(
                        focusedTextColor = White,
                        unfocusedTextColor = White,
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        cursorColor = Accent
                    )
                )
            }

            Spacer(Modifier.height(10.dp))

            Button(
                onClick = {
                    message = when {
                        url.isBlank() -> "Please enter a download URL"
                        !url.trim().startsWith("http://") &&
                            !url.trim().startsWith("https://") ->
                            "Please enter a valid HTTP or HTTPS URL"
                        else ->
                            "Download engine will be connected in the next step"
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Accent
                )
            ) {
                Text(
                    "+  Add to Queue",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            message?.let {
                Text(
                    it,
                    color = if (it.startsWith("Download engine")) Green else Muted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            Spacer(Modifier.height(24.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Download list",
                    color = White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Text("0 files", color = Muted, fontSize = 12.sp)
            }

            Spacer(Modifier.height(12.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                filters.forEach { filter ->
                    FilterChip(
                        selected = selectedFilter == filter,
                        onClick = { selectedFilter = filter },
                        label = { Text(filter, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Accent.copy(alpha = 0.2f),
                            selectedLabelColor = White,
                            labelColor = Muted
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selectedFilter == filter,
                            borderColor = PanelLight,
                            selectedBorderColor = Accent
                        )
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(Panel, RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(24.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(76.dp)
                            .background(
                                Accent.copy(alpha = 0.13f),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("↓", color = Accent, fontSize = 38.sp)
                    }

                    Spacer(Modifier.height(16.dp))

                    Text(
                        "No downloads yet",
                        color = White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    )

                    Spacer(Modifier.height(7.dp))

                    Text(
                        "Your downloaded files will appear here.\nPaste a link above to get started.",
                        color = Muted,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 20.sp
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun SummaryCard(
    title: String,
    value: String,
    detail: String,
    modifier: Modifier = Modifier,
    accent: Color
) {
    Column(
        modifier = modifier
            .background(Panel, RoundedCornerShape(16.dp))
            .padding(15.dp)
    ) {
        Text(
            title,
            color = Muted,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp
        )
        Spacer(Modifier.height(7.dp))
        Text(
            value,
            color = accent,
            fontSize = 29.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(3.dp))
        Text(detail, color = Muted, fontSize = 10.sp)
    }
}
