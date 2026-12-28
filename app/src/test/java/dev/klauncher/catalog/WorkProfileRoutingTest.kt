package dev.klauncher.catalog

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkProfileRoutingTest {
    @Test fun invalidAndUnavailableProfilesNeverDispatchAPersonalIntentEvenForDetails() {
        val context = RuntimeEnvironment.getApplication()
        val catalog = AppCatalog(context)
        val component = "example.app/example.app.Main"
        for (id in listOf("work:0:$component", "work:998:$component", "work:abc:$component",
            "work:+1:$component", "work:01:$component", "work:$component", "private:2:$component",
            "work:7:work:2:$component", "other/other.Main")) {
            val app = LaunchApp(id, "Sample", "example.app")
            assertFalse(id, catalog.launch(context, app))
            assertFalse(id, catalog.details(context, app))
        }
        assertNull(shadowOf(context).nextStartedActivity)
    }
}
