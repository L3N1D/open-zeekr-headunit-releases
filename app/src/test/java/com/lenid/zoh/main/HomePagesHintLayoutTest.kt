package com.lenid.zoh.main

import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class HomePagesHintLayoutTest {
    @Test
    fun `widget and notice bounds follow the home origin inside a window`() {
        val root = viewAt(320, 90)
        val child = viewAt(300, 112)
        whenever(child.width).thenReturn(80)
        whenever(child.height).thenReturn(36)

        assertEquals(HomePagesHintPolicy.Box(-20, 22, 60, 58), child.boundsInHome(root))
    }

    private fun viewAt(left: Int, top: Int): View {
        val view = mock<View>()
        doAnswer { invocation ->
            val position = invocation.getArgument<IntArray>(0)
            position[0] = left
            position[1] = top
            null
        }.whenever(view).getLocationInWindow(any())
        return view
    }
}
