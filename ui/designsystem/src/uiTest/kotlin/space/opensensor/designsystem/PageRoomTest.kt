package space.opensensor.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals

/** What stands on a page takes its sides from the room it has, also where that is not the whole window. */
@OptIn(ExperimentalTestApi::class)
class PageRoomTest {
    @Test
    fun aNarrowPlaceKeepsTheSidesOfAPhoneAndAWideOneKeepsTheCardInTheMiddle() = renderTests {
        val cards = mutableMapOf<Int, Pair<Dp, Dp>>()
        render {
            setContent {
                val density = LocalDensity.current
                Column {
                    for (room in listOf(320, 720, 1000)) {
                        Box(Modifier.requiredWidth(room.dp)) {
                            Box(
                                Modifier.pageSides().fillMaxWidth().height(8.dp)
                                    .onGloballyPositioned { at -> cards[room] = with(density) { at.positionInParent().x.toDp() to at.size.width.toDp() } },
                            )
                        }
                    }
                }
            }
            waitForIdle()
        }
        assertEquals(mapOf(320 to (16.dp to 288.dp), 720 to (16.dp to 688.dp), 1000 to (156.dp to 688.dp)), cards.toMap())
    }
}
