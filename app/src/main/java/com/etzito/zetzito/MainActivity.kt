package com.etzito.zetzito

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Ink = Color(0xFF100D18)
private val Panel = Color(0xFF1D1828)
private val Violet = Color(0xFFB78AFF)
private val Pink = Color(0xFFFF78B7)
private val Muted = Color(0xFFB8AEC5)

private val ZetzitoColors = darkColorScheme(
    primary = Violet,
    secondary = Pink,
    background = Ink,
    surface = Panel,
    onPrimary = Ink,
    onBackground = Color(0xFFF8F4FF),
    onSurface = Color(0xFFF8F4FF)
)

private enum class AppTab(val label: String, val symbol: String) {
    Discover("Descubrir", "⌕"),
    Likes("Likes", "♡"),
    Chats("Chats", "▤"),
    Profile("Perfil", "●")
}

private data class SamplePerson(
    val name: String,
    val age: Int,
    val identity: String,
    val distance: String,
    val initials: String,
    val bio: String,
    val accent: Color
)

private val samplePeople = listOf(
    SamplePerson("Alex", 26, "Hombre gay", "A 2 km", "A",
        "Fan de la música, los cafés y las buenas conversaciones.", Color(0xFF7656A8)),
    SamplePerson("Sam", 24, "Persona trans", "A 5 km", "S",
        "Me encanta conocer lugares nuevos y hacer amistades.", Color(0xFF9B557C)),
    SamplePerson("Dani", 29, "Hombre bisexual", "A 8 km", "D",
        "Cine, videojuegos y planes espontáneos.", Color(0xFF456F83))
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ZetzitoApp() }
    }
}

@Composable
private fun ZetzitoApp() {
    var selectedTab by remember { mutableStateOf(AppTab.Discover) }

    MaterialTheme(colorScheme = ZetzitoColors) {
        Scaffold(
            containerColor = Ink,
            bottomBar = {
                NavigationBar(containerColor = Panel, contentColor = Color.White) {
                    AppTab.values().forEach { tab ->
                        NavigationBarItem(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            icon = { Text(tab.symbol, fontSize = 23.sp) },
                            label = { Text(tab.label) }
                        )
                    }
                }
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                when (selectedTab) {
                    AppTab.Discover -> DiscoverScreen()
                    AppTab.Likes -> LikesScreen()
                    AppTab.Chats -> ChatsScreen()
                    AppTab.Profile -> ProfileScreen()
                }
            }
        }
    }
}

@Composable
private fun DiscoverScreen() {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Column(Modifier.padding(top = 24.dp)) {
                Text("Zetzito", color = Violet, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
                Text("Conecta con quien te mueve.", color = Muted, fontSize = 14.sp)
                Spacer(Modifier.height(18.dp))
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF26382F))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Color(0xFF69D99A)))
                    Spacer(Modifier.width(8.dp))
                    Text("Personas activas en las últimas 24 horas",
                        color = Color(0xFFB8F0CE), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Cerca de ti", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = { }) { Text("Filtros") }
            }
        }
        items(samplePeople) { person -> PersonCard(person) }
        item {
            Text("Vista de demostración · Los perfiles mostrados son ejemplos.",
                color = Muted, fontSize = 11.sp, modifier = Modifier.padding(bottom = 18.dp))
        }
    }
}

@Composable
private fun PersonCard(person: SamplePerson) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = Panel)
    ) {
        Column {
            Box(
                Modifier.fillMaxWidth().height(150.dp).background(
                    Brush.linearGradient(listOf(person.accent, Color(0xFF30243E), Color(0xFF201A2B)))
                ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier.size(86.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(person.initials, color = Color.White, fontSize = 38.sp, fontWeight = FontWeight.Bold)
                }
                Text(
                    "ACTIVO",
                    modifier = Modifier.align(Alignment.TopEnd).padding(14.dp)
                        .clip(RoundedCornerShape(50)).background(Color(0xFF26382F))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    color = Color(0xFFB8F0CE), fontSize = 10.sp, fontWeight = FontWeight.Bold
                )
            }
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(person.name + ", " + person.age, fontSize = 21.sp,
                        fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(person.distance, color = Muted, fontSize = 12.sp)
                }
                Text(person.identity, color = Violet, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                Text(person.bio, color = Muted, fontSize = 13.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { }, modifier = Modifier.weight(1f)) { Text("Ver perfil") }
                    Button(
                        onClick = { },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Violet)
                    ) { Text("♡  Me gusta") }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(title: String, message: String, symbol: String) {
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(symbol, fontSize = 48.sp, color = Violet)
        Spacer(Modifier.height(16.dp))
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(message, color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
    }
}

@Composable
private fun LikesScreen() {
    EmptyState(
        "Tus likes aparecerán aquí",
        "Cuando alguien te dé like, podrás descubrirlo desde esta sección. Ver todos tus likes podrá formar parte de Zetzito Premium.",
        "♡"
    )
}

@Composable
private fun ChatsScreen() {
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Text("Mensajes", fontSize = 28.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 18.dp, bottom = 6.dp))
        Text("Tus conversaciones se guardarán en este dispositivo.", color = Muted, fontSize = 13.sp)
        Spacer(Modifier.height(24.dp))
        EmptyState(
            "Aún no tienes conversaciones",
            "Cuando conectes con alguien y comiencen a conversar, tus chats aparecerán aquí.",
            "▤"
        )
    }
}

@Composable
private fun ProfileScreen() {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(36.dp))
        Box(
            Modifier.size(104.dp).clip(CircleShape)
                .background(Brush.linearGradient(listOf(Violet, Pink))),
            contentAlignment = Alignment.Center
        ) {
            Text("Z", fontSize = 48.sp, fontWeight = FontWeight.Bold, color = Ink)
        }
        Spacer(Modifier.height(18.dp))
        Text("Tu perfil", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("Configura cómo quieres que te conozcan.", color = Muted, fontSize = 13.sp)
        Spacer(Modifier.height(28.dp))
        ProfileOption("Editar información", "Nombre, biografía e identidad")
        ProfileOption("Mis álbumes", "Administra las fotos que compartes")
        ProfileOption("Privacidad y seguridad", "Controla quién puede ver tu contenido")
        ProfileOption("Preferencias", "Descubrimiento y notificaciones")
        Spacer(Modifier.weight(1f))
        Text("Zetzito · Versión 0.1.0 · Vista previa", color = Muted, fontSize = 11.sp)
    }
}

@Composable
private fun ProfileOption(title: String, description: String) {
    Card(
        Modifier.fillMaxWidth().padding(bottom = 10.dp),
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(3.dp))
            Text(description, color = Muted, fontSize = 12.sp)
        }
    }
}
