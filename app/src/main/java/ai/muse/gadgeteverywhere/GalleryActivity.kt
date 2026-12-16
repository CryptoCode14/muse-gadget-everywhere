package ai.muse.gadgeteverywhere
import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
/** DESIGN.md v8 component gallery: every component/state on one screen
 *  for screenshot-vs-foundation QA. Not user-facing (exported=false). */
@android.annotation.SuppressLint("HardcodedText","SetTextI18n")
class GalleryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (scroll, col) = Ui.screenFrame(this)
        col.addView(Ui.twoToneTitle(this, "Component", "gallery", 32f))
        col.addView(Ui.sectionTitle(this, "Buttons"))
        col.addView(Ui.actions(this, Ui.primaryButton(this, "Talk"), Ui.secondaryButton(this, "Settings")))
        col.addView(Ui.primaryButton(this, "Disabled").apply { isEnabled = false })
        col.addView(Ui.sectionTitle(this, "Cards + states"))
        col.addView(Ui.card(this).apply {
            addView(TextView(this@GalleryActivity).apply { text = "VOLUME"; textSize = 14f; letterSpacing = 0.12f; setTextColor(getColor(R.color.ink_faint)) })
            addView(TextView(this@GalleryActivity).apply { text = "14 / 40"; textSize = 24f; setTextColor(getColor(R.color.ink)) })
        })
        col.addView(Ui.stateCard(this, "Nothing here yet", "Say Hey Muse and it appears.", "Talk") {})
        col.addView(Ui.sectionTitle(this, "Rows + chips"))
        col.addView(Ui.choiceRow(this, "Hey Muse wake word", "On") {})
        col.addView(Ui.chip(this, "Connected", R.color.ok))
        col.addView(Ui.field(this, "SDK token"))
        setContentView(scroll)
    }
}
