package com.metagemini.live.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class MediaStorePublishTest {

    @Test
    fun `accepts a single updated row`() {
        MediaStorePublish.requireSingleUpdate(1)
    }

    @Test
    fun `rejects zero or multiple updated rows`() {
        try {
            MediaStorePublish.requireSingleUpdate(0)
            fail("expected publish failure")
        } catch (t: IllegalStateException) {
            assertEquals("MediaStore publish updated 0 rows; expected 1", t.message)
        }
        try {
            MediaStorePublish.requireSingleUpdate(2)
            fail("expected publish failure")
        } catch (t: IllegalStateException) {
            assertEquals("MediaStore publish updated 2 rows; expected 1", t.message)
        }
    }
}
