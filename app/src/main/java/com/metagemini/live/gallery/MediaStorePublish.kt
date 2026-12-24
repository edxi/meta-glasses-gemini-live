package com.metagemini.live.gallery

/**
 * MediaStore publish must update exactly one pending row. Any other count leaves
 * IS_PENDING=1 or publishes the wrong item, so callers should abort.
 */
object MediaStorePublish {
    fun requireSingleUpdate(updatedRows: Int) {
        if (updatedRows != 1) {
            error("MediaStore publish updated $updatedRows rows; expected 1")
        }
    }
}
