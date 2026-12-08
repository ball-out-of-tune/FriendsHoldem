package com.friendholdem.lan.ui.table

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.friendholdem.lan.ui.theme.FriendsHoldemTheme

internal data class TablePreviewFixture(
    val board: List<String>,
    val pot: Long,
    val status: String,
    val selfCards: List<String>,
)

private val activeTurnFixture = TablePreviewFixture(
    board = listOf("Ah", "Kd", "7c", "Ts"),
    pot = 3_640,
    status = "▶ YOUR TURN · 12s",
    selfCards = listOf("Qh", "Jh"),
)

@Preview(name = "Cyber table · phone", widthDp = 390, heightDp = 844, showBackground = true)
@Preview(name = "Cyber table · landscape", widthDp = 820, heightDp = 460, showBackground = true)
@Composable
private fun CyberTableFixturePreview() {
    FriendsHoldemTheme { PreviewTableFixture(activeTurnFixture) }
}

@Composable
private fun PreviewTableFixture(fixture: TablePreviewFixture) {
    Box(
        Modifier.fillMaxSize()
            .background(CyberBackground)
            .cyberTableBackdrop()
            .padding(10.dp),
    ) {
        CyberPanel(Modifier.fillMaxWidth().height(56.dp).align(Alignment.TopCenter)) {
            Row(
                Modifier.fillMaxSize().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Ⅱ SIT OUT", color = CyberTextMuted, fontSize = 11.sp)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("NIGHT CITY // 042", color = CyberText, fontWeight = FontWeight.Black)
                    Text("◆ 50 / 100", color = CyberCyan, fontSize = 10.sp)
                }
                Text("◉ SOUND   ▣ CHAT", color = CyberMagenta, fontSize = 11.sp)
            }
        }
        Surface(
            modifier = Modifier.align(Alignment.Center).fillMaxWidth(.82f).height(245.dp),
            color = Color(0xFF071225),
            shape = RoundedCornerShape(120.dp),
            border = androidx.compose.foundation.BorderStroke(2.dp, CyberCyan.copy(alpha = .72f)),
        ) {
            Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("◉ POT ${fixture.pot}", color = CyberGold, fontWeight = FontWeight.Black)
                Spacer(Modifier.height(8.dp))
                AnimatedBoard(42L, fixture.board, compact = false)
                Spacer(Modifier.height(8.dp))
                Text(fixture.status, color = CyberCyan, style = MaterialTheme.typography.labelMedium)
            }
        }
        CyberPanel(
            Modifier.fillMaxWidth().height(112.dp).align(Alignment.BottomCenter),
            accent = CyberPurple,
        ) {
            Row(
                Modifier.fillMaxSize().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    fixture.selfCards.forEach { HoleCardFace(it) }
                }
                Column {
                    Text("NEO_77", color = CyberText, fontWeight = FontWeight.Black)
                    Text("◉ STACK 8,420", color = CyberGold)
                    Text("▶ RAISE TO 800", color = CyberMagenta, fontSize = 12.sp)
                }
            }
        }
    }
}
