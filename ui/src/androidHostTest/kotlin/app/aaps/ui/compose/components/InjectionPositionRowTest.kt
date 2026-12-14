package app.aaps.ui.compose.components

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import app.aaps.core.interfaces.resources.TextRefIdRegistry
import app.aaps.core.ui.R as CoreUiR
import app.aaps.ui.UiStringIds
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import app.aaps.ui.R as UiR

/** The injection site is optional: an emptied field or the clear button records no position. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class InjectionPositionRowTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var clearLabel: String
    private lateinit var decreaseLabel: String

    /** Every position the row published, in order. */
    private val published = mutableListOf<Int?>()

    @Before
    fun setUp() {
        TextRefIdRegistry.register("ui") { name -> UiStringIds.idOf(name) }
        val ctx: Context = RuntimeEnvironment.getApplication()
        clearLabel = ctx.getString(UiR.string.position_clear)
        decreaseLabel = ctx.getString(CoreUiR.string.a11y_min_button_description, ctx.getString(UiR.string.position_site_label), "1")
    }

    private fun setRow(position: Int?) {
        compose.setContent {
            MaterialTheme {
                InjectionPositionRow(
                    position = position,
                    lastPosition = null,
                    onPositionChange = { published += it }
                )
            }
        }
    }

    @Test
    fun emptyingTheFieldRecordsNoPosition() {
        setRow(3)
        compose.onNode(hasSetTextAction()).performTextClearance()
        assertThat(published.last()).isNull()
    }

    @Test
    fun clearButtonRecordsNoPosition() {
        setRow(3)
        compose.onNodeWithContentDescription(clearLabel).performClick()
        assertThat(published.last()).isNull()
    }

    @Test
    fun steppingDownFromOneRecordsNoPosition() {
        setRow(1)
        compose.onNodeWithContentDescription(decreaseLabel).performClick()
        assertThat(published.last()).isNull()
    }
}
