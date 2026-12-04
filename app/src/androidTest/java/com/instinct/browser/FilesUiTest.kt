package com.instinct.browser

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The Files screen the user uses to see, hand-edit and save what the agent produced. */
@RunWith(AndroidJUnit4::class)
class FilesUiTest {
    private fun all(v: View, out: MutableList<View> = mutableListOf()): List<View> {
        out.add(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out)
        return out
    }
    private fun labels(act: MainActivity): List<String> =
        all(act.window.decorView).filterIsInstance<TextView>().map { it.text?.toString().orEmpty() }
    private fun button(act: MainActivity, text: String): TextView? =
        all(act.window.decorView).filterIsInstance<TextView>().firstOrNull { it.text?.toString() == text && it.isClickable }

    @Test fun listsViewsEditsAndSaves() {
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            sc.onActivity { act ->
                act.workspaceForTest().write("code/demo.py", "print('one')\nprint('two')\n", false)
                act.openForTest("files")
                assertTrue("the folder row is missing: " + labels(act), labels(act).any { it.contains("code") })
                act.openFileForTest("code/demo.py")
                assertTrue("the viewer does not show the file: " + labels(act), labels(act).any { it.contains("print('one')") })
                act.openForTest("edit")
                val box = all(act.window.decorView).filterIsInstance<EditText>().firstOrNull()
                assertTrue("no editor field", box != null)
                box!!.setText("print('changed')\n")
                val save = button(act, "حفظ")
                assertTrue("no save button: " + labels(act), save != null)
                save!!.performClick()
                assertTrue("the edit was not saved", act.workspaceForTest().read("code/demo.py").contains("changed"))
            }
        }
    }
}
